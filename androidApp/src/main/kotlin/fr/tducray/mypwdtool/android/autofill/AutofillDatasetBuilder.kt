package fr.tducray.mypwdtool.android.autofill

import android.content.Context
import android.view.autofill.AutofillValue
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.widget.RemoteViews
import fr.tducray.mypwdtool.android.R
import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.favicon.extractDomain
import fr.tducray.mypwdtool.vault.Entry
import fr.tducray.mypwdtool.vault.EntryType
import fr.tducray.mypwdtool.vault.VaultDatabase

/** Matches vault entries to an autofill request and builds the `FillResponse` Android shows the
 * user. Web-domain matching reuses the exact same `extractDomain` + "any website maps to the
 * same domain" pattern already used by the Chrome-extension native host
 * (`NativeMessageRouter.kt`, desktop-only) — same primitive, same matching rule, just a new call
 * site. When there's no web domain (a native app's own login screen, not a browser tab), v1
 * deliberately falls back to the full active-login list rather than guessing a package-to-domain
 * mapping that doesn't exist anywhere in this codebase — mirrors Swift's own no-host fallback in
 * `AutoFillCredentialListView`. */
internal object AutofillDatasetBuilder {
    /** Android's autofill dropdown is a plain system-rendered list with no search box we can add
     * to it — so for the no-domain-match fallback (a native app, or a site with no saved website
     * match), the only lever available is capping how many datasets we hand back. Domain-matched
     * results are never capped: those are already a small, relevant set by construction. */
    private const val MAX_FALLBACK_CANDIDATES = 6

    fun build(context: Context, db: VaultDatabase, dek: ByteArray, form: AutofillFormInfo): FillResponse? {
        val vaultId = db.vaultId?.toString() ?: return null
        val allLogins = db.fetchActiveEntries().filter { it.entryType == EntryType.LOGIN && it.encryptedPassword != null }

        val matched = form.webDomain?.let { host ->
            val target = extractDomain(host)
            allLogins.filter { entry -> entry.websites.any { extractDomain(it) == target } }
        } ?: emptyList()
        val candidates = matched.ifEmpty {
            allLogins.sortedByDescending { it.updatedAt }.take(MAX_FALLBACK_CANDIDATES)
        }
        if (candidates.isEmpty()) return null

        val responseBuilder = FillResponse.Builder()
        var addedAny = false
        candidates.forEach { entry ->
            val dataset = buildDataset(context, entry, vaultId, dek, form) ?: return@forEach
            responseBuilder.addDataset(dataset)
            addedAny = true
        }
        return if (addedAny) responseBuilder.build() else null
    }

    private fun buildDataset(
        context: Context,
        entry: Entry,
        vaultId: String,
        dek: ByteArray,
        form: AutofillFormInfo,
    ): Dataset? {
        val encryptedPassword = entry.encryptedPassword ?: return null
        val password = runCatching {
            CryptoManager.decrypt(encryptedPassword, dek, CryptoManager.aad(vaultId, entry.id.toString(), "password"))
        }.getOrNull() ?: return null

        val presentation = RemoteViews(context.packageName, R.layout.autofill_dataset_item).apply {
            setTextViewText(R.id.autofill_item_title, entry.name)
            setTextViewText(R.id.autofill_item_subtitle, entry.username.orEmpty())
        }
        val builder = Dataset.Builder(presentation)
        var setAny = false
        form.usernameId?.let { id ->
            builder.setValue(id, AutofillValue.forText(entry.username.orEmpty()))
            setAny = true
        }
        form.passwordId?.let { id ->
            builder.setValue(id, AutofillValue.forText(password))
            setAny = true
        }
        return if (setAny) builder.build() else null
    }
}
