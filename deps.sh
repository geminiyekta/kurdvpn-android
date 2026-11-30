#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p .dependencies
cd .dependencies
temp="$(mktemp -d "$PWD/download.XXXXXXXX")"
trap 'rm -rf -- "$temp"' EXIT

fetch() {
  local asset="$1" digest="$2" url="$3"
  if [[ -f "$asset" ]] && printf '%s  %s\n' "$digest" "$asset" | sha256sum --check --status; then return; fi
  curl --disable --proto '=https' --proto-redir '=https' --fail --silent --show-error --location \
    --retry 2 --max-time 120 --output "$temp/$asset" "$url"
  printf '%s  %s\n' "$digest" "$temp/$asset" | sha256sum --check
  mv "$temp/$asset" "$asset"
}

fetch xray.aar 7d428665a2c56f6f9beefe3b18e785af1100cc0dc1da39fbfc0691bff7526859 \
  https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.11.26/libv2ray.aar
fetch hev-apk.zip 00062932a45dfa609c40f02bc7af4753dc9b4811da7ebf675804d66948a6ebd9 \
  https://github.com/2dust/v2rayNG/releases/download/2.3.15/v2rayNG_2.3.15-fdroid_arm64-v8a.apk
fetch master.zip 324b2e5d1d888cb8c34d5fd61d4eddaa72c9c5af37c5210a11dea53606ebd560 \
  https://github.com/masterking32/MasterDnsVPN/releases/download/v2026.11.18.210322-7198b45/MasterDnsVPN_Client_Termux_ARM64.zip

mkdir -p "$temp/arm64-v8a"
unzip -p xray.aar classes.jar > "$temp/xray.jar"
unzip -p xray.aar jni/arm64-v8a/libgojni.so > "$temp/arm64-v8a/libgojni.so"
unzip -p hev-apk.zip lib/arm64-v8a/libhev-socks5-tunnel.so > "$temp/arm64-v8a/libhev-socks5-tunnel.so"
unzip -p master.zip MasterDnsVPN_Client_Termux_ARM64_v2026.11.18.210322-7198b45 > "$temp/arm64-v8a/libmasterdnsvpn.so"
mkdir -p arm64-v8a
mv "$temp/arm64-v8a/"*.so arm64-v8a/
mv "$temp/xray.jar" xray.jar
