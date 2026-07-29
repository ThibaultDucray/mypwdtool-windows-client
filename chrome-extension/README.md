# Chrome extension (Windows)

This is a straight copy of the macOS project's `Chrome Extension/` folder (browser-side JS is
OS-agnostic — see `project_roadmap.md` memory's Windows Chrome extension scoping note). Kept out
of that folder's `native-messaging-host/` subdirectory on purpose: that's the macOS
`install.sh`/manifest-template flow, which doesn't apply here — on Windows, `desktopApp`'s
Settings dialog ("Chrome Extension (Windows)" section) registers the native-messaging host
directly via `NativeHostInstaller.kt`, no separate script needed.

## Loading it

1. `chrome://extensions` → enable Developer mode → "Load unpacked" → select this folder.
2. Copy the extension's ID from that same page.
3. Open MyPwdTool → Settings → "Chrome Extension (Windows)" → paste the ID → Register.
4. Fully quit and relaunch Chrome (not just close the window) so it picks up the new
   native-messaging host registry key.

If `background.js`/`content.js`/`popup.*` ever change on the macOS side, re-copy them here to
keep the two in sync — they're intentionally the same files, not a fork.
