#!/usr/bin/env bash
# Copyright (C) 2026 Jorge Mateu
# SPDX-License-Identifier: GPL-3.0-only
# TCL: time to picture when Méliès opens over TCL's own TV app (the remote's TV and guide buttons do
# this). TCL's app releases its tuner session just after Méliès tunes, and that release switches
# the tuner to "storage" (black picture); Méliès has to switch it back.
#   clobber_ms  TCL's session release sets "storage"
#   restore_ms  the tuner is set back to DTV after that
#   video_ms    the last unmute (EVENT_VIDEO_MUTE p1 = 0); BLACK if the picture stayed muted
# Home first, then TCL's app plays, then Méliès, as with the remote. t0 = a Bench marker just
# before `am start`. Usage: scripts/bench-from-live.sh <device> [runs]
set -euo pipefail
dev=$1
runs=${2:-5}
rows=()
for r in $(seq "$runs"); do
    out=$(adb -s "$dev" shell "am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1; sleep 3; am start -n com.tcl.tv/.TVActivity >/dev/null 2>&1; sleep 7; logcat -c; log -t Bench FROMLIVE; am start -n com.melies.tv/.MainActivity >/dev/null 2>&1; sleep 9; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D tsdkNative:V" | tr -d '\r' | python3 -c '
import re, sys
t0 = clobber = restore = video = None
muted = False
for line in sys.stdin:
    m = re.match(r"\s*(\d+\.\d+)\s", line)
    if not m:
        continue
    t = float(m.group(1))
    if "Bench" in line and "FROMLIVE" in line:
        t0 = t
        continue
    if t0 is None:
        continue
    if clobber is None and "setInputSourceLazy(EnTCLInputSource.EN_TCL_STORAGE)" in line:
        clobber = t
    elif clobber is not None and restore is None and "curSource = EN_TCL_STORAGE,desSource = EN_TCL_DTV" in line:
        restore = t
    if "EVENT_VIDEO_MUTE - p1 = 0" in line:
        video, muted = t, False  # the last unmute is when the picture finally showed
    elif "EVENT_VIDEO_MUTE - p1 = 1" in line:
        muted = True
ms = lambda x: str(round((x - t0) * 1000)) if x is not None and t0 is not None else "NA"
vid = "BLACK" if muted else ms(video)
print(f"clobber_ms={ms(clobber)} restore_ms={ms(restore)} video_ms={vid}")
')
    echo "  from_live[$r]: $out"
    rows+=("$out")
done
printf '%s\n' "${rows[@]}" | python3 -c '
import re, statistics, sys
v = {}
for line in sys.stdin:
    for k, x in re.findall(r"(\w+)=(\d+)", line):
        v.setdefault(k, []).append(int(x))
print("FROM_LIVE_MEDIAN: " + " ".join(f"{k}={int(statistics.median(x))}" for k, x in v.items()))
'
