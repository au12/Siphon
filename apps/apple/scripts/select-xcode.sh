#!/bin/bash
# Picks the newest Xcode 26 on the runner. Siphon builds with Xcode 26 so iOS keeps the traditional look
# (UIDesignRequiresCompatibility); the iOS 27 SDK ignores that key.
set -eu
app=$(ls -d /Applications/Xcode_26*.app 2>/dev/null | sort -V | tail -1 || true)
if [ -z "$app" ]; then
  echo "::warning::No Xcode 26 on this runner; using $(xcodebuild -version | head -1)"
else
  sudo xcode-select -s "$app/Contents/Developer"
fi
xcodebuild -version
