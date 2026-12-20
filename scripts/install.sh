#!/usr/bin/env bash
# Copyright (C) 2026 Jorge Mateu
# SPDX-License-Identifier: GPL-3.0-only
# Install Méliès TV on a connected Android TV. Usage: scripts/install.sh <device> [apk]
# Without [apk], the build for that TV's brand: tcl or sony (./gradlew assembleRelease builds both).
set -euo pipefail
dev=$1
brand=$(adb -s "$dev" shell getprop ro.product.manufacturer | tr -d '\r' | tr '[:upper:]' '[:lower:]')
apk=${2:-app/build/outputs/apk/$brand/release/app-$brand-release.apk}
pkg=com.melies.tv

adb -s "$dev" install -r "$apk"
# A sideloaded app runs interpreted until Android has profiled it; compile it up front.
adb -s "$dev" shell cmd package compile -m speed -f "$pkg"
# Reads the channel list the TV's tuner service stored (otherwise the app asks on first start).
adb -s "$dev" shell pm grant "$pkg" android.permission.READ_TV_LISTINGS
# The TV button opens Méliès, and on TCL Méliès comes back after TCL's guide: its accessibility
# service, added to the ones already on (never replacing them).
svc="$pkg/$pkg.TvKeyService"
on=$(adb -s "$dev" shell settings get secure enabled_accessibility_services | tr -d '\r')
case ":$on:" in
    *":$svc:"*) ;;
    ":null:" | "::") adb -s "$dev" shell settings put secure enabled_accessibility_services "$svc" ;;
    *) adb -s "$dev" shell settings put secure enabled_accessibility_services "$on:$svc" ;;
esac
adb -s "$dev" shell settings put secure accessibility_enabled 1
# Lets Méliès switch that service on again after a force-stop (Android switches it off).
adb -s "$dev" shell pm grant "$pkg" android.permission.WRITE_SECURE_SETTINGS
