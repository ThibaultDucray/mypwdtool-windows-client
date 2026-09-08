package fr.tducray.mypwdtool.android.autofill

import android.app.assist.AssistStructure
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId

/** What a `FillRequest`'s `AssistStructure` actually contains, boiled down to what
 * [AutofillDatasetBuilder] needs: which field(s) to fill, and how to figure out which vault
 * entries are relevant. */
internal data class AutofillFormInfo(
    val usernameId: AutofillId?,
    val passwordId: AutofillId?,
    /** The web page's registrable host, when the form is rendered inside a browser and the
     * browser reported it (Chrome and most Chromium/Gecko browsers do, via `ViewNode.webDomain`
     * on the relevant node) — null for a native app's own login screen. */
    val webDomain: String?,
    val packageName: String,
)

/** Walks an `AssistStructure`'s view tree looking for username/password fields — there is no
 * shortcut for this in the platform SDK; every Android password manager does some version of
 * this same recursive walk. Mirrors the field-identification precedence recommended by Android's
 * own autofill docs: explicit `autofillHints` first, then `inputType`/HTML fallbacks for the many
 * real-world forms that never set hints at all. */
internal object AutofillStructureParser {
    fun parse(structure: AssistStructure): AutofillFormInfo {
        var usernameId: AutofillId? = null
        var passwordId: AutofillId? = null
        var webDomain: String? = null

        for (i in 0 until structure.windowNodeCount) {
            val root = structure.getWindowNodeAt(i).rootViewNode
            walk(root) { node ->
                if (webDomain == null) webDomain = node.webDomain
                classify(node)?.let { kind ->
                    when (kind) {
                        FieldKind.USERNAME -> if (usernameId == null) usernameId = node.autofillId
                        FieldKind.PASSWORD -> if (passwordId == null) passwordId = node.autofillId
                    }
                }
            }
        }

        return AutofillFormInfo(
            usernameId = usernameId,
            passwordId = passwordId,
            webDomain = webDomain,
            packageName = structure.activityComponent.packageName,
        )
    }

    private fun walk(node: AssistStructure.ViewNode, visit: (AssistStructure.ViewNode) -> Unit) {
        visit(node)
        for (i in 0 until node.childCount) walk(node.getChildAt(i), visit)
    }

    private enum class FieldKind { USERNAME, PASSWORD }

    private fun classify(node: AssistStructure.ViewNode): FieldKind? {
        // 1. Explicit autofill hints — the reliable signal when a form sets them.
        node.autofillHints?.forEach { hint ->
            when (hint) {
                View.AUTOFILL_HINT_PASSWORD -> return FieldKind.PASSWORD
                View.AUTOFILL_HINT_USERNAME, View.AUTOFILL_HINT_EMAIL_ADDRESS -> return FieldKind.USERNAME
            }
        }

        // 2. HTML <input type="password"> — set on WebView-rendered nodes (the common case for
        // browser tabs on Android, since AssistStructure exposes DOM structure there too).
        node.htmlInfo?.let { html ->
            if (html.tag.equals("input", ignoreCase = true)) {
                val type = html.attributes?.firstOrNull { it.first == "type" }?.second
                if (type.equals("password", ignoreCase = true)) return FieldKind.PASSWORD
                if (type.equals("email", ignoreCase = true) || type.equals("text", ignoreCase = true)) {
                    // A plain text/email input is only a *candidate* username field — too broad to
                    // return unconditionally (every text box would match). Only treat it as the
                    // username field when nothing better has been found; handled by the caller's
                    // "first match wins" `usernameId == null` check, so returning here is safe.
                    return FieldKind.USERNAME
                }
            }
        }

        // 3. Native EditText InputType flags — the classic non-WebView Android form case.
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        if (node.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            ) {
                return FieldKind.PASSWORD
            }
            if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
            ) {
                return FieldKind.USERNAME
            }
        }
        return null
    }
}
