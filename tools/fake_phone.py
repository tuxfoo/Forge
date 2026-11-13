#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later

"""
Fake phone for desktop testing: talks to the Forge watch app running in the Pebble emulator,
speaking the same protocol as the Android companion (see watch/src/c/protocol.h).

It answers HELLO with the class list, records START/PAUSE/RESUME/HR/FINISH/DISCARD per session,
sends live calories back, and replies to FINISH with a RESULT. Each finished session is written
to tools/out/<session>.json so you can check the HR log the watch delivered.

Run with the pebble-tool Python (it has libpebble2):
    ~/.local/share/pebble-tool-venv/bin/python tools/fake_phone.py listen
    ~/.local/share/pebble-tool-venv/bin/python tools/fake_phone.py launch     # open Forge on the emulator
    ~/.local/share/pebble-tool-venv/bin/python tools/fake_phone.py offline-test
    ~/.local/share/pebble-tool-venv/bin/python tools/fake_phone.py pending-test

pending-test: two classes finish while the phone is offline. It checks the "waiting to sync"
list, the warning before a third class would overwrite unsent heart rate, then comes online
and uses Send now. Screenshots go to tools/out/pending_*.png.

offline-test checks the "phone unreachable during the class" path. The emulator's built-in JS
runtime (pypkjs) acks every message, so it is stopped and this script talks to QEMU directly:
it NACKs everything while "offline" (what Gravel does when the companion app isn't running),
then comes online and expects the full upload. Run any `pebble` emulator command afterwards to
bring pypkjs back (or restart the emulator).
"""
import argparse
import json
import os
import signal
import struct
import sys
import threading
import time
import uuid

from libpebble2.communication import PebbleConnection
from libpebble2.communication.transports.websocket import WebsocketTransport
from libpebble2.protocol.apps import AppRunState, AppRunStateStart
from libpebble2.communication.transports.qemu import MessageTargetQemu, QemuTransport
from libpebble2.communication.transports.qemu.protocol import QemuButton
from libpebble2.protocol.appmessage import AppMessage, AppMessageNACK, AppMessagePush
from libpebble2.services.appmessage import AppMessageService, CString, Int32

FORGE_UUID = uuid.UUID("17479572-c73b-45cc-9c05-5a8bb13be91c")
KEYS = dict(CMD=1, TS=2, TPL_ID=3, HR_BATCH=7, KCAL=8, TPL_COUNT=9, TPL_INDEX=10, TPL_DATA=11, MSG=12,
            ACT_TYPE=13, PAUSED_SECS=14, SESSION_ID=15, AVG_HR=16, HR_SLOT=17)
CMD = dict(HELLO=1, START=2, PAUSE=3, RESUME=4, FINISH=6, DISCARD=7, HR=8,
           TPL_BEGIN=20, TPL_ITEM=21, TPL_END=22, LIVE=23, RESULT=24)
CMD_NAME = {v: k for k, v in CMD.items()}
# Same defaults as the Android app (WorkoutClass.DEFAULTS); edit to try your own class names.
CLASSES = ["1|0|HIIT", "2|1|Strength / Circuit", "3|7|Spin", "4|8|Dance", "5|2|Yoga", "6|3|Pilates",
           "7|5|Stretching", "8|6|Other workout"]
SLOT_SECS = 5
OUT_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out")


def emulator_ws_url(platform):
    info = json.load(open("/tmp/pb-emulator.json"))[platform]
    version = sorted(info.keys())[-1]
    return "ws://localhost:%d/" % info[version]["pypkjs"]["port"]


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


class GatedAppMessageService(AppMessageService):
    """AppMessageService that NACKs incoming messages while `online` is False."""
    online = True

    def _handle_message(self, packet):
        if not self.online and isinstance(packet.data, AppMessagePush):
            cmd = next((t for t in packet.data.dictionary if t.key == KEYS["CMD"]), None)
            name = CMD_NAME.get(struct.unpack("<i", cmd.data)[0], "?") if cmd and len(cmd.data) == 4 else "?"
            log("NACK  %s (phone offline)" % name)
            self._pebble.send_packet(AppMessage(transaction_id=packet.transaction_id, data=AppMessageNACK()))
            return
        super()._handle_message(packet)


