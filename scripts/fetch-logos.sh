#!/usr/bin/env bash
# Copyright (C) 2026 Jorge Mateu
# SPDX-License-Identifier: GPL-3.0-only
# Download the channel logos Méliès shows on its banner. They are not in this repository: each logo
# belongs to its broadcaster. Without them the app builds and works, with its own badge on every channel.
# Usage: scripts/fetch-logos.sh      then build as usual.
# Needs curl; with ImageMagick (magick) the logos are shrunk to WebP (about 300 kB in all),
# otherwise the original PNGs are kept as they are.
set -euo pipefail
cd "$(dirname "$0")/.."
src=https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/spain
out=app/src/main/res/drawable-nodpi
mkdir -p "$out"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failed=0
# ch_tve_1 in the mapping is tve-1-es.png upstream.
for name in $(grep -o '@drawable/ch_[a-z0-9_]*' scripts/channel_logos.xml | sort -u | sed 's|@drawable/||'); do
  file=$(sed 's/^ch_//; s/_/-/g' <<<"$name")-es.png
  if ! curl -fsS --retry 2 -o "$tmp/$name.png" "$src/$file"; then
    echo "not found upstream: $file" >&2
    failed=1
    continue
  fi
  rm -f "$out/$name".*
  if command -v magick >/dev/null; then
    magick "$tmp/$name.png" -resize 240x135 "$out/$name.webp"
  else
    cp "$tmp/$name.png" "$out/$name.png"
  fi
done
# A mapping that names a missing drawable breaks the build: only install it when every logo arrived.
if [ "$failed" = 1 ]; then
  echo "Some logos are missing: remove their lines from scripts/channel_logos.xml and run this again." >&2
  exit 1
fi
cp scripts/channel_logos.xml app/src/main/res/values/channel_logos.xml
echo "$(ls "$out"/ch_* | wc -l) logos in $out"
