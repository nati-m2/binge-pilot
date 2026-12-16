#!/bin/bash
# Compiles every Regex literal in core/app/plex with Android's own engine (ICU) on a device over ADB.
# The JVM in unit tests accepts patterns ICU refuses (a bare "}" crashed 0.3.8 on the Shield).
# Usage: scripts/android-regex-check.sh [device]   (default: $DEV, the TV's adb address)
set -e
DEV=${1:-${DEV:?give the TV's adb address, e.g. 192.168.1.40:5555}}
ADB=${ADB:-adb}
SDK=${ANDROID_HOME:-$HOME/android-sdk}
D8=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)/d8
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
python3 - "$TMP" <<'PY'
import re, sys, glob, json
out = sys.argv[1]; pats = []
for f in sorted(glob.glob('core/src/main/kotlin/**/*.kt', recursive=True) + glob.glob('app/src/main/kotlin/**/*.kt', recursive=True)
                + glob.glob('plex/src/main/kotlin/**/*.kt', recursive=True)):
    s = open(f).read()
    for m in re.finditer(r'Regex\(\s*"""(.*?)"""', s, re.S): pats.append((f, m.group(1)))
    for m in re.finditer(r'Regex\(\s*"((?:[^"\\]|\\.)*)"', s):
        if '$' not in m.group(1): pats.append((f, bytes(m.group(1), 'utf-8').decode('unicode_escape')))
body = '\n'.join('try { java.util.regex.Pattern.compile(%s); ok++; } catch (Exception e) { System.out.println("BAD %s: " + e.getMessage()); }'
                 % (json.dumps(p), json.dumps(f)[1:-1]) for f, p in pats)
open(out + '/Rx.java', 'w').write('public class Rx { public static void main(String[] a) { int ok = 0;\n' + body +
                                  '\nSystem.out.println("compiled " + ok + " of %d"); } }' % len(pats))
PY
(cd "$TMP" && javac --release 11 Rx.java && "$D8" --min-api 30 --output . Rx.class)
"$ADB" -s "$DEV" push "$TMP/classes.dex" /data/local/tmp/rx.dex >/dev/null
"$ADB" -s "$DEV" shell CLASSPATH=/data/local/tmp/rx.dex app_process / Rx
"$ADB" -s "$DEV" shell rm /data/local/tmp/rx.dex
