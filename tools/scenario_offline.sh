#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later

# End-to-end desktop test: Bluetooth to the phone drops for the whole class, comes back later.
# (Simulated with emu-bt-connection: the emulator's built-in JS runtime acks every message, so
# simply not running fake_phone.py would not look like "no phone" to the watch.)
# Expects the emery emulator to be running with the current build installed.
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.local/share/pebble-tool-venv/bin:$HOME/.local/share/node/bin:$PATH"
PY="$HOME/.local/share/pebble-tool-venv/bin/python"
E="--emulator emery"
btn() { pebble emu-button $E click "$1" >/dev/null 2>&1; sleep 0.8; }
hr()  { pebble emu-heart-rate $E "$1" >/dev/null 2>&1; }
mkdir -p tools/out

echo "Bluetooth OFF: class runs and finishes with no phone"
"$PY" tools/fake_phone.py launch >/dev/null 2>&1; sleep 3
pebble emu-bt-connection $E --connected no >/dev/null 2>&1; sleep 1
hr 130; btn down; btn select; sleep 25                           # start second class
hr 155; sleep 20
btn back; btn select; sleep 5                                    # finish; upload has to wait
pebble emu-button $E push back >/dev/null 2>&1; sleep 1.5; pebble emu-button $E release back >/dev/null 2>&1
sleep 3

echo "Bluetooth ON: reopen Forge, queued upload should go through"
"$PY" tools/fake_phone.py listen --seconds 30 > tools/out/fake_phone_offline.log 2>&1 &
PHONE=$!
sleep 2
pebble emu-bt-connection $E --connected yes >/dev/null 2>&1; sleep 2
"$PY" tools/fake_phone.py launch >/dev/null 2>&1
wait $PHONE || true
cat tools/out/fake_phone_offline.log
