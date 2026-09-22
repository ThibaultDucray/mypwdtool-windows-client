# Firefox extension (Windows)

This is a straight copy of the macOS project's `Firefox Extension/` folder (browser-side JS is
OS-agnostic — see `project_roadmap.md` memory's Firefox extension scoping note, item 7b). Unlike
`chrome-extension/`, this folder does **not** include `browser-polyfill.js` — Firefox already
provides a real, native, promise-based `browser.*` API, so the Chrome-oriented polyfill isn't
needed (and couldn't be loaded the same way regardless — see `background.js`'s own comment).

## Loading it

1. `about:debugging#/runtime/this-firefox` → "Load Temporary Add-on…" → select this folder's
   `manifest.json`. (Temporary add-ons are removed when Firefox restarts — for anything longer,
   the extension needs to go through `addons.mozilla.org`'s signing process, even for
   self-distribution.)
2. This extension's ID is fixed in `manifest.json` (`browser_specific_settings.gecko.id`:
   `mypwdtool@mypwdtool.com`) — unlike Chrome/Edge, Firefox doesn't assign one, so there's nothing
   to copy-paste.
3. Open MyPwdTool → Settings → "Firefox Extension" → Register (no ID field needed, since it's
   fixed).
4. Fully quit and relaunch Firefox (not just close the window) so it picks up the new
   native-messaging host registration.

If `background.js`/`content.js`/`popup.*` ever change on the macOS side, re-copy them here to
keep the two in sync — they're intentionally the same files, not a fork. Re-apply the two
Firefox-specific diffs from the Chrome copy each time: no `browser-polyfill.js` reference in
`background.js`/`popup.html`, and `manifest.json`'s `background`/`browser_specific_settings`
blocks.
