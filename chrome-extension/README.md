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

If `background.js`/`content.js`/`popup.*`/`options.*` ever change on the macOS side, re-copy them
here to keep the two in sync — they're intentionally the same files, not a fork.

## Settings

Extension settings live at `options.html` (gear icon in the popup, or `chrome://extensions` →
Details → Extension options). Currently just one: **"Show suggestions while typing"** (off by
default) — when enabled, focusing a login form's username/password field shows a dropdown of
matching entries right under the field (filtered as you type), instead of only being able to fill
via the toolbar icon's popup. Stored in `browser.storage.local` under `inlineSuggestionsEnabled`,
read directly by `content.js`.
