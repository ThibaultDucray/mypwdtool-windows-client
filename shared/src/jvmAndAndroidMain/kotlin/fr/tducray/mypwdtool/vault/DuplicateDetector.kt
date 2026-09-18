package fr.tducray.mypwdtool.vault

import java.util.UUID

/**
 * Port of `Services/DuplicateDetector.swift` — same two grouping passes (shared URL domain first,
 * then normalized-name similarity for whatever's left ungrouped), same union-find clustering.
 * Originally added Android-only (2026-09-04); moved into `:shared` (2026-09-18) so desktopApp can
 * reuse the exact same detection logic instead of a second hand-copy, once duplicate detection
 * was extended to the Windows/Linux client too.
 */
object DuplicateDetector {
    sealed class Reason {
        data class SameUrl(val domain: String) : Reason()
        data object SimilarName : Reason()
    }

    data class DuplicateGroup(val entries: List<Entry>, val reason: Reason) {
        val displayTitle: String
            get() = when (reason) {
                is Reason.SameUrl -> reason.domain
                is Reason.SimilarName -> "Similar names"
            }
    }

    fun detect(entries: List<Entry>): List<DuplicateGroup> {
        val groups = mutableListOf<DuplicateGroup>()
        val groupedIds = mutableSetOf<UUID>()

        val byDomain = mutableMapOf<String, MutableList<Entry>>()
        for (entry in entries) {
            for (domain in entry.websites.mapNotNull { extractDomain(it) }.toSet()) {
                byDomain.getOrPut(domain) { mutableListOf() }.add(entry)
            }
        }
        for ((domain, group) in byDomain.toSortedMap()) {
            val deduped = group.distinctBy { it.id }
            if (deduped.size <= 1) continue
            groups.add(DuplicateGroup(deduped, Reason.SameUrl(domain)))
            deduped.forEach { groupedIds.add(it.id) }
        }

        val ungrouped = entries.filterNot { groupedIds.contains(it.id) }
        if (ungrouped.size > 1) {
            groups.addAll(clusterByNameSimilarity(ungrouped))
        }

        return groups
    }

    private fun clusterByNameSimilarity(entries: List<Entry>): List<DuplicateGroup> {
        val norms = entries.map { it.id to normalize(it.name) }
        val parent = mutableMapOf<UUID, UUID>()
        fun find(x: UUID): UUID {
            val p = parent.getOrPut(x) { x }
            if (p == x) return x
            val root = find(p)
            parent[x] = root
            return root
        }
        fun union(a: UUID, b: UUID) {
            val pa = find(a); val pb = find(b)
            if (pa != pb) parent[pa] = pb
        }

        for (i in norms.indices) {
            for (j in (i + 1) until norms.size) {
                if (isSimilar(norms[i].second, norms[j].second)) union(norms[i].first, norms[j].first)
            }
        }

        val entryMap = entries.associateBy { it.id }
        val clusters = mutableMapOf<UUID, MutableList<Entry>>()
        for (id in parent.keys) {
            val root = find(id)
            entryMap[id]?.let { clusters.getOrPut(root) { mutableListOf() }.add(it) }
        }
        return clusters.values.filter { it.size > 1 }.map { DuplicateGroup(it, Reason.SimilarName) }
    }

    /** "https://login.github.com/oauth" → "github.com" */
    fun extractDomain(url: String): String? {
        var s = url.lowercase().trim()
        if (s.isEmpty()) return null
        s.indexOf("://").takeIf { it >= 0 }?.let { s = s.substring(it + 3) }
        s.indexOf("@").takeIf { it >= 0 }?.let { s = s.substring(it + 1) }
        for (ch in listOf('/', '?', '#')) {
            s.indexOf(ch).takeIf { it >= 0 }?.let { s = s.substring(0, it) }
        }
        val colon = s.lastIndexOf(':')
        if (colon >= 0 && s.substring(colon + 1).all { it.isDigit() }) s = s.substring(0, colon)
        if (s.startsWith("www.")) s = s.substring(4)
        if (!s.contains('.') || s.isEmpty() || s.startsWith(".") || s.endsWith(".")) return null
        val parts = s.split(".")
        if (parts.size < 2) return null
        return parts.takeLast(2).joinToString(".")
    }

    private val NOISE_WORDS = listOf("login", "signin", "account", "password", "web", "app", "online", "portal")

    private fun normalize(name: String): String {
        var s = name.lowercase().filter { it.isLetterOrDigit() }
        for (word in NOISE_WORDS) s = s.replace(word, "")
        return s
    }

    private fun isSimilar(a: String, b: String): Boolean {
        // An empty normalized name carries no signal at all — e.g. "Web Portal" or "Login App
        // Online" fully dissolve into "" once every NOISE_WORDS substring is stripped. Without
        // this guard, `a == b` below would be trivially true for every such pair, silently
        // clustering every entry whose name is *entirely* made of noise words into one giant
        // false "duplicate" group. Found live 2026-09-17: a 817-entry vault reported 303
        // duplicates instead of the real ~53, traced to exactly this.
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.length < 3 || b.length < 3) return a == b
        if (a == b) return true
        if (a.startsWith(b) || b.startsWith(a)) return true
        val threshold = maxOf(1, minOf(a.length, b.length) / 5)
        return levenshtein(a, b) <= threshold
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val curr = IntArray(b.length + 1)
            curr[0] = i
            for (j in 1..b.length) {
                curr[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] else 1 + minOf(prev[j], curr[j - 1], prev[j - 1])
            }
            prev = curr
        }
        return prev[b.length]
    }
}
