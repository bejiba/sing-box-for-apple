#!/usr/bin/env bash
set -euo pipefail

XCODEPROJ_NAME="sing-box"
APPLICATION_NAME="sing-box"
SCHEME_NAME="SFI"

rm -rf packages/Payload "packages/${APPLICATION_NAME}.tipa"

xcodebuild \
  -project "${XCODEPROJ_NAME}.xcodeproj" \
  -scheme "${SCHEME_NAME}" \
  -destination generic/platform=iOS \
  -configuration Debug \
  -sdk iphoneos \
  build install \
  STRIP_INSTALLED_PRODUCT=NO \
  ARCHS=arm64 \
  CODE_SIGNING_ALLOWED=NO \
  ALWAYS_EMBED_SWIFT_STANDARD_LIBRARIES=NO \
  ENABLE_BITCODE=NO \
  DSTROOT="packages/"

APP_DIR="packages/Applications/${APPLICATION_NAME}.app"
EXT_BIN="${APP_DIR}/PlugIns/Extension.appex/Extension"
INTENTS_BIN="${APP_DIR}/Extensions/IntentsExtension.appex/IntentsExtension"

test -f "${APP_DIR}/${APPLICATION_NAME}"
test -f "${EXT_BIN}"

ldid -SSFI/SFI.entitlements "${APP_DIR}/${APPLICATION_NAME}"
ldid -SExtension/Extension.entitlements "${EXT_BIN}"

if [ -f "${INTENTS_BIN}" ]; then
  ldid -SIntentsExtension/IntentsExtension.entitlements "${INTENTS_BIN}"
elif [ -f "${APP_DIR}/PlugIns/IntentsExtension.appex/IntentsExtension" ]; then
  ldid -SIntentsExtension/IntentsExtension.entitlements "${APP_DIR}/PlugIns/IntentsExtension.appex/IntentsExtension"
else
  echo "Warning: IntentsExtension.appex not found; skipping signing for it." >&2
fi

mkdir -p packages/Payload
cp -rp "${APP_DIR}" packages/Payload/
(
  cd packages
  zip -qr "${APPLICATION_NAME}.tipa" Payload
  rm -rf Payload
)