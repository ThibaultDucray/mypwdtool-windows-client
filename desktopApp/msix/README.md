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
an unsigned/untrusted MSIX outside the Store. All commands below are PowerShell, run **as
Administrator** (the trust-store import step needs it).

### 1. Generate the test certificate (once per machine)

```powershell
$cert = New-SelfSignedCertificate -Type Custom -Subject "CN=D9FE54A1-304B-491E-8805-155D72BA0BE5" `
    -KeyUsage DigitalSignature -FriendlyName "MyPwdTool test cert" `
    -CertStoreLocation "Cert:\CurrentUser\My" `
    -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}")
```

Use the exact `MSIX_PUBLISHER` value from `msix.env` as `-Subject` — MSIX requires the package
signer's certificate subject to equal the manifest's `Publisher` identity, or signing fails.

This creates the cert directly in your personal certificate store (`Cert:\CurrentUser\My`); `$cert`
now holds a reference to it (with its private key) for the rest of this session.

### 2. Export it to a .pfx (private key, for signing) and trust the public cert (for installing)

```powershell
$pwd = ConvertTo-SecureString -String "some-local-password" -Force -AsPlainText

# .pfx = certificate + private key, used by signtool to actually sign the package
Export-PfxCertificate -Cert $cert -FilePath .\MyPwdToolTest.pfx -Password $pwd

# .cer = public certificate only, used to tell Windows "trust packages signed by this"
Export-Certificate -Cert $cert -FilePath .\MyPwdToolTest.cer

# Import the public cert into the machine's trusted root store so Windows accepts an MSIX
# signed by it. (Trusted People also works and is a smaller hammer than Trusted Root, but
# Trusted Root is what Microsoft's own sideloading docs use for this case.)
Import-Certificate -FilePath .\MyPwdToolTest.cer -CertStoreLocation Cert:\LocalMachine\Root
```

Both files land in your current directory — anywhere is fine, they're throwaway test artifacts
(don't commit them; `*.pfx`/`*.cer` should stay out of git like any other local key material).

### 3. Sign the built package and install it

```powershell
& "C:\Program Files (x86)\Windows Kits\10\bin\10.0.17763.0\x64\signtool.exe" sign /fd SHA256 `
    /f .\MyPwdToolTest.pfx /p "some-local-password" `
    desktopApp\build\compose\binaries\main\msix\MyPwdTool-1.2.0.0.msix
```

(Match the SDK version folder to whatever `package-windows-msix.bat` used for `makeappx.exe` —
`signtool.exe` lives in the same folder.)

Then double-click the signed `.msix` in File Explorer to install it, or
`Add-AppxPackage -Path desktopApp\build\compose\binaries\main\msix\MyPwdTool-1.2.0.0.msix`.

This test certificate/signature is never used for the real Store submission — upload the
**unsigned** package (or this signed one, doesn't matter) to Partner Center; it re-signs with its
own certificate during ingestion regardless of what, if anything, signed the file you uploaded.
