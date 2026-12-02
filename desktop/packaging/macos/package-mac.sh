#!/usr/bin/env bash
# Ad-hoc signs the jpackage app bundle of :desktop:app:createDistributable and wraps it as .zip and/or .dmg.
# Normally run by `./gradlew :desktop:app:packageMacZip :desktop:app:packageMacDmg` (see MacPackaging.kt), which passes
# the arguments in. macOS only (codesign, ditto, hdiutil).
# Usage: desktop/packaging/macos/package-mac.sh <app-bundle> <version> <arch: arm64|x86_64> <out-dir> <zip|dmg>
#
# Unsigned alpha: the bundle is ad-hoc signed (`codesign -s -`) because Apple silicon refuses to run unsigned code;
# users still open the first launch with right-click > Open (docs: release notes).
set -euo pipefail

app="$1"
version="$2"
arch="$3"
out="$4"
kind="$5"

[ -d "$app/Contents/MacOS" ] || { echo "run ./gradlew :desktop:app:createDistributable first (no app bundle at $app)" >&2; exit 1; }
mkdir -p "$out"
base="SameSame-notes-$version-macos-$arch"

# Ad-hoc signature over the whole bundle incl. the bundled JBR (the plan's command). Re-signing a signed bundle is fine.
codesign --force --deep --timestamp=none -s - "$app"
codesign --verify --deep --strict "$app"

case "$kind" in
  zip)
    rm -f "$out/$base.zip"
    # ditto keeps the code signature, symlinks and extended attributes that plain `zip` can break.
    ditto -c -k --sequesterRsrc --keepParent "$app" "$out/$base.zip"
    echo "wrote $out/$base.zip"
    ;;
  dmg)
    work="$(mktemp -d)"
    trap 'rm -rf "$work"' EXIT
    ditto "$app" "$work/$(basename "$app")"
    ln -s /Applications "$work/Applications"
    rm -f "$out/$base.dmg"
    # hdiutil is occasionally "Resource busy" on CI runners right after codesign; retry a few times.
    for attempt in 1 2 3 4; do
      if hdiutil create -volname "SameSame notes" -srcfolder "$work" -ov -format UDZO "$out/$base.dmg"; then break; fi
      [ "$attempt" -lt 4 ] || { echo "hdiutil failed after $attempt attempts" >&2; exit 1; }
      sleep $((attempt * 5))
    done
    echo "wrote $out/$base.dmg"
    ;;
  *)
    echo "unknown kind '$kind' (use zip or dmg)" >&2
    exit 2
    ;;
esac