class FakePhone:
    def __init__(self, pebble, svc=None):
        self.pebble = pebble
        self.svc = svc or AppMessageService(pebble)
        self.svc.register_handler("appmessage", self.on_message)
        self.sessions = {}
        self.lock = threading.Lock()

    def send(self, d):
        self.svc.send_message(FORGE_UUID, d)

    def session(self, sid):
        return self.sessions.setdefault(sid, {"id": sid, "events": [], "slots": {}})

    def on_message(self, txid, app_uuid, data):
        if app_uuid != FORGE_UUID:
            return
        cmd = data.get(KEYS["CMD"])
        sid = data.get(KEYS["SESSION_ID"], 0)
        name = CMD_NAME.get(cmd, cmd)
        # Reply from another thread: the service is mid-ack while this handler runs.
        threading.Thread(target=self.handle, args=(cmd, name, sid, data), daemon=True).start()

    def handle(self, cmd, name, sid, data):
        with self.lock:
            if cmd == CMD["HELLO"]:
                log("HELLO -> sending %d classes" % len(CLASSES))
                self.send({KEYS["CMD"]: Int32(CMD["TPL_BEGIN"]), KEYS["TPL_COUNT"]: Int32(len(CLASSES))})
                for i, c in enumerate(CLASSES):
                    self.send({KEYS["CMD"]: Int32(CMD["TPL_ITEM"]), KEYS["TPL_INDEX"]: Int32(i),
                               KEYS["TPL_DATA"]: CString(c)})
                self.send({KEYS["CMD"]: Int32(CMD["TPL_END"]), KEYS["TPL_COUNT"]: Int32(len(CLASSES))})
                return
            s = self.session(sid)
            if cmd == CMD["HR"]:
                start = data.get(KEYS["HR_SLOT"], 0)
                raw = bytes(data.get(KEYS["HR_BATCH"], b""))
                for i, b in enumerate(raw):
                    if b:
                        s["slots"][start + i] = b
                nz = sum(1 for b in raw if b)
                log("HR   session %d slots %d..%d (%d with HR)" % (sid, start, start + len(raw) - 1, nz))
                kcal = int(len(s["slots"]) * SLOT_SECS / 60 * 8)
                avg = int(sum(s["slots"].values()) / len(s["slots"])) if s["slots"] else 0
                self.send({KEYS["CMD"]: Int32(CMD["LIVE"]), KEYS["SESSION_ID"]: Int32(sid),
                           KEYS["KCAL"]: Int32(kcal), KEYS["AVG_HR"]: Int32(avg)})
                return
            ev = {"cmd": name, "ts": data.get(KEYS["TS"]), "paused": data.get(KEYS["PAUSED_SECS"])}
            if cmd == CMD["START"]:
                ev.update(class_id=data.get(KEYS["TPL_ID"]), act_type=data.get(KEYS["ACT_TYPE"]))
            s["events"].append(ev)
            log("%-5s session %d %s" % (name, sid, {k: v for k, v in ev.items() if k != "cmd" and v is not None}))
            if cmd == CMD["FINISH"]:
                self.finish(s, ev["ts"])
            elif cmd == CMD["DISCARD"]:
                self.sessions.pop(sid, None)

    def finish(self, s, end_ts):
        open(os.path.join(OUT_DIR, "_done"), "w").close() if os.path.isdir(OUT_DIR) else None
        total = (end_ts - s["id"]) // SLOT_SECS + 1
        have = len(s["slots"])
        values = list(s["slots"].values())
        summary = {
            "session": s["id"],
            "duration_s": end_ts - s["id"],
            "slots_total": total,
            "slots_with_hr": have,
            "coverage_pct": round(100.0 * have / max(total, 1), 1),
            "avg_hr": round(sum(values) / have, 1) if have else None,
            "max_hr": max(values) if have else None,
            "events": s["events"],
            "hr_by_slot": {str(k): v for k, v in sorted(s["slots"].items())},
        }
        os.makedirs(OUT_DIR, exist_ok=True)
        path = os.path.join(OUT_DIR, "%d.json" % s["id"])
        json.dump(summary, open(path, "w"), indent=1)
        log("FINISH summary: %ds, HR in %d/%d slots (%.1f%%), avg %s -> %s" % (
            summary["duration_s"], have, total, summary["coverage_pct"], summary["avg_hr"], path))
        kcal = int(have * SLOT_SECS / 60 * 8)
        self.send({KEYS["CMD"]: Int32(CMD["RESULT"]), KEYS["SESSION_ID"]: Int32(s["id"]),
                   KEYS["KCAL"]: Int32(kcal), KEYS["MSG"]: CString("Saved (fake phone)")})


