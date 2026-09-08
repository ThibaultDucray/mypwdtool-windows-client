package fr.tducray.mypwdtool.android.autofill

import android.app.PendingIntent
import android.content.Intent
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.widget.RemoteViews
import fr.tducray.mypwdtool.android.R

/**
 * The system-wide Android Autofill provider — lets Chrome (and any other app) fill MyPwdTool
 * credentials directly, the same role `ASCredentialProviderViewController` plays on iOS/macOS.
 * Runs in the app's default process (no `android:process` override), which is what lets it share
 * a live unlocked vault with `MainActivity` via [UnlockedVaultHolder] instead of needing its own
 * independent unlock state the way Swift's genuinely-separate-process extension does.
 *
 * Fill-only for this first pass — [onSaveRequest] is intentionally not implemented (no `SaveInfo`
 * is ever set on a `FillResponse`, so Android never actually calls it); a later pass can add the
 * "Save to MyPwdTool?" prompt.
 */
class MyPwdToolAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val context = request.fillContexts.lastOrNull()
        val structure = context?.structure
        if (structure == null) {
            callback.onSuccess(null)
            return
        }

        val form = AutofillStructureParser.parse(structure)
        if (form.passwordId == null) {
            // No password field on this screen at all — nothing MyPwdTool can usefully fill.
            callback.onSuccess(null)
            return
        }

        val unlocked = UnlockedVaultHolder.currentIfValid()
        val response = if (unlocked != null) {
            val (db, dek) = unlocked
            AutofillDatasetBuilder.build(this, db, dek, form)
        } else {
            buildAuthenticationResponse(form)
        }
        callback.onSuccess(response)
    }

    /** Vault is locked (or nothing has ever unlocked it in this process) — offer a single
     * placeholder suggestion that, once tapped, launches [AutofillUnlockActivity] to unlock and
     * then returns the real `FillResponse` as that Activity's result. Mirrors Swift's own
     * in-extension unlock prompt (`AutoFillUnlockView`), just via Android's dedicated
     * authentication-Dataset mechanism instead of an embedded view. */
    private fun buildAuthenticationResponse(form: AutofillFormInfo): FillResponse? {
        val ids = listOfNotNull(form.usernameId, form.passwordId).toTypedArray()
        if (ids.isEmpty()) return null

        val unlockIntent = Intent(this, AutofillUnlockActivity::class.java).apply {
            putExtra(AutofillUnlockActivity.EXTRA_USERNAME_ID, form.usernameId)
            putExtra(AutofillUnlockActivity.EXTRA_PASSWORD_ID, form.passwordId)
            putExtra(AutofillUnlockActivity.EXTRA_WEB_DOMAIN, form.webDomain)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            form.hashCode(),
            unlockIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

        val presentation = RemoteViews(packageName, R.layout.autofill_dataset_item).apply {
            setTextViewText(R.id.autofill_item_title, getString(R.string.autofill_unlock_title))
            setTextViewText(R.id.autofill_item_subtitle, getString(R.string.autofill_unlock_subtitle))
        }

        return FillResponse.Builder()
            .setAuthentication(ids, pendingIntent.intentSender, presentation)
            .build()
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        // Not implemented in this pass — see the class doc comment.
        callback.onFailure(null)
    }
}
