#!/bin/sh
# Erzeugt Favicon, Apple-Touch-Icon und Manifest-Symbole aus den SVG-Quellen.
# Braucht rsvg-convert (librsvg) und ImageMagick (magick).
#   sh site/tools/icons/render.sh
set -eu
cd "$(dirname "$0")/../.."   # site/
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

rsvg-convert -w 180 -h 180 tools/icons/icon-square.svg -o apple-touch-icon.png
rsvg-convert -w 192 -h 192 favicon.svg -o assets/img/icon-192.png
rsvg-convert -w 512 -h 512 favicon.svg -o assets/img/icon-512.png
rsvg-convert -w 512 -h 512 tools/icons/icon-maskable.svg -o assets/img/icon-maskable-512.png

for s in 16 32 48; do
  rsvg-convert -w "$s" -h "$s" favicon.svg -o "$TMP/fav-$s.png"
done
magick "$TMP/fav-16.png" "$TMP/fav-32.png" "$TMP/fav-48.png" favicon.ico

# PNGs ohne Metadaten (kleiner, reproduzierbar)
for f in apple-touch-icon.png assets/img/icon-192.png assets/img/icon-512.png assets/img/icon-maskable-512.png; do
  magick "$f" -strip -define png:compression-level=9 "$f"
done
ls -l favicon.ico apple-touch-icon.png assets/img/icon-*.png
