#!/usr/bin/env bash
# Copyright (C) 2026 Jorge Mateu
# SPDX-License-Identifier: GPL-3.0-only
# Smoothness of Méliès's own UI on either TV: channel list (open, 10 down, 10 up, close) and 4 zaps
# (banner), from `dumpsys gfxinfo` reset just before. Méliès must already be on screen.
# Usage: scripts/bench-fluid.sh <device> [rounds]
set -euo pipefail
dev=$1
rounds=${2:-3}
pkg=com.melies.tv
sh() { adb -s "$dev" shell "$@" | tr -d '\r'; }
for r in $(seq "$rounds"); do
    sh dumpsys gfxinfo "$pkg" reset >/dev/null
    sh 'input keyevent 23; sleep 0.8; for i in 1 2 3 4 5 6 7 8 9 10; do input keyevent 20; done; for i in 1 2 3 4 5 6 7 8 9 10; do input keyevent 19; done; input keyevent 4; sleep 0.8; input keyevent 166; sleep 2; input keyevent 167; sleep 2; input keyevent 166; sleep 2; input keyevent 167; sleep 2'
    g=$(sh dumpsys gfxinfo "$pkg")
    frames=$(grep -m1 'Total frames rendered' <<<"$g" | awk '{print $NF}')
    janky=$(grep -m1 'Janky frames:' <<<"$g" | sed 's/.*Janky frames: //')
    pct() { grep -m1 "$1th percentile" <<<"$g" | awk '{print $NF}'; }
    echo "fluid[$r]: frames=$frames janky=\"$janky\" p50=$(pct 50) p90=$(pct 90) p99=$(pct 99)"
done
