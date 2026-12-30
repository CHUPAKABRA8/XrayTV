#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIBS_DIR="$ROOT_DIR/app/libs"
ASSETS_DIR="$ROOT_DIR/app/src/main/assets"

mkdir -p "$LIBS_DIR" "$ASSETS_DIR"

fetch_file() {
  local name="$1"
  local url="$2"
  local dest="$3"
  local min_bytes="$4"

  echo "Downloading $name..."
  curl -fL --retry 3 --retry-delay 2 "$url" -o "$dest.tmp"
  local size
  size="$(wc -c < "$dest.tmp")"
  if [ "$size" -lt "$min_bytes" ]; then
    rm -f "$dest.tmp"
    echo "ERROR: $name is too small ($size bytes)" >&2
    exit 1
  fi
  mv "$dest.tmp" "$dest"
  echo "  OK -> $dest ($size bytes)"
}

fetch_file \
  "libv2ray.aar (AndroidLibXrayLite v26.12.22)" \
  "https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.12.22/libv2ray.aar" \
  "$LIBS_DIR/libv2ray.aar" \
  10000000

fetch_file \
  "geoip.dat (Loyalsoldier)" \
  "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat" \
  "$ASSETS_DIR/geoip.dat" \
  1000000

fetch_file \
  "geosite.dat (v2fly compact dlc.dat)" \
  "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat" \
  "$ASSETS_DIR/geosite.dat" \
  500000

echo "All binary dependencies are ready."
