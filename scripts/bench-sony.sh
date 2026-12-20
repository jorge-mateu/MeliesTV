#!/usr/bin/env bash
# Copyright (C) 2026 Jorge Mateu
# SPDX-License-Identifier: GPL-3.0-only
# Time Méliès TV on a Sony BRAVIA (MediaTek tuner, com.sony.dtv.tvinput.tuner) from the tuner's
# own logcat lines. bench.sh does the same for TCL; the tuner logs differ.
#
# t0 for cold/warm = a Bench marker just before `am start`. t0 for a zap = the `input` tool's own
# "injectKeyEvent ... ACTION_DOWN" line: `input` needs ~3 s just to start on this SoC.
#   req_ms   request reaches the tuner (onTune, or onKeyDown when the tuner zaps by itself)
#   lock_ms  tuner reports the channel locked (notifyTuningStatus status:1)
#   video_ms first non-zero video resolution
#
# Usage: scripts/bench-sony.sh <device> [runs]
set -euo pipefail
dev=$1
runs=${2:-5}
pkg=com.melies.tv
comp=$pkg/.MainActivity
logs='logcat -v monotonic -d -s Bench:I Input:I TIS_BuiltinTisBase_BC:* TIS_BroadcastTis:D MtkTvTVCallbackHandler:D'

sh_dev() { adb -s "$dev" shell "$@" | tr -d '\r'; }

parse() {
    python3 -c '
import re, sys
t0 = req = lock = video = None
uri = "NA"
for line in sys.stdin:
    m = re.match(r"\s*(\d+\.\d+)\s", line)
    if not m:
        continue
    t = float(m.group(1))
    # The last marker wins: `logcat -c` sometimes fails on this TV and leaves the previous run in.
    if re.search(r"Bench\s*: (COLD|WARM)|Input\s*: injectKeyEvent: KeyEvent \{ action=ACTION_DOWN", line):
        t0, req, lock, video, uri = t, None, None, None, "NA"
        continue
    if t0 is None:
        continue
    u = re.search(r"(?:onTune Tune: |notifyChannelRetuned )content://android.media.tv/channel/(\d+)", line)
    if u:
        uri = u.group(1)
    if req is None and re.search(r"TIS_BuiltinTisBase_BC: (onTune|onKeyDown)", line):
        req = t
    if lock is None and req is not None and "TIS_BuiltinTisBase_BC: [mtk] notifyTuningStatus status:1" in line:
        lock = t
    if video is None and req is not None and re.search(r"notifyVideoResolutionChanged\(path: main, width: [1-9]", line):
        video = t
ms = lambda x: str(round((x - t0) * 1000)) if x is not None and t0 is not None else "NA"
print(f"req_ms={ms(req)} lock_ms={ms(lock)} video_ms={ms(video)} ch={uri}")
'
}

median() { python3 -c 'import statistics,sys; v=[int(x) for x in sys.argv[1:] if x.isdigit()]; print(int(statistics.median(v)) if v else "NA")' "$@"; }

cpu_ticks() { sh_dev "cat /proc/\$(pidof $pkg)/stat" | awk '{print $14 + $15}'; }

# Collects the medians of one scenario: run <label> <command> [runs].
run() {
    local label=$1 cmd=$2 n=${3:-$runs} r out
    local reqs=() locks=() videos=() chans=()
    for r in $(seq "$n"); do
        out=$(sh_dev "$cmd; $logs" | parse)
        echo "  $label[$r]: $out"
        eval "$out"
        reqs+=("$req_ms"); locks+=("$lock_ms"); videos+=("$video_ms"); chans+=("$ch")
    done
    echo "${label^^}_MEDIAN: req_ms=$(median "${reqs[@]}") lock_ms=$(median "${locks[@]}") video_ms=$(median "${videos[@]}") channels=${chans[*]}"
}

home='am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1'
echo "=== Méliès TV on $dev (runs=$runs) ==="
run cold "$home; sleep 2; am force-stop $pkg; sleep 1; logcat -c; log -t Bench COLD; am start -n $comp >/dev/null; sleep 7"
run warm "$home; sleep 8; logcat -c; log -t Bench WARM; am start -n $comp >/dev/null; sleep 7"

# 3x CH+ then 3x CH-: ends where it started. Each zap waits for video (~3 s) before the next.
c0=$(cpu_ticks)
for key in 166 166 166 167 167 167; do
    run "zap$key" "logcat -c; input keyevent $key; sleep 5" 1
done
c1=$(cpu_ticks)
pss_kb=$(sh_dev "dumpsys meminfo $pkg" | grep -m1 -E '^ +TOTAL( PSS:)? ' | awk '{print ($2 ~ /^[0-9]+$/) ? $2 : $3}')
echo "RESOURCES: zap_cpu_ms=$(( (c1 - c0) * 10 )) pss_kb=$pss_kb"
