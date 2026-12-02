#!/usr/bin/env python3
"""Turns a base64url relay master key into the XOR-obfuscated byte arrays used by
RelayMasterKeyData.kt (Kotlin) and RelayMasterKeyData.swift (Swift) — same obfuscation scheme
on both platforms, so one run produces both outputs. Picks a fresh random obfuscation byte each
run (rather than a fixed one) so the committed RelayMasterKey.kt/.swift files carry no part of
the scheme at all, only the gitignored RelayMasterKeyData files do.

This does NOT achieve real secrecy — see RelayMasterKey.kt's doc comment. It only keeps the key
out of a plain strings/grep scan of the built artifact.

Usage:
    python3 scripts/generate-relay-master-key.py
    (paste the base64url key when prompted; input is not echoed)

Then paste the printed Kotlin block into RelayMasterKeyData.kt and the Swift block into
RelayMasterKeyData.swift. Neither of those files is committed to git — see their .template
counterparts for the file structure to copy into them.
"""
import getpass
import secrets


def main() -> None:
    key = getpass.getpass("Base64url master key (input hidden): ").strip()
    if not key:
        raise SystemExit("No key entered.")

    obfuscation_byte = secrets.randbelow(256)
    obf = [b ^ obfuscation_byte for b in key.encode("utf-8")]
    literal = ", ".join(f"0x{b:02X}" for b in obf)

    print("\n--- Kotlin (RelayMasterKeyData.kt) ---")
    print(f"internal object RelayMasterKeyData {{\n"
          f"    val obfuscationByte: Int = 0x{obfuscation_byte:02X}\n\n"
          f"    val obfuscatedBytes: IntArray = intArrayOf(\n        {literal},\n    )\n"
          f"}}")

    print("\n--- Swift (RelayMasterKeyData.swift) ---")
    print(f"enum RelayMasterKeyData {{\n"
          f"    static let obfuscationByte: UInt8 = 0x{obfuscation_byte:02X}\n\n"
          f"    static let obfuscatedBytes: [UInt8] = [\n        {literal},\n    ]\n"
          f"}}")

    print("\nDone. Replace the whole contents of each RelayMasterKeyData file with its block "
          "above (never edit the committed RelayMasterKey file or its .template).")


if __name__ == "__main__":
    main()
