# MSIX packaging (Microsoft Store)

Builds an MSIX wrapping the same jpackage app-image used for the MSI, so this ships the same
Windows-native binary — no separate build path to maintain.

## One-time setup

1. Install the Windows 10/11 SDK (provides `makeappx.exe` and, for local sideload testing,
   `signtool.exe`).
2. Copy `msix.env.template` to `msix.env` in this folder and fill in the three values from
   **Partner Center > MyPwdTool > Product management > App identity**:
   - `MSIX_IDENTITY_NAME` — the `Package/Identity/Name` value shown there (not the display name).
   - `MSIX_PUBLISHER` — the exact `Package/Identity/Publisher` string (starts with `CN=...`).
   - `MSIX_PUBLISHER_DISPLAY_NAME` — your registered publisher display name.

   These three must match Partner Center byte-for-byte or Store ingestion rejects the package.
   `msix.env` is git-ignored — nothing account-specific is committed.

## Building

From a Windows machine, in a "Developer Command Prompt" (or any shell with `makeappx.exe` on
PATH), run:

```
scripts\package-windows-msix.bat
```

Output: `desktopApp\build\compose\binaries\main\msix\MyPwdTool-<version>.msix`, **unsigned**.

## Submitting to the Store

Upload the `.msix` as-is via Partner Center's Store submission flow. Microsoft signs it with the
Store's own certificate during ingestion — no local code-signing certificate is needed for this
path, which is the whole point of using the free Store signing rather than buying an EV cert.

## Local sideload testing (optional, before submitting)

The Store won't let you test-install a package before submission, and Windows refuses to install
an unsigned/untrusted MSIX outside the Store. To test locally:

```
REM Generate a one-time self-signed test certificate (do this once):
New-SelfSignedCertificate -Type Custom -Subject "<MSIX_PUBLISHER value>" ^
    -KeyUsage DigitalSignature -FriendlyName "MyPwdTool test cert" ^
    -CertStoreLocation "Cert:\CurrentUser\My" ^
    -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}")

REM Export it and trust it locally, then sign the built package:
signtool sign /fd SHA256 /a /f MyPwdToolTest.pfx /p <password> ^
    desktopApp\build\compose\binaries\main\msix\MyPwdTool-<version>.msix
```

The test certificate's `Subject` must exactly match `MSIX_PUBLISHER` from `msix.env` — MSIX
requires the package signer's certificate subject to equal the manifest's `Publisher` identity.
Double-click the signed `.msix` to install it after trusting the test cert in
`Cert:\LocalMachine\Root` (or `Trusted People`). This test certificate/signature is never used for
the real Store submission — Partner Center re-signs with its own certificate regardless of what
(if anything) signed the uploaded package.
