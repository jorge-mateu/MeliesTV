#!/usr/bin/env bash
# Copyright (C) 2026 Jorge Mateu
# SPDX-License-Identifier: GPL-3.0-only
# Benchmark a Live TV app on the TCL Android TV using com.tcl.tvinput's own monotonic logcat
# timestamps, so closed-source com.tcl.tv and com.melies.tv are measured by the exact same yardstick.
#
# Bounded Homogeneous Work structure:
#   - Shared preparation (once per app): verify package PID/state, calibrate /system/bin/input
#     no-op JVM startup overhead (KEYCODE_UNKNOWN=0, median of 3), and align tuner on channel 18.
#   - Sequential record execution (single physical DVB-T tuner lock): COLD, OVERLAY, WARM_HOME,
#     ZAP (6x), BURST_RAPID (single JVM 3x CH+), BURST_SPACED (3x CH+), DIGIT_18, and RESOURCES.
#
# Usage: scripts/bench.sh <device> <package/.Activity> [runs] [--cold]
set -euo pipefail

dev=$1
comp=$2
runs=${3:-5}
cold_flag=${4:-}
pkg=${comp%%/*}

sh_dev() { adb -s "$dev" shell "$@" | tr -d '\r'; }

parse_delta_ms() {
    local marker=$1
    python3 -c '
import re, sys
marker = sys.argv[1]
lines = sys.stdin.read().splitlines()
t0 = None
tune = None
play = None
unmute = None
tunes = 0
for line in lines:
    m = re.match(r"^\s*([0-9]+\.[0-9]+)\s+", line)
    if not m:
        continue
    ts = float(m.group(1))
    if f"I Bench   : {marker}" in line:
        t0 = ts
        tune = play = unmute = None
        tunes = 0
    elif t0 is not None:
        if "TvInputSession: onTune:" in line:
            tunes += 1
            if marker in ("BURST", "RAPID", "DIGIT") or tune is None:
                tune = ts
                play = None
                unmute = None
        elif tune is not None and ts >= tune and "EN_TCL_CHANNEL_PLAY_END" in line and "isMyTune = true" in line:
            if marker in ("BURST", "RAPID", "DIGIT") or play is None:
                play = ts
        elif tune is not None and ts >= tune and (
            "EN_TCL_VIDEO_MUTE msg.arg1 = 0" in line
            or "notifyVideoAvailable, bAllOK:true" in line
            or ("videoInfo.hResolution = " in line and "videoInfo.hResolution = 0," not in line)
        ):
            if marker in ("BURST", "RAPID", "DIGIT") or unmute is None:
                unmute = ts
def fmt(t):
    return str(round((t - t0) * 1000)) if (t is not None and t0 is not None) else "NA"
print(f"tune_ms={fmt(tune)} play_ms={fmt(play)} video_ms={fmt(unmute)} tunes={tunes}")
' "$marker"
}

median_list() {
    python3 -c '
import statistics, sys
vals = [int(x) for x in sys.argv[1:] if x.lstrip("-").isdigit()]
print(int(statistics.median(vals)) if vals else "NA")
' "$@"
}

settle_ch18() {
    sh_dev "am start -n $comp >/dev/null 2>&1; sleep 2.2; input keyevent 8 15 66; sleep 3.0"
}

calibrate_input_overhead() {
    local samples=()
    for _ in 1 2 3; do
        local ms
        ms=$(sh_dev "logcat -c; log -t Bench CAL0; input keyevent 0; log -t Bench CAL1; logcat -v monotonic -d -s Bench:I" | python3 -c '
import re, sys
t0 = t1 = None
for line in sys.stdin:
    m = re.match(r"^\s*([0-9]+\.[0-9]+)\s+", line)
    if not m: continue
    ts = float(m.group(1))
    if "I Bench   : CAL0" in line: t0 = ts
    elif "I Bench   : CAL1" in line: t1 = ts
print(round((t1 - t0) * 1000) if (t0 is not None and t1 is not None) else 650)
')
        samples+=("$ms")
    done
    median_list "${samples[@]}"
}

cpu_ticks() { sh_dev "cat /proc/\$(pidof $pkg)/stat" | awk '{print $14 + $15}'; }

echo "=== Benchmarking $comp on $dev (runs=$runs) ==="
settle_ch18
input_ovh=$(calibrate_input_overhead)
echo "SHARED_PREP: channel=18 input_keyevent_overhead_ms=$input_ovh"

if [[ "$cold_flag" == "--cold" ]]; then
    cold_tunes=(); cold_plays=(); cold_videos=()
    for r in $(seq "$runs"); do
        out=$(sh_dev "am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1; sleep 2; am force-stop $pkg; sleep 1; logcat -c; log -t Bench COLD; am start -n $comp >/dev/null 2>&1; sleep 4; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D" | parse_delta_ms COLD)
        echo "  cold[$r]: $out"
        eval "$out"
        cold_tunes+=("$tune_ms"); cold_plays+=("$play_ms"); cold_videos+=("$video_ms")
    done
    echo "COLD_MEDIAN: tune_ms=$(median_list "${cold_tunes[@]}") play_ms=$(median_list "${cold_plays[@]}") video_ms=$(median_list "${cold_videos[@]}")"
fi

# 1a. Overlay resume (translucent Settings side-panel -> onPause/onResume)
ov_tunes=(); ov_cpus=()
for r in $(seq "$runs"); do
    sh_dev "am start -a android.settings.SETTINGS >/dev/null 2>&1; sleep 2"
    c0=$(cpu_ticks)
    out=$(sh_dev "logcat -c; log -t Bench OVERLAY; am start -n $comp >/dev/null 2>&1; sleep 2.5; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D" | parse_delta_ms OVERLAY)
    c1=$(cpu_ticks)
    cpu_ms=$(( (c1 - c0) * 10 ))
    echo "  overlay[$r]: $out cpu_ms=$cpu_ms"
    eval "$out"
    ov_tunes+=("$tune_ms"); ov_cpus+=("$cpu_ms")
done
echo "OVERLAY_MEDIAN: tune_ms=$(median_list "${ov_tunes[@]}") cpu_ms=$(median_list "${ov_cpus[@]}")"

# 1b. Full warm resume from Home screen (onStop/tv.reset -> onRestart/onStart/tune)
warm_tunes=(); warm_plays=(); warm_videos=(); warm_cpus=()
for r in $(seq "$runs"); do
    sh_dev "am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1; sleep 2.2"
    c0=$(cpu_ticks)
    out=$(sh_dev "logcat -v monotonic -c 2>/dev/null || logcat -c; log -t Bench WARM; am start -n $comp >/dev/null 2>&1; sleep 3.5; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D" | parse_delta_ms WARM)
    c1=$(cpu_ticks)
    cpu_ms=$(( (c1 - c0) * 10 ))
    echo "  warm_home[$r]: $out cpu_ms=$cpu_ms"
    eval "$out"
    warm_tunes+=("$tune_ms"); warm_plays+=("$play_ms"); warm_videos+=("$video_ms"); warm_cpus+=("$cpu_ms")
done
echo "WARM_HOME_MEDIAN: tune_ms=$(median_list "${warm_tunes[@]}") play_ms=$(median_list "${warm_plays[@]}") video_ms=$(median_list "${warm_videos[@]}") cpu_ms=$(median_list "${warm_cpus[@]}")"

# 2. Single-press zap records (3 CH+ then 3 CH- over identical channels starting at ch 18)
settle_ch18
sh_dev "dumpsys gfxinfo $pkg reset >/dev/null 2>&1"
zap_tunes=(); zap_plays=(); zap_videos=()
idx=0
c_zap0=$(cpu_ticks)
for key in 166 166 166 167 167 167; do
    idx=$((idx + 1))
    out=$(sh_dev "logcat -c; log -t Bench ZAP; input keyevent $key; sleep 2.6; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D" | parse_delta_ms ZAP)
    echo "  zap[$idx] (key=$key): $out"
    eval "$out"
    zap_tunes+=("$tune_ms"); zap_plays+=("$play_ms"); zap_videos+=("$video_ms")
done
c_zap1=$(cpu_ticks)
zap_cpu_ms=$(( (c_zap1 - c_zap0) * 10 ))
med_zap=$(median_list "${zap_tunes[@]}")
net_zap="NA"
if [[ "$med_zap" =~ ^[0-9]+$ && "$input_ovh" =~ ^[0-9]+$ ]]; then
    net_zap=$(( med_zap - input_ovh ))
fi
echo "ZAP_MEDIAN: first_zap_tune_ms=${zap_tunes[0]} tune_ms=$med_zap net_tune_ms=$net_zap play_ms=$(median_list "${zap_plays[@]}") video_ms=$(median_list "${zap_videos[@]}") total_6zap_cpu_ms=$zap_cpu_ms"

gfx=$(sh_dev "dumpsys gfxinfo $pkg")
frames=$(grep -m1 'Total frames rendered' <<<"$gfx" | awk '{print $NF}' || true)
janky=$(grep -m1 'Janky frames:' <<<"$gfx" | sed 's/.*Janky frames: //' || true)
p50=$(grep -m1 '50th percentile' <<<"$gfx" | awk '{print $NF}' || true)
p90=$(grep -m1 '90th percentile' <<<"$gfx" | awk '{print $NF}' || true)
p99=$(grep -m1 '99th percentile' <<<"$gfx" | awk '{print $NF}' || true)

# 3a. Rapid triple-tap burst in a single input JVM (tests <100ms key drop vs coalescing)
settle_ch18
rapid_log=$(sh_dev "logcat -c; log -t Bench RAPID; input keyevent 166 166 166; sleep 3.2; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D")
rapid_out=$(parse_delta_ms RAPID <<<"$rapid_log")
rapid_uri=$(grep 'TvInputSession: onTune:' <<<"$rapid_log" | tail -n1 | sed -E 's/.*onTune: ([^ ,]+).*/\1/' || true)
echo "BURST_RAPID_3CH_UP: $rapid_out final_uri=${rapid_uri:-NA}"

# 3b. Spaced 3-tap burst (3 sequential input invocations)
settle_ch18
burst_log=$(sh_dev "logcat -c; log -t Bench BURST; input keyevent 166; input keyevent 166; input keyevent 166; sleep 3.2; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D")
burst_out=$(parse_delta_ms BURST <<<"$burst_log")
burst_uri=$(grep 'TvInputSession: onTune:' <<<"$burst_log" | tail -n1 | sed -E 's/.*onTune: ([^ ,]+).*/\1/' || true)
echo "BURST_3CH_UP: $burst_out final_uri=${burst_uri:-NA}"

# 4. Direct digit entry: move to ch 19 first, then type "18" WITHOUT pressing Enter (single JVM)
digit_out=$(sh_dev "input keyevent 8 16 66; sleep 3.2; logcat -c; log -t Bench DIGIT; input keyevent 8 15; sleep 4.2; logcat -v monotonic -d -s Bench:I com.tcl.tvinput.TvInputSession:D" | parse_delta_ms DIGIT)
echo "DIGIT_18: $digit_out"

pss_kb=$(sh_dev "dumpsys meminfo $pkg" | grep -m1 -E '^ +TOTAL( PSS:)? ' | awk '{print ($2 ~ /^[0-9]+$/) ? $2 : $3}')
echo "RESOURCES: frames=${frames:-0} janky=\"${janky:-NA}\" p50=${p50:-NA} p90=${p90:-NA} p99=${p99:-NA} pss_kb=$pss_kb pss_mb=$((pss_kb / 1024))"
