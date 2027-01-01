#!/usr/bin/env bash
set -euo pipefail

XCODEPROJ_NAME="sing-box"
APPLICATION_NAME="sing-box"
SCHEME_NAME="SFI"
BUILD_CONFIGURATION="${BUILD_CONFIGURATION:-Release}"
SING_BOX_REF="${SING_BOX_REF:-v1.15.0-beta.7}"
WORKSPACE_DIR="$(cd "$(dirname "$0")" && pwd)"

cd "${WORKSPACE_DIR}"

if [ ! -f "Frameworks/Libbox/Package.swift" ] || [ ! -d "Frameworks/Libbox/CLibbox.xcframework" ]; then
  echo "Frameworks/Libbox missing; building sing-ffi v2 Libbox (${SING_BOX_REF}) with slimmed tags and local patches..."
  rm -rf /tmp/sing-box-core /tmp/sing-tun-core
  git clone --depth 1 --branch "${SING_BOX_REF}" https://github.com/SagerNet/sing-box.git /tmp/sing-box-core
  pushd /tmp/sing-box-core >/dev/null
  SING_TUN_VER=$(go list -m -f '{{.Version}}' github.com/sagernet/sing-tun || true)
  if [ -f "${WORKSPACE_DIR}/patches/sing-tun-ios-buffer-pool.patch" ] && [ -n "${SING_TUN_VER}" ]; then
    SING_TUN_DIR=$(go mod download -json github.com/sagernet/sing-tun | python3 -c 'import json,sys; print(json.load(sys.stdin).get("Dir", ""))')
    if [ -n "${SING_TUN_DIR}" ] && [ -d "${SING_TUN_DIR}" ]; then
      cp -R "${SING_TUN_DIR}" /tmp/sing-tun-core
      chmod -R u+w /tmp/sing-tun-core
      git -C /tmp/sing-tun-core init -q
      if git -C /tmp/sing-tun-core apply --check "${WORKSPACE_DIR}/patches/sing-tun-ios-buffer-pool.patch"; then
        git -C /tmp/sing-tun-core apply "${WORKSPACE_DIR}/patches/sing-tun-ios-buffer-pool.patch"
        go mod edit -replace "github.com/sagernet/sing-tun=/tmp/sing-tun-core"
      else
        echo "Error: failed to apply patches/sing-tun-ios-buffer-pool.patch for sing-tun=${SING_TUN_VER}." >&2
        exit 1
      fi
    else
      echo "Error: could not locate module directory for sing-tun=${SING_TUN_VER}." >&2
      exit 1
    fi
  fi
  if [ -f "${WORKSPACE_DIR}/patches/sing-box-unified-delay.patch" ]; then
    if git apply --check "${WORKSPACE_DIR}/patches/sing-box-unified-delay.patch" 2>/dev/null; then
      git apply "${WORKSPACE_DIR}/patches/sing-box-unified-delay.patch"
    else
      echo "Warning: skipping patches/sing-box-unified-delay.patch for ${SING_BOX_REF}." >&2
    fi
  fi
  python3 -c '
import glob, json, os
DROP_TAGS = {
    "with_usbip", "with_openvpn", "with_openconnect",
    "with_cloudflared", "with_naive_outbound",
    "with_netbird", "with_ikev2", "with_sstp",
    "with_acme", "with_tailscale", "with_gvisor",
}
for path in sorted(glob.glob("release/DEFAULT_BUILD_TAGS*")):
    if not os.path.isfile(path):
        continue
    raw = open(path, "r", encoding="utf-8").read().strip()
    tags = [t.strip() for t in raw.split(",") if t.strip()]
    filtered = [t for t in tags if t not in DROP_TAGS]
    if filtered != tags:
        open(path, "w", encoding="utf-8").write(",".join(filtered) + "\n")
ffi_path = "experimental/libbox/ffi.json"
if os.path.isfile(ffi_path):
    cfg = json.load(open(ffi_path, "r", encoding="utf-8"))
    build = cfg.get("build", {})
    if isinstance(build.get("tags"), list):
        build["tags"] = [t for t in build["tags"] if t not in DROP_TAGS]
    for plat in cfg.get("platforms", []):
        if plat.get("type") == "apple":
            plat["targets"] = ["ios/arm64"]
        for key in ("tags_append", "tags_remove"):
            if isinstance(plat.get(key), list):
                plat[key] = [t for t in plat[key] if t not in DROP_TAGS]
    json.dump(cfg, open(ffi_path, "w", encoding="utf-8"), indent=2)
'
  go tool sing-ffi build experimental/libbox/ffi.json \
    --set "VERSION=${SING_BOX_REF}" \
    --set "OUT=/tmp/sing-box-core/build/ffi" \
    --platform apple
  popd >/dev/null
  mkdir -p Frameworks
  rm -rf Frameworks/Libbox
  cp -R /tmp/sing-box-core/build/ffi/Libbox Frameworks/Libbox
  rm -rf /tmp/sing-box-core /tmp/sing-tun-core
fi

rm -rf packages/Payload "packages/${APPLICATION_NAME}.tipa"

xcodebuild \
  -project "${XCODEPROJ_NAME}.xcodeproj" \
  -scheme "${SCHEME_NAME}" \
  -destination generic/platform=iOS \
  -configuration "${BUILD_CONFIGURATION}" \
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
cp -Rp "${APP_DIR}" packages/Payload/
(
  cd packages
  zip -qr "${APPLICATION_NAME}.tipa" Payload
  rm -rf Payload
)