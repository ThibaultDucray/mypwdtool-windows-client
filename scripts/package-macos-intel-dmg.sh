#!/usr/bin/env bash
# Builds an x86_64 (Intel) macOS DMG of the desktop app via Rosetta, for older Intel Macs
# (e.g. Monterey). Run from an Apple Silicon Mac with:
#   - Rosetta installed (softwareupdate --install-rosetta)
#   - An Intel Homebrew prefix at /usr/local (arch -x86_64 /bin/bash -c "$(curl -fsSL \
#     https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)")
#   - x86_64 openjdk@21 installed under it: arch -x86_64 /usr/local/bin/brew install openjdk@21
#
# Gradle's own `packageDmg` task is currently broken on newer macOS: jpackage tags every .app
# bundle with a com.apple.FinderInfo extended attribute, and this OS's codesign rejects that
# outright ("resource fork, Finder information, or similar detritus not allowed") — a jpackage/
# codesign incompatibility unrelated to this project's code or to Homebrew's JDK. Confirmed
# 2026-08-31: it happens regardless of whether a custom app icon is set. Workaround: run
# createDistributable (it builds the full .app, only failing at jpackage's own internal codesign
# step at the very end), strip the offending xattr, codesign manually, then package the DMG with
# hdiutil instead of Gradle's packageDmg task.

set -euo pipefail

JAVA_HOME_X86="/usr/local/opt/openjdk@21"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
APP_NAME="MyPwdTool"
APP_BUNDLE="$REPO_ROOT/desktopApp/build/compose/binaries/main/app/$APP_NAME.app"
DMG_DIR="$REPO_ROOT/desktopApp/build/compose/binaries/main/dmg"
# Was hardcoded "-1.0.dmg" regardless of the app's actual appVersion — confirmed live
# 2026-09-03: produced a file literally named MyPwdTool-1.0.dmg containing a 1.1.0 build. Read
# the real version out of build.gradle.kts's `appVersion` val instead of letting the two silently
# drift apart again. Major.minor only (matching the MSI's own "-windows" naming via
# renameWindowsInstaller in build.gradle.kts) plus an explicit "-intel-mac" suffix — ambiguous
# without it once distributed alongside a same-version-numbered Apple Silicon/Windows build.
APP_VERSION_FULL="$(grep -m1 '^val appVersion = "' "$REPO_ROOT/desktopApp/build.gradle.kts" | sed -E 's/.*"([^"]+)".*/\1/')"
APP_VERSION="$(echo "$APP_VERSION_FULL" | cut -d. -f1,2)"
DMG_PATH="$DMG_DIR/$APP_NAME-$APP_VERSION-intel-mac.dmg"
STAGE_DIR="$(mktemp -d /tmp/mypwdtool-dmg-stage.XXXXXX)"

if [ ! -x "$JAVA_HOME_X86/bin/java" ]; then
  echo "error: x86_64 openjdk@21 not found at $JAVA_HOME_X86" >&2
  echo "install it with: arch -x86_64 /usr/local/bin/brew install openjdk@21" >&2
  exit 1
fi

# The packaged JVM's libfontmanager.dylib (needed the moment any AWT/Compose window is shown —
# confirmed live 2026-09-12) dlopens harfbuzz via a hardcoded absolute Homebrew path baked in at
# the JDK's own build time, not something this script controls. Missing on the *building* machine
# only fails silently until the DMG is actually run on a target Mac lacking the same Intel
# Homebrew package — check for it here instead, so packaging fails loudly and immediately.
if [ ! -f "/usr/local/opt/harfbuzz/lib/libharfbuzz.0.dylib" ]; then
  echo "error: harfbuzz not found at /usr/local/opt/harfbuzz/lib/libharfbuzz.0.dylib" >&2
  echo "install it with: arch -x86_64 /usr/local/bin/brew install harfbuzz" >&2
  echo "(needed on every target Mac too, not just this build machine — it's a runtime dependency" >&2
  echo " of the bundled JVM's font manager, not baked into the .app/DMG itself)" >&2
  exit 1
fi

cleanup() { rm -rf "$STAGE_DIR"; }
trap cleanup EXIT

cd "$REPO_ROOT"

echo "==> Building x86_64 app image (createDistributable, expected to fail at jpackage's internal codesign step)..."
rm -rf "$REPO_ROOT/desktopApp/build/compose/binaries"
arch -x86_64 env JAVA_HOME="$JAVA_HOME_X86" ./gradlew :desktopApp:createDistributable \
  -Pcompose.desktop.packaging.checkJdkVendor=false || true

if [ ! -d "$APP_BUNDLE" ]; then
  echo "error: $APP_BUNDLE was not created — createDistributable failed before building the app image, not just at signing." >&2
  exit 1
fi

echo "==> Stripping extended attributes and re-signing (ad hoc)..."
xattr -cr "$APP_BUNDLE"
arch -x86_64 /usr/bin/codesign -s - --force "$APP_BUNDLE"
arch -x86_64 /usr/bin/codesign -vvv "$APP_BUNDLE"

echo "==> Building DMG with hdiutil..."
cp -R "$APP_BUNDLE" "$STAGE_DIR/"
xattr -cr "$STAGE_DIR/$APP_NAME.app"
ln -s /Applications "$STAGE_DIR/Applications"
mkdir -p "$DMG_DIR"
hdiutil create -volname "$APP_NAME" -srcfolder "$STAGE_DIR" -ov -format UDZO "$DMG_PATH"

echo "==> Done: $DMG_PATH"
file "$STAGE_DIR/$APP_NAME.app/Contents/MacOS/$APP_NAME"
