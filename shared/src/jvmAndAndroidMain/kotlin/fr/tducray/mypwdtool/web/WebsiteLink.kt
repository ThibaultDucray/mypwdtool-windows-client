package fr.tducray.mypwdtool.web

/**
 * Website links need to land on the right localized page — the site mirrors the app's own
 * "appLanguage" setting (empty = follow system) at `mypwdtool.com/<lang>/...`, with English
 * (the default content language) living at the bare root instead of `/en/...`.
 * Mirrors Swift's WebsiteLink (mypwdtoolApp.swift).
 */
object WebsiteLink {
    private val supportedLanguageCodes = setOf("en", "fr", "de", "es", "it", "nl", "pt")

    fun url(path: String, appLanguage: String): String {
        val code = appLanguage.ifEmpty { java.util.Locale.getDefault().language }
        val lang = if (code in supportedLanguageCodes) code else "en"
        val prefix = if (lang == "en") "" else "$lang/"
        return "https://mypwdtool.com/$prefix$path"
    }
}
