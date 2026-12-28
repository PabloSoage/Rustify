#!/usr/bin/env bash
# Joins the debug builds on a phone emulator and a watch emulator by sockets (wear/link/debug/TestWire.kt): Google's own
# pairing needs its companion app and an account. Usage: tools/watch-pair.sh <phone serial> <watch serial>
set -euo pipefail
export MSYS_NO_PATHCONV=1
app=com.varuna.rustify.debug
join() { # serial, port listened on inside it, port of this computer that leads there, port that leads to the other
    adb -s "$1" shell "run-as $app sh -c 'mkdir -p files; echo $2 10.0.2.2:$4 > files/watch-wire.txt'"
    adb -s "$1" forward "tcp:$3" "tcp:$2" > /dev/null
    adb -s "$1" shell am force-stop "$app"
}
join "$1" 5711 5791 5792
join "$2" 5712 5792 5791
echo "Paired: open Rustify on both."
