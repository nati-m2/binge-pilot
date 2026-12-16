#!/usr/bin/env bash
# Memory stress runs on the Shield over ADB (Git Bash). Prints PSS after each step.
# Usage: scripts/stress.sh player 20 | next 6 | browse 3 | cycles 4 3 | nav 10 | mem
# "player" starts from an episode/movie page with focus on Play.
set -u
ADB="${ADB:-$(ls "$LOCALAPPDATA"/Android/Sdk/platform-tools/adb.exe 2>/dev/null || which adb)}"
DEV="${DEV:?set DEV to the TV's adb address, e.g. DEV=192.168.1.40:5555}"
PKG=app.bingepilot
a() { "$ADB" -s "$DEV" "$@"; }
key() { a shell input keyevent "$1"; sleep "${2:-0.7}"; }
top() { a shell dumpsys activity activities | grep -m1 -E "mResumedActivity" | grep -o "$PKG/[^ ]*"; }
pss() { a shell dumpsys meminfo $PKG | grep -m1 "TOTAL PSS" | awk '{print int($3/1024)}'; }
parts() { a shell dumpsys meminfo $PKG | awk '/^ +Native Heap /{n=$3} /^ +(EGL|GL|Other) mtrack /{g+=$3} END{printf "native %d, gpu %d MB", n/1024, g/1024}'; }
wait_top() { # wait until $1 is in front, up to $2 s
  for _ in $(seq "${2:-15}"); do [[ "$(top)" == *"$1"* ]] && return 0; sleep 1; done; return 1; }

case "${1:-mem}" in
mem) echo "PSS $(pss) MB  top=$(top)" ;;
player)
  n=${2:-20}; echo "start PSS $(pss) MB"
  for i in $(seq "$n"); do
    [[ "$(top)" == *MainActivity* ]] || { echo "not on a page ($i)"; exit 1; }
    key DPAD_CENTER 2
    # Items with progress first ask Resume / Play from start: take the default (Resume)
    [[ "$(top)" == *PlayerActivity* ]] || key DPAD_CENTER 1
    wait_top PlayerActivity 10 || { echo "player did not open ($i)"; exit 1; }
    sleep 12
    play=$(pss)
    for _ in 1 2 3 4; do [[ "$(top)" == *PlayerActivity* ]] || break; key BACK 1.2; done
    wait_top MainActivity 10 || { echo "did not return ($i)"; exit 1; }
    sleep 5
    echo "run $i: playing ${play} MB, after exit $(pss) MB"
  done ;;
next)
  n=${2:-6}
  [[ "$(top)" == *PlayerActivity* ]] || { echo "start in the player"; exit 1; }
  echo "in player PSS $(pss) MB"
  for i in $(seq "$n"); do key MEDIA_NEXT 0.15; done   # fast presses: only one player may survive
  sleep 15; echo "after $n quick nexts: $(pss) MB"
  for i in $(seq "$n"); do key MEDIA_PREVIOUS 6; done
  sleep 10; echo "after $n slow prevs: $(pss) MB" ;;
browse)
  # Fresh start, Home, open the library tile N to the right of Home, scroll the grid down and up.
  tile=${2:-3}
  a shell am start -S -n $PKG/.MainActivity >/dev/null; sleep 16
  echo "home: $(pss) MB"
  key DPAD_UP 1; for _ in $(seq 6); do key DPAD_LEFT 0.4; done   # first tile (Home)
  for _ in $(seq "$tile"); do key DPAD_RIGHT 0.5; done
  key DPAD_CENTER 6; echo "library open: $(pss) MB"
  for _ in $(seq 30); do key DPAD_DOWN 0.7; done; sleep 3; echo "scrolled down: $(pss) MB"
  for _ in $(seq 30); do key DPAD_UP 0.4; done; sleep 3; echo "back up: $(pss) MB"
  key BACK 4; echo "home again: $(pss) MB"
  a shell dumpsys meminfo $PKG | grep -E "^ +(Native Heap|Other mtrack|EGL mtrack) " ;;
cycles)
  # Fresh start, then N rounds of: open library tile, scroll down and up, back Home, settle 10 s.
  n=${2:-4}; tile=${3:-3}
  a shell am start -S -n $PKG/.MainActivity >/dev/null; sleep 16
  echo "home: $(pss) MB  $(parts)"
  for i in $(seq "$n"); do
    key DPAD_UP 1; for _ in $(seq 6); do key DPAD_LEFT 0.4; done
    for _ in $(seq "$tile"); do key DPAD_RIGHT 0.5; done
    key DPAD_CENTER 6
    for _ in $(seq 30); do key DPAD_DOWN 0.7; done; sleep 2; low=$(pss)
    for _ in $(seq 30); do key DPAD_UP 0.4; done
    key BACK 10; early=$(pss); sleep 20
    echo "round $i: scrolled ${low} MB, home ${early} -> $(pss) MB  $(parts)"
  done ;;
nav)
  n=${2:-10}; echo "start PSS $(pss) MB"
  for i in $(seq "$n"); do
    key DPAD_CENTER 4   # open the focused card
    key DPAD_DOWN 1; key DPAD_DOWN 1; key DPAD_UP 1
    key BACK 3
    echo "round $i: $(pss) MB"
  done ;;
esac
