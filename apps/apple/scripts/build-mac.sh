#!/bin/sh
# Builds the Mac app that goes in a release: Siphon-<version>-mac.zip in apps/apple
# (a universal app, Apple silicon and Intel).
#
# Built plain, then signed with the Developer ID certificate that `apple-sign.sh setup` put in a keychain
# (SIGNED=1), and notarized and stapled when it also has the App Store Connect API key (NOTARIZE=1).
# Without the certificate it's signed ad hoc (macOS asks once before opening it).
#
# Needs: VERSION, BUILD_NUMBER; run after `xcodegen generate` in apps/apple. Keep this file parseable
# by macOS's /bin/bash 3.2 (no `case` inside $( ), no ${var,,}).
set -eu
cd "$(dirname "$0")/.."
tmp="${RUNNER_TEMP:-$(mktemp -d)}"
: "${VERSION:?VERSION is required}"
: "${BUILD_NUMBER:?BUILD_NUMBER is required}"
out="$(pwd)/Siphon-$VERSION-mac.zip"
log="$tmp/mac-build.log"

rm -rf "$tmp/mac" "$tmp/Siphon-macOS.xcarchive" && mkdir -p "$tmp/mac"
set +e
xcodebuild archive -project Siphon.xcodeproj -scheme SiphonMac -destination generic/platform=macOS \
  -archivePath "$tmp/Siphon-macOS.xcarchive" -clonedSourcePackagesDirPath "$tmp/spm" \
  CODE_SIGN_IDENTITY=- CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM= \
  MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$BUILD_NUMBER" > "$log" 2>&1
status=$?
set -e
grep -E "error:|ARCHIVE (SUCCEEDED|FAILED)" "$log" | head -200 || true
[ $status -eq 0 ] || { echo "::error::The Mac build failed"; exit 1; }
cp -R "$tmp/Siphon-macOS.xcarchive/Products/Applications/Siphon.app" "$tmp/mac/"
app="$tmp/mac/Siphon.app"

notarized=false
if [ "${SIGNED:-0}" = 1 ]; then
  bash scripts/apple-sign.sh app "$app" Siphon/Mac/Siphon.entitlements
  codesign -dvv "$app" 2>&1 | grep -q "^Authority=Developer ID Application" \
    || { codesign -dvv "$app" 2>&1 | head -20; echo "::error::The Mac app isn't signed with Developer ID"; exit 1; }
  if [ "${NOTARIZE:-0}" = 1 ]; then
    bash scripts/apple-sign.sh notarize "$app"
    xcrun stapler validate "$app" || { echo "::error::The Mac app has no notarization ticket stapled"; exit 1; }
    spctl --assess --type execute -vv "$app" 2>&1 | tee "$tmp/spctl.txt"
    grep -q "source=Notarized Developer ID" "$tmp/spctl.txt" || { echo "::error::Gatekeeper doesn't see the Mac app as notarized"; exit 1; }
    notarized=true
  fi
fi
codesign --verify --deep --strict "$app"
plist="$app/Contents/Info.plist"
echo "Version in the app: $(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$plist") ($(/usr/libexec/PlistBuddy -c 'Print CFBundleVersion' "$plist"))"
echo "Architectures: $(lipo -archs "$app/Contents/MacOS/Siphon")"
rm -f "$out"
ditto -c -k --sequesterRsrc --keepParent "$app" "$out"
if [ -n "${GITHUB_OUTPUT:-}" ]; then echo "notarized=$notarized" >> "$GITHUB_OUTPUT"; fi
echo "Mac app notarized: $notarized"
ls -la "$out"
