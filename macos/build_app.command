#!/usr/bin/env bash
set -euo pipefail
export COPYFILE_DISABLE=1

APP_NAME="Malgeul"
BUNDLE_ID="com.sulhee.malgeul.macos"
VERSION="1.0.0"
BUILD_NUMBER="19"
MIN_MACOS="14.0"
# Keep empty in source archives; override via PREFERRED_TEAM_ID or SIGN_IDENTITY env vars if desired.
PREFERRED_TEAM_ID="${PREFERRED_TEAM_ID:-}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SOURCES_DIR="${SCRIPT_DIR}/Sources"
RESOURCES_SRC="${SCRIPT_DIR}/Resources"
ENTITLEMENTS_PATH="${RESOURCES_SRC}/Malgeul.entitlements"

choose_output_dir() {
  local candidates=()
  if [[ -n "${OUT_DIR:-}" ]]; then
    candidates+=("${OUT_DIR}")
  fi
  candidates+=("${HOME}/Desktop" "${HOME}/Downloads/${APP_NAME}" "${SCRIPT_DIR}/build")

  for dir in "${candidates[@]}"; do
    if mkdir -p "${dir}" 2>/dev/null; then
      local probe="${dir}/.malgeul_write_probe_$$"
      if touch "${probe}" 2>/dev/null; then
        rm -f "${probe}"
        echo "${dir}"
        return 0
      fi
    fi
  done

  echo "ERROR: Could not find a writable output directory." >&2
  return 1
}

if [[ "$(uname -s)" != "Darwin" ]]; then
  echo "ERROR: Malgeul macOS must be built on macOS with Command Line Tools (swiftc)." >&2
  exit 1
fi

if ! command -v swiftc >/dev/null 2>&1; then
  echo "ERROR: swiftc not found. Install Xcode Command Line Tools with: xcode-select --install" >&2
  exit 1
fi

DEST_DIR="$(choose_output_dir)"
DEST_APP="${DEST_DIR}/${APP_NAME}.app"

# Stage all build, assembly, xattr stripping, codesign, and verification OUTSIDE iCloud/FileProvider.
STAGE_ROOT="$(mktemp -d /tmp/malgeul-build.XXXXXX)"
trap 'rm -rf "${STAGE_ROOT}"' EXIT

STAGE_APP="${STAGE_ROOT}/${APP_NAME}.app"
CONTENTS_DIR="${STAGE_APP}/Contents"
MACOS_DIR="${CONTENTS_DIR}/MacOS"
RESOURCES_DIR="${CONTENTS_DIR}/Resources"
BINARY_PATH="${MACOS_DIR}/${APP_NAME}"

echo "==> Staging directory: ${STAGE_ROOT}"
echo "==> Final output: ${DEST_APP}"
echo "==> Building ${APP_NAME} v${VERSION} (Build ${BUILD_NUMBER}, ${BUNDLE_ID})"

mkdir -p "${MACOS_DIR}" "${RESOURCES_DIR}"

SWIFT_FILES=(
  "${SOURCES_DIR}/Models/TranscriptionModel.swift"
  "${SOURCES_DIR}/Models/AudioFormatOption.swift"
  "${SOURCES_DIR}/Models/TranscriptionRecord.swift"
  "${SOURCES_DIR}/Models/CustomWords.swift"
  "${SOURCES_DIR}/Models/AppSettings.swift"
  "${SOURCES_DIR}/Services/L10n.swift"
  "${SOURCES_DIR}/Services/ServerUrlPolicy.swift"
  "${SOURCES_DIR}/Services/TranscriptionAPIConfig.swift"
  "${SOURCES_DIR}/Services/KeychainHelper.swift"
  "${SOURCES_DIR}/Services/DiagnosticsLogStore.swift"
  "${SOURCES_DIR}/Services/UpdateChecker.swift"
  "${SOURCES_DIR}/Services/HistoryStore.swift"
  "${SOURCES_DIR}/Services/TranscriptionClient.swift"
  "${SOURCES_DIR}/Services/CustomWordsClient.swift"
  "${SOURCES_DIR}/Services/CustomWordsStore.swift"
  "${SOURCES_DIR}/Services/AudioRecorderService.swift"
  "${SOURCES_DIR}/Services/AudioSilenceDetector.swift"
  "${SOURCES_DIR}/Services/GlobalHotKeyManager.swift"
  "${SOURCES_DIR}/Services/AutoPasteService.swift"
  "${SOURCES_DIR}/UI/FloatingHUDPanel.swift"
  "${SOURCES_DIR}/UI/LogExportHelper.swift"
  "${SOURCES_DIR}/UI/CustomWordsWindowController.swift"
  "${SOURCES_DIR}/UI/SettingsWindowController.swift"
  "${SOURCES_DIR}/AppDelegate.swift"
  "${SOURCES_DIR}/main.swift"
)

FRAMEWORKS=(
  -framework AppKit
  -framework Foundation
  -framework AVFoundation
  -framework CoreAudio
  -framework Carbon
  -framework CoreGraphics
  -framework ApplicationServices
  -framework Security
  -framework Combine
)

HOST_ARCH="$(uname -m)"
if [[ "${UNIVERSAL:-0}" == "1" ]]; then
  echo "==> Compiling universal binary (arm64 + x86_64)..."
  swiftc -O -swift-version 5 -target "arm64-apple-macos${MIN_MACOS}" \
    "${SWIFT_FILES[@]}" "${FRAMEWORKS[@]}" -o "${STAGE_ROOT}/${APP_NAME}_arm64"
  swiftc -O -swift-version 5 -target "x86_64-apple-macos${MIN_MACOS}" \
    "${SWIFT_FILES[@]}" "${FRAMEWORKS[@]}" -o "${STAGE_ROOT}/${APP_NAME}_x86_64"
  lipo -create "${STAGE_ROOT}/${APP_NAME}_arm64" "${STAGE_ROOT}/${APP_NAME}_x86_64" -output "${BINARY_PATH}"
