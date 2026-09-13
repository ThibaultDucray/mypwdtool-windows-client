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
RUNTIME_LIB_DIR="$APP_BUNDLE/Contents/runtime/Contents/Home/lib"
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

# The packaged JVM's libfontmanager.dylib dlopens harfbuzz and freetype via hardcoded absolute
# Homebrew paths baked in at the JDK's own build time — confirmed live 2026-09-12 as an
# UnsatisfiedLinkError crash on startup on a real Intel Mac that had this DMG but not Homebrew
# itself. Installing these on the *building* machine (this script's earlier fix) only satisfies
# the check below — it does NOT help any target Mac, since the DMG doesn't bundle them: the dylib
# search happens on whichever machine actually runs the .app, and Homebrew is not something an
# end user should be expected to install just to run a password manager. Real fix: copy the whole
# dependency closure (found via `otool -L`, recursively) into the app bundle itself and rewrite
# every absolute reference to it via install_name_tool, so the .app carries what it needs and
# never touches Homebrew at runtime on any machine. Formula/libfile pairs below are this app's
# fully-resolved closure (harfbuzz -> freetype, glib, graphite2 -> freetype -> libpng -> gettext,
# pcre2 — everything else each of these links against is a system library, already on every Mac).
BUNDLED_LIBS=(
  "harfbuzz:libharfbuzz.0.dylib"
  "freetype:libfreetype.6.dylib"
  "glib:libglib-2.0.0.dylib"
  "graphite2:libgraphite2.3.dylib"
  "libpng:libpng16.16.dylib"
  "gettext:libintl.8.dylib"
  "pcre2:libpcre2-8.0.dylib"
)
for entry in "${BUNDLED_LIBS[@]}"; do
  formula="${entry%%:*}"
  libfile="${entry##*:}"
  src="/usr/local/opt/$formula/lib/$libfile"
  if [ ! -f "$src" ]; then
    echo "error: $formula not found at $src" >&2
    echo "install it with: arch -x86_64 /usr/local/bin/brew install $formula" >&2
    echo "(needed on THIS build machine only — it gets copied into the .app itself below, so" >&2
    echo " target Macs need nothing extra installed)" >&2
    exit 1
  fi
done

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

echo "==> Bundling harfbuzz/freetype and their dependency closure into the app (no more Homebrew at runtime)..."
for entry in "${BUNDLED_LIBS[@]}"; do
  formula="${entry%%:*}"
  libfile="${entry##*:}"
  cp "/usr/local/opt/$formula/lib/$libfile" "$RUNTIME_LIB_DIR/$libfile"
  chmod u+w "$RUNTIME_LIB_DIR/$libfile"
  # Give the copy an @rpath-relative identity instead of its old absolute Homebrew path, so
  # anything that links against it (including other bundled libs in this same loop) resolves it
  # from inside the app bundle. libfontmanager.dylib already carries an
  # `LC_RPATH @loader_path/.` pointing at this exact directory (confirmed via `otool -l`), so
  # `@rpath/<libfile>` resolves with no other rpath changes needed anywhere.
  install_name_tool -id "@rpath/$libfile" "$RUNTIME_LIB_DIR/$libfile"
done
# Second pass: rewrite every absolute-Homebrew-path reference, in every affected binary
# (libfontmanager.dylib itself plus every bundled lib that depends on another bundled lib), to
# the matching @rpath form. Must run after all copies/ids above so cross-references between
# bundled libs (e.g. harfbuzz -> freetype) resolve correctly too.
TARGETS=("$RUNTIME_LIB_DIR/libfontmanager.dylib")
for entry in "${BUNDLED_LIBS[@]}"; do
  TARGETS+=("$RUNTIME_LIB_DIR/${entry##*:}")
done
for target in "${TARGETS[@]}"; do
  for entry in "${BUNDLED_LIBS[@]}"; do
    formula="${entry%%:*}"
    libfile="${entry##*:}"
    old_path="/usr/local/opt/$formula/lib/$libfile"
    install_name_tool -change "$old_path" "@rpath/$libfile" "$target" 2>/dev/null || true
  done
done

echo "==> Stripping extended attributes and re-signing (ad hoc)..."
# Racy on newer macOS (confirmed live 2026-09-13, unrelated to the dylib bundling above): Finder/
# LaunchServices can re-tag a freshly-created .app directory with com.apple.FinderInfo again
# within moments of xattr -cr clearing it — codesign then fails with "resource fork, Finder
# information, or similar detritus not allowed" even though a strip immediately followed by
# codesign, with nothing else running in between, succeeds. Retry the pair a few times rather
# than gambling on a single attempt.
xattr -cr "$APP_BUNDLE"
codesign_attempt=0
until arch -x86_64 /usr/bin/codesign -s - --force "$APP_BUNDLE" 2>/tmp/mypwdtool-codesign-err.txt; do
  codesign_attempt=$((codesign_attempt + 1))
  if [ "$codesign_attempt" -ge 5 ]; then
    echo "error: codesign kept failing after 5 attempts:" >&2
    cat /tmp/mypwdtool-codesign-err.txt >&2
    exit 1
  fi
  echo "    codesign attempt $codesign_attempt failed (Finder re-tagged the bundle), retrying..."
  xattr -cr "$APP_BUNDLE"
done
arch -x86_64 /usr/bin/codesign -vvv "$APP_BUNDLE"

echo "==> Building DMG with hdiutil..."
cp -R "$APP_BUNDLE" "$STAGE_DIR/"
xattr -cr "$STAGE_DIR/$APP_NAME.app"
ln -s /Applications "$STAGE_DIR/Applications"
mkdir -p "$DMG_DIR"
hdiutil create -volname "$APP_NAME" -srcfolder "$STAGE_DIR" -ov -format UDZO "$DMG_PATH"

echo "==> Done: $DMG_PATH"
file "$STAGE_DIR/$APP_NAME.app/Contents/MacOS/$APP_NAME"