def emulator_info(platform):
    info = json.load(open("/tmp/pb-emulator.json"))[platform]
    return info[sorted(info.keys())[-1]]


def offline_test(platform):
    info = emulator_info(platform)
    try:
        os.kill(info["pypkjs"]["pid"], signal.SIGTERM)
        log("stopped pypkjs (pid %d)" % info["pypkjs"]["pid"])
        time.sleep(1)
    except ProcessLookupError:
        pass
    transport = QemuTransport("localhost", info["qemu"]["port"])
    pebble = PebbleConnection(transport)
    pebble.connect()
    pebble.run_async()
    svc = GatedAppMessageService(pebble)
    phone = FakePhone(pebble, svc)

    def button(mask, hold=0.15):
        transport.send_packet(QemuButton(state=mask), target=MessageTargetQemu())
        time.sleep(hold)
        transport.send_packet(QemuButton(state=0), target=MessageTargetQemu())
        time.sleep(0.8)

    def heart_rate(bpm):
        # QemuProtocolHeartRateHeader: uint8 bpm, int8 quality (pebble-tool's "good")
        transport.send_packet(struct.pack(">Bb", bpm, 2), target=MessageTargetQemu(protocol=13, raw=True))

    def launch():
        pebble.send_packet(AppRunState(data=AppRunStateStart(uuid=FORGE_UUID)))
        time.sleep(3)

    SELECT, BACK = QemuButton.Button.Select, QemuButton.Button.Back
    svc.online = False
    log("--- phone OFFLINE: start a class, record, finish")
    launch()
    heart_rate(128); button(SELECT); time.sleep(20)
    heart_rate(152); time.sleep(20)
    button(BACK); button(SELECT); time.sleep(6)          # BACK -> Finish & save
    log("--- leaving Forge (long-press BACK) with the upload still queued")
    button(BACK, hold=1.5); time.sleep(5)
    svc.online = True
    log("--- phone ONLINE: reopen Forge, the queued upload should arrive")
    launch()
    deadline = time.time() + 30
    while time.time() < deadline and not os.path.exists(os.path.join(OUT_DIR, "_done")):
        time.sleep(0.5)
    time.sleep(2)