else
  echo "==> Compiling for ${HOST_ARCH}-apple-macos${MIN_MACOS}..."
  swiftc -O -swift-version 5 -target "${HOST_ARCH}-apple-macos${MIN_MACOS}" \
    "${SWIFT_FILES[@]}" "${FRAMEWORKS[@]}" -o "${BINARY_PATH}"
fi
chmod 0755 "${BINARY_PATH}"

# Copy localization bundles (en.lproj, ko.lproj) without extended attributes
for lproj in en.lproj ko.lproj; do
  if [[ -d "${RESOURCES_SRC}/${lproj}" ]]; then
    ditto --noextattr --noqtn "${RESOURCES_SRC}/${lproj}" "${RESOURCES_DIR}/${lproj}"
  else
    echo "ERROR: Missing localization directory: ${RESOURCES_SRC}/${lproj}" >&2
    exit 1
  fi
done

# Build AppIcon.icns from bundled AppIcon.iconset
if [[ -d "${RESOURCES_SRC}/AppIcon.iconset" ]] && command -v iconutil >/dev/null 2>&1; then
  echo "==> Generating AppIcon.icns..."
  iconutil -c icns "${RESOURCES_SRC}/AppIcon.iconset" -o "${RESOURCES_DIR}/AppIcon.icns"
fi

cat > "${CONTENTS_DIR}/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleLocalizations</key>
    <array>
        <string>en</string>
        <string>ko</string>
    </array>
    <key>CFBundleDisplayName</key>
    <string>${APP_NAME}</string>
    <key>CFBundleExecutable</key>
    <string>${APP_NAME}</string>
    <key>CFBundleIconFile</key>
    <string>AppIcon</string>
    <key>CFBundleIdentifier</key>
    <string>${BUNDLE_ID}</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>${APP_NAME}</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${BUILD_NUMBER}</string>
    <key>LSMinimumSystemVersion</key>
    <string>${MIN_MACOS}</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSMicrophoneUsageDescription</key>
    <string>Malgeul needs microphone access to record voice audio and send it to your configured transcription server.</string>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Malgeul connects to your private Tailscale or local transcription server over the network.</string>
    <key>NSAppTransportSecurity</key>
    <dict>
        <key>NSAllowsArbitraryLoads</key>
        <true/>
    </dict>
    <key>NSHumanReadableCopyright</key>
    <string>Copyright © 2026 Seolhee. All rights reserved.</string>
    <key>NSPrincipalClass</key>
    <string>NSApplication</string>
</dict>
</plist>
EOF

echo "==> Clearing extended attributes before signing..."
xattr -cr "${STAGE_APP}"

find_signing_identity() {
  if [[ -n "${SIGN_IDENTITY:-}" ]]; then
    echo "${SIGN_IDENTITY}"
    return 0
  fi

  local identities
  identities="$(security find-identity -v -p codesigning 2>/dev/null || true)"

  if [[ -n "${PREFERRED_TEAM_ID}" ]]; then
    local preferred
    preferred="$(echo "${identities}" | grep "Developer ID Application" | grep "(${PREFERRED_TEAM_ID})" | head -n 1 | sed -n 's/.*"\(.*\)".*/\1/p' || true)"
    if [[ -n "${preferred}" ]]; then
      echo "${preferred}"
      return 0
    fi
  fi

  local any_dev_id
  any_dev_id="$(echo "${identities}" | grep "Developer ID Application" | head -n 1 | sed -n 's/.*"\(.*\)".*/\1/p' || true)"
  if [[ -n "${any_dev_id}" ]]; then
    echo "${any_dev_id}"
    return 0
  fi

  return 1
}

if IDENTITY="$(find_signing_identity)"; then
  echo "==> Signing with Developer ID: ${IDENTITY}"
  if [[ ! -f "${ENTITLEMENTS_PATH}" ]]; then
    echo "ERROR: Missing entitlements file: ${ENTITLEMENTS_PATH}" >&2
    exit 1
  fi
  codesign --force --options runtime --timestamp --entitlements "${ENTITLEMENTS_PATH}" --sign "${IDENTITY}" "${STAGE_APP}"
else
  if [[ "${ALLOW_ADHOC:-0}" == "1" ]]; then
    echo "==> WARNING: No Developer ID Application identity found. Proceeding with ad-hoc signing (ALLOW_ADHOC=1)."
    codesign --force --entitlements "${ENTITLEMENTS_PATH}" --sign - "${STAGE_APP}"
  else
    cat >&2 <<EOF
ERROR: No 'Developer ID Application' signing identity found in Keychain.
Install your Developer ID certificate, or run a local test build with:
  ALLOW_ADHOC=1 ./build_app.command
EOF
    exit 1
  fi
fi

echo "==> Clearing extended attributes before verification..."
xattr -cr "${STAGE_APP}"
echo "==> Verifying code signature in staging directory..."
codesign --verify --deep --strict --verbose=2 "${STAGE_APP}"
echo "==> Embedded entitlements:"
codesign -d --entitlements - "${STAGE_APP}" 2>&1 || true

echo "==> Copying verified app to ${DEST_APP}..."
rm -rf "${DEST_APP}"
ditto --noextattr --noqtn "${STAGE_APP}" "${DEST_APP}"
echo "==> Done: ${DEST_APP}"
