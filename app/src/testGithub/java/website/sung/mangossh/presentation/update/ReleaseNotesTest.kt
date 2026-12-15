package website.sung.mangossh.presentation.update

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    private val bilingual = """
        ## What's new

        - Search the terminal.
        - Switch sessions.

        ## 更新要点

        - 搜索终端。
        - 切换会话。

        ---

        ## [0.11.0](https://github.com/sunging/MangoSSH/compare/v0.10.0...v0.11.0)
        * **terminal:** unrelated technical detail
    """.trimIndent()

    @Test
    fun selectsOnlyTheRequestedLanguageAndIgnoresTheTechnicalLog() {
        val english = listOf("Search the terminal.", "Switch sessions.")
        val chinese = listOf("搜索终端。", "切换会话。")
        assertEquals(chinese, releaseHighlights(bilingual.replace("\n", "\r\n"), Locale.CHINA))
        assertEquals(chinese, releaseHighlights(bilingual, Locale.forLanguageTag("zh-Hans")))
        assertEquals(english, releaseHighlights(bilingual, Locale.US))
        assertEquals(english, releaseHighlights(bilingual, Locale.TAIWAN))
        assertEquals(english, releaseHighlights(bilingual, Locale.FRANCE))
    }

    @Test
    fun singleLanguageAndEmptySectionsFallBackToAvailableHighlights() {
        assertEquals(listOf("搜索"), releaseHighlights("## 更新要点\n- 搜索\n---", Locale.US))
        assertEquals(listOf("Search"), releaseHighlights("## What's new\n- Search\n## 更新要点\n---", Locale.CHINA))
        assertEquals(emptyList<String>(), releaseHighlights("## What's new\n---\n* internal", Locale.US))
    }

    @Test
    fun truncatedOrMalformedPrefixStopsBeforeTheNextHeading() {
        val malformed = bilingual.replace("---", "")
        assertEquals(listOf("搜索终端。", "切换会话。"), releaseHighlights(malformed, Locale.CHINA))
        assertEquals(listOf("Search"), releaseHighlights("## What's new\n- Search", Locale.US))
        assertEquals(emptyList<String>(), releaseHighlights(" \n\t ", Locale.US))
    }

    @Test
    fun cleansReleasePleaseLinksAndMarkupWithoutDiscardingHumanText() {
        val body = """
            ## [0.11.0](https://github.com/sunging/MangoSSH/compare/v0.10.0...v0.11.0) (2026-12-14)
            ### Features
            * **terminal:** preview snippets ([ed609ec](https://github.com/sunging/MangoSSH/commit/ed609ec)), see [#77](https://github.com/sunging/MangoSSH/issues/77) ([#78](https://github.com/sunging/MangoSSH/pull/78))
            - Read [the guide](https://example.org) (abcdef1)
            https://example.org
        """.trimIndent()
        assertEquals(listOf("terminal: preview snippets", "Read the guide"), releaseHighlights(body, Locale.CHINA))
    }
}