def pending_test(platform, start_anyway=False):
    from libpebble2.services.screenshot import Screenshot
    import png  # bundled with pebble-tool
    info = emulator_info(platform)
    try:
        os.kill(info["pypkjs"]["pid"], signal.SIGTERM)
        log("stopped pypkjs (pid %d)" % info["pypkjs"]["pid"])
        time.sleep(1)
    except ProcessLookupError:
        pass
    transport = QemuTransport("localhost", info["qemu"]["port"])
    pebble = PebbleConnection(transport)
    pebble.connect()
    pebble.run_async()
    svc = GatedAppMessageService(pebble)
    phone = FakePhone(pebble, svc)
    B = QemuButton.Button

    def button(mask, hold=0.15):
        transport.send_packet(QemuButton(state=mask), target=MessageTargetQemu())
        time.sleep(hold)
        transport.send_packet(QemuButton(state=0), target=MessageTargetQemu())
        time.sleep(0.8)

    def heart_rate(bpm):
        transport.send_packet(struct.pack(">Bb", bpm, 2), target=MessageTargetQemu(protocol=13, raw=True))

    def shot(name):
        rows = Screenshot(pebble).grab_image()
        path = os.path.join(OUT_DIR, "pending_%s.png" % name)
        png.Writer(len(rows[0]) // 3, len(rows), greyscale=False).write(open(path, "wb"), rows)
        log("screenshot %s" % path)

    def top():
        for _ in range(4):
            button(B.Up)

    def run_class(downs, bpm):
        top()
        for _ in range(downs):
            button(B.Down)
        heart_rate(bpm); button(B.Select); time.sleep(15)
        button(B.Back); button(B.Select); time.sleep(5)    # BACK -> Finish & save
        button(B.Back); time.sleep(1)                       # leave the result screen

    svc.online = False
    log("--- phone OFFLINE: two classes")
    pebble.send_packet(AppRunState(data=AppRunStateStart(uuid=FORGE_UUID)))
    time.sleep(3)
    run_class(0, 130)          # first class: nothing pending yet, HIIT is the top row
    run_class(2, 150)          # pending row is now on top: skip it and HIIT -> Strength
    top(); shot("1_menu")
    button(B.Select); shot("2_list")
    button(B.Back)
    log("--- try a third class: expect the overwrite warning")
    button(B.Down); button(B.Select); shot("3_warning")
    expected = 2
    if start_anyway:
        button(B.Down); heart_rate(170); button(B.Select); time.sleep(15)   # Start anyway
        button(B.Back); button(B.Select); time.sleep(5)
        button(B.Back); time.sleep(1)
        expected = 3
    else:
        button(B.Select); shot("4_cancelled")             # Cancel is preselected
    log("--- phone ONLINE: Send now")
    svc.online = True
    top(); button(B.Select); button(B.Select)
    deadline = time.time() + 30
    while time.time() < deadline and sum(1 for x in phone.sessions.values()
                                         if any(e["cmd"] == "FINISH" for e in x["events"])) < expected:
        time.sleep(0.5)
    time.sleep(2)
    shot("5_list_synced")
    button(B.Back); shot("6_menu_synced")
    done = [x for x in phone.sessions.values() if any(e["cmd"] == "FINISH" for e in x["events"])]
    for x in sorted(done, key=lambda x: x["id"]):
        vals = sorted(set(x["slots"].values()))
        log("received session %d: %d HR slots, values %s" % (x["id"], len(x["slots"]), vals))
    if start_anyway:
        # The oldest class lost its HR log; it must not have received the new class's heart rate.
        oldest = min(done, key=lambda x: x["id"]) if done else None
        ok = len(done) == 3 and not oldest["slots"]
        log("PASS" if ok else "FAIL: expected 3 classes and no HR on the overwritten one")
    else:
        log("PASS" if len(done) == 2 else "FAIL: %d of 2 classes arrived" % len(done))


def connect(platform):
    pebble = PebbleConnection(WebsocketTransport(emulator_ws_url(platform)))
    pebble.connect()
    pebble.run_async()
    return pebble


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("action", choices=["listen", "launch", "offline-test", "pending-test"])
    ap.add_argument("--platform", default="emery")
    ap.add_argument("--start-anyway", action="store_true", help="pending-test: start the third class anyway")
    ap.add_argument("--seconds", type=int, default=0, help="listen: exit after N seconds (0 = forever)")
    args = ap.parse_args()

    if args.action == "offline-test":
        os.makedirs(OUT_DIR, exist_ok=True)
        if os.path.exists(os.path.join(OUT_DIR, "_done")):
            os.remove(os.path.join(OUT_DIR, "_done"))
        offline_test(args.platform)
        return
    if args.action == "pending-test":
        os.makedirs(OUT_DIR, exist_ok=True)
        pending_test(args.platform, args.start_anyway)
        return
    pebble = connect(args.platform)
    if args.action == "launch":
        pebble.send_packet(AppRunState(data=AppRunStateStart(uuid=FORGE_UUID)))
        time.sleep(1)
        log("launched Forge")
        return
    FakePhone(pebble)
    log("fake phone listening on %s" % emulator_ws_url(args.platform))
    try:
        end = time.time() + args.seconds if args.seconds else None
        while end is None or time.time() < end:
            time.sleep(0.5)
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    sys.exit(main())
