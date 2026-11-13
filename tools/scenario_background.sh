#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later

# End-to-end desktop test: class with the app closed for part of it.
# Expects the emery emulator to be running with the current build installed.
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.local/share/pebble-tool-venv/bin:$HOME/.local/share/node/bin:$PATH"
PY="$HOME/.local/share/pebble-tool-venv/bin/python"
E="--emulator emery"
btn() { pebble emu-button $E click "$1" >/dev/null 2>&1; sleep 0.8; }
hr()  { pebble emu-heart-rate $E "$1" >/dev/null 2>&1; }
shot() { pebble screenshot $E --no-open "tools/out/$1.png" >/dev/null 2>&1; }
mkdir -p tools/out

"$PY" tools/fake_phone.py listen --seconds 170 > tools/out/fake_phone.log 2>&1 &
PHONE=$!
sleep 2

"$PY" tools/fake_phone.py launch >/dev/null 2>&1; sleep 4      # HELLO -> classes
hr 120
btn select; sleep 3                                              # start first class
shot 1_started
sleep 20; hr 140; sleep 15

echo "leaving the app (long-press BACK) - only the worker records now"
pebble emu-button $E push back >/dev/null 2>&1; sleep 1.5; pebble emu-button $E release back >/dev/null 2>&1
hr 165; sleep 30

echo "reopening Forge"
"$PY" tools/fake_phone.py launch >/dev/null 2>&1; sleep 4
shot 2_reopened
btn select; sleep 10; btn select                                 # pause 10 s, resume
hr 150; sleep 15

echo "finishing"
btn back; btn select; sleep 12                                   # BACK -> Finish & save (pre-selected)
shot 3_result
wait $PHONE || true
cat tools/out/fake_phone.log
