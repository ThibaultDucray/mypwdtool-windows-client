package fr.tducray.mypwdtool.backup

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import java.net.URI
import java.util.UUID

sealed class CSVImportError(message: String) : Exception(message) {
    object InvalidFormat : CSVImportError("Invalid CSV format")
    object EmptyFile : CSVImportError("Empty file")
    object MissingNameColumn : CSVImportError("Missing name/title column")
}

/**
 * Port of `Services/CSVImporter.swift` — imports passwords from browser/manager CSV exports.
 * Supported formats (auto-detected by header fingerprinting): Chrome/Edge, Firefox, Safari,
 * 1Password, Bitwarden, or any generic CSV using the same column aliases.
 */
object CSVImporter {
    fun importEntries(data: ByteArray, dek: ByteArray, vaultId: String): CSVImportResult {
        var csv = data.toString(Charsets.UTF_8)
        if (csv.startsWith("﻿")) csv = csv.substring(1)
        csv = csv.replace("\r\n", "\n").replace("\r", "\n")

        var rows = parseCSV(csv).filter { row -> row.isNotEmpty() && !(row.size == 1 && row[0].isEmpty()) }
        if (rows.isEmpty()) throw CSVImportError.EmptyFile

        val headers = rows.first().map { it.lowercase().trim() }
        rows = rows.drop(1)
        val idx = columnIndices(headers)

        val entries = mutableListOf<Entry>()
        var skipped = 0
        var totpImported = 0

        for (cols in rows) {
            if (cols.size < idx.name + 1) {
                skipped++
                continue
            }
            val name = col(cols, idx.name)
            val rawPassword = idx.password?.let { col(cols, it) } ?: ""
            if (name.isEmpty() && rawPassword.isEmpty()) {
                skipped++
                continue
            }
            val entryName = name.ifEmpty { idx.website?.let { col(cols, it) } ?: "Imported" }
            val username = idx.username?.let { col(cols, it) }
            val website = idx.website?.let { col(cols, it) }
            val rawNote = idx.note?.let { col(cols, it) }
            val rawTotp = idx.totp?.let { col(cols, it) }

            val entryId = UUID.randomUUID()
            fun enc(plain: String, field: String): String = CryptoManager.encrypt(plain, dek, CryptoManager.aad(vaultId, entryId.toString(), field))

            val encPassword = rawPassword.takeIf { it.isNotEmpty() }?.let { enc(it, "password") }
            val encNote = rawNote?.takeIf { it.isNotEmpty() }?.let { enc(it, "note") }

            var encTotp: String? = null
            if (!rawTotp.isNullOrEmpty()) {
                val secret = if (rawTotp.lowercase().startsWith("otpauth://")) {
                    otpAuthSecret(rawTotp) ?: rawTotp
                } else {
                    rawTotp.uppercase().replace(" ", "").replace("-", "")
                }
                if (secret.isNotEmpty()) {
                    encTotp = enc(secret, "totpSecret")
                    totpImported++
                }
            }

            entries.add(
                Entry(
                    id = entryId, name = entryName, username = username?.takeIf { it.isNotEmpty() },
                    websites = website?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList(),
                    encryptedPassword = encPassword, encryptedNote = encNote, encryptedTOTPSecret = encTotp,
                    entryType = EntryType.LOGIN,
                )
            )
        }

        return CSVImportResult(entries = entries, skipped = skipped, totpImported = totpImported)
    }

    /** Returns the base32 TOTP secret from an `otpauth://` URI, or null if invalid — port of
     * OTPAuthParser.swift. */
    private fun otpAuthSecret(uri: String): String? {
        val u = runCatching { URI(uri) }.getOrNull() ?: return null
        if (u.scheme != "otpauth") return null
        val query = u.rawQuery ?: return null
        val secret = query.split("&")
            .map { it.split("=", limit = 2) }
            .firstOrNull { it.size == 2 && it[0] == "secret" }
            ?.get(1)
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?: return null
        if (secret.isEmpty()) return null
        return secret.uppercase().replace(" ", "").replace("-", "")
    }

    private data class ColumnIndices(
        val name: Int,
        val website: Int?,
        val username: Int?,
        val password: Int?,
        val note: Int?,
        val totp: Int?,
    )

    private fun columnIndices(headers: List<String>): ColumnIndices {
        fun find(vararg candidates: String): Int? = headers.indexOfFirst { it in candidates }.takeIf { it >= 0 }

        // "name" covers Chrome, Bitwarden; "title" covers Safari, 1Password, generic
        val nameIdx = find("title", "name") ?: throw CSVImportError.MissingNameColumn

        return ColumnIndices(
            name = nameIdx,
            website = find("url", "website", "login_uri", "uri"),
            username = find("username", "login_username", "user", "login"),
            password = find("password", "login_password", "pwd"),
            note = find("notes", "note", "comment", "comments"),
            totp = find("otpauth", "login_totp", "totp", "otp"),
        )
    }

    private fun col(cols: List<String>, idx: Int): String = if (idx < cols.size) cols[idx].trim() else ""

    /** RFC 4180 CSV parser — handles quoted fields with embedded commas, newlines, and escaped
     * quotes (""). Port of Swift's parseCSV. */
    fun parseCSV(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    current.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    ',' -> { fields.add(current.toString()); current.clear() }
                    '\n' -> { fields.add(current.toString()); rows.add(fields.toList()); fields.clear(); current.clear() }
                    else -> current.append(c)
                }
            }
            i++
        }
        fields.add(current.toString())
        if (fields.isNotEmpty()) rows.add(fields.toList())
        return rows
    }
}
