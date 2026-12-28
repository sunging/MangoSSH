package website.sung.mangossh.presentation.update

import java.util.Locale

// Wire headings written by the release workflow, independent of the UI strings.
private const val ENGLISH = "## What's new"
private const val CHINESE = "## 更新要点"
private val bullet = Regex("""^[-*+]\s+""")

/**
 * Selects the authored highlights from the bounded GitHub body. Stop at the first
 * unrelated heading even if a malformed or truncated prefix lost its separator.
 */
internal fun releaseHighlights(body: String, locale: Locale): List<String> {
    val lines = body.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.firstOrNull() !in listOf(ENGLISH, CHINESE)) {
        return lines.mapNotNull(::legacyHighlight)
    }

    val english = mutableListOf<String>()
    val chinese = mutableListOf<String>()
    var current = english
    for (line in lines) {
        when {
            line == ENGLISH -> current = english
            line == CHINESE -> current = chinese
            line == "---" || line.startsWith('#') -> break
            else -> line.replaceFirst(bullet, "").trim().takeIf(String::isNotEmpty)?.let(current::add)
        }
    }
    val simplified = locale.language == "zh" && when (locale.script) {
        "" -> locale.country !in setOf("TW", "HK", "MO")
        else -> locale.script == "Hans"
    }
    return if (simplified) chinese.ifEmpty { english } else english.ifEmpty { chinese }
}

// Release Please appends links to commits, issues and PRs after the actual change.
private val references = Regex("""(?:, see )?\(?\[(?:[a-fA-F0-9]{7,40}|#\d+)]\(https?://[^)]*\)?\)?""")
private val link = Regex("""\[([^]\[]+)]\(https?://[^)]*\)?""")
private val url = Regex("""https?://\S+""")
private val commit = Regex("""\(?\b[0-9a-fA-F]{7,40}\b\)?""")

private fun legacyHighlight(line: String): String? {
    if (line.startsWith('#') || line == "---") return null
    return line.replaceFirst(bullet, "")
        .replace(references, "")
        .replace(link, "$1")
        .replace(url, "")
        .replace(commit, "")
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .trim()
        .takeIf(String::isNotEmpty)
}
