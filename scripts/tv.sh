#!/usr/bin/env bash
# Test helper for the Shield over ADB (Git Bash).
# Usage: scripts/tv.sh <command> [args]   (scripts/tv.sh help)
# Needs a debug build for: play, prefs, prefs-save, prefs-restore.
# Plex calls (sessions, resume-*) need PLEX_URL and PLEX_TOKEN in the environment; never print the token.
set -u
ADB="${ADB:-$(ls "$LOCALAPPDATA"/Android/Sdk/platform-tools/adb.exe 2>/dev/null || which adb)}"
DEV="${DEV:?set DEV to the TV's adb address, e.g. DEV=192.168.1.40:5555}"
PKG=app.bingepilot
OUT="${OUT:-test-results/$(date +%Y%m%d)}"
a() { "$ADB" -s "$DEV" "$@"; }
plex() { curl -s -H "Accept: application/json" "${PLEX_URL:?set PLEX_URL}$1$( [[ $1 == *\?* ]] && echo '&' || echo '?' )X-Plex-Token=${PLEX_TOKEN:?set PLEX_TOKEN}"; }

top() { a shell dumpsys activity activities | grep -m1 mResumedActivity | grep -o "[a-z.]*/[^ ]*"; }
pss() { a shell dumpsys meminfo $PKG | grep -m1 "TOTAL PSS" | awk '{print int($3/1024)}'; }

case "${1:-help}" in
connect) a connect "$DEV" >/dev/null; a get-state ;;
top) top ;;                                   # activity in front
pss) echo "$(pss) MB" ;;                      # app memory (PSS)
mem)                                          # PSS with the big parts
  a shell dumpsys meminfo $PKG | awk '/TOTAL PSS/{t=$3} /^ +Native Heap /{n=$3} /^ +Dalvik Heap /{d=$3} /^ +(EGL|GL|Other) mtrack /{g+=$3}
    END{printf "PSS %d MB (native %d, java %d, gpu %d)\n", t/1024, n/1024, d/1024, g/1024}' ;;
key)                                          # key <KEYCODE without prefix> [times] [pause s]
  for _ in $(seq "${3:-1}"); do a shell input keyevent "KEYCODE_$2"; sleep "${4:-0.6}"; done ;;
hold)                                         # hold <KEYCODE>: long press
  a shell input keyevent --longpress "KEYCODE_$2" ;;
shot)                                         # shot <name>: screenshot to $OUT/<name>.png
  mkdir -p "$OUT"; a exec-out screencap -p > "$OUT/$2.png" && echo "$OUT/$2.png" ;;
start)                                        # start [extra am args]: cold start of the app
  a shell am force-stop $PKG; a shell am start -W -n $PKG/.MainActivity "${@:2}" | grep -E "Status|TotalTime" ;;
play)                                         # play <item id> [offset ms] [prefs k=v,...]
  args=(--es test_play "$2" --el test_offset "${3:-0}"); [[ -n "${4:-}" ]] && args+=(--es test_prefs "$4")
  a shell am force-stop $PKG; a shell am start -n $PKG/.MainActivity "${args[@]}" >/dev/null
  for _ in $(seq 20); do [[ "$(top)" == *PlayerActivity* ]] && { echo "playing $2"; exit 0; }; sleep 1; done
  echo "player did not open"; exit 1 ;;
prefs)                                        # prefs k=v,...: set settings, restart the app
  a shell am force-stop $PKG; a shell am start -n $PKG/.MainActivity --es test_prefs "$2" >/dev/null; echo "set $2" ;;
prefs-save)                                   # keep the user's settings before testing
  mkdir -p "$OUT"; a exec-out run-as $PKG cat shared_prefs/bingepilot.xml > "$OUT/prefs-backup.xml" && echo "saved $OUT/prefs-backup.xml" ;;
prefs-restore)                                # put the user's settings back
  f="${2:-$OUT/prefs-backup.xml}"; [[ -s "$f" ]] || { echo "no backup $f"; exit 1; }
  a shell am force-stop $PKG
  a shell "run-as $PKG sh -c 'cat > shared_prefs/bingepilot.xml'" < "$f" && echo "restored from $f" ;;
log-mark) a logcat -c && echo "log cleared" ;;  # start a clean log for one test
log)                                          # log [pattern]: app log since the mark
  pid=$(a shell pidof $PKG | tr -d '\r'); a logcat -d ${pid:+--pid=$pid} | grep -iE "${2:-.}" | tail -"${3:-60}" ;;
crashes)                                      # crashes, ANRs and kills of the app since the mark
  a logcat -d -b crash | grep -A20 "$PKG" | head -60
  a logcat -d -b events | grep -E "am_(crash|anr|kill|proc_died).*$PKG" | tail -20 ;;
audio)                                        # what goes out on HDMI now (format, channels, passthrough)
  a shell dumpsys media.audio_flinger | grep -aiE "Output thread|Format|Channel|HAL format|Sample rate|Standby: no|direct|offload|iec" | head -40 ;;
display)                                      # HDMI mode, refresh rate, HDR
  a shell dumpsys display | grep -E "mActiveModeId|mActiveSfDisplayMode|DisplayModeRecord|mHdrCapabilities|mUserPreferredModeId|renderFrameRate" | head -12 ;;
sessions)                                     # conversions running on the server
  plex "/transcode/sessions" | python -c "import json,sys; s=json.load(sys.stdin)['MediaContainer'].get('TranscodeSession',[]); print(len(s),'running'); [print(' ',x.get('key'),x.get('videoDecision'),x.get('audioDecision'),x.get('progress')) for x in s]" ;;
resume-get)                                   # resume-get <id>: viewOffset and watched state
  plex "/library/metadata/$2" | python -c "import json,sys; m=json.load(sys.stdin)['MediaContainer']['Metadata'][0]; print(m.get('viewOffset',0), m.get('viewCount',0))" ;;
resume-set)                                   # resume-set <id> <ms>: put a resume point back
  plex "/:/progress?key=$2&identifier=com.plexapp.plugins.library&time=$3&state=stopped" >/dev/null && echo "resume $2 = $3" ;;
help|*) grep -E "^[a-z-]+\)" "$0" | sed 's/).*#/ :/; s/)$//' ;;
esac
