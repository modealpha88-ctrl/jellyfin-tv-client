#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
python3 scripts/generate-project.py
xcodebuild -project Silvrflix.xcodeproj -target Silvrflix -configuration Release -sdk iphoneos ARCHS=arm64 CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" CONFIGURATION_BUILD_DIR="$PWD/build/Release-iphoneos" build
app="$PWD/build/Release-iphoneos/Silvrflix.app"
test -x "$app/Silvrflix"
test "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$app/Info.plist")" = "com.modealpha88.silvrflix.ios"
xcrun lipo -info "$app/Silvrflix" | grep arm64
mkdir -p output
tmp="$(mktemp -d)";trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/Payload"
ditto "$app" "$tmp/Payload/Silvrflix.app"
(cd "$tmp" && zip -qry "$OLDPWD/output/Silvrflix-iOS-1.0.0-unsigned.ipa" Payload)
unzip -t output/Silvrflix-iOS-1.0.0-unsigned.ipa
shasum -a 256 output/*.ipa > output/SHA256SUMS.txt
