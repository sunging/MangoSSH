package website.sung.mangossh.presentation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalHyperlinkTest {
    @Test
    fun onlyExplicitWebTargetsWithAHostCanBeOpened() {
        listOf(
            "http://example.test",
            "https://example.test/path?q=a%20b&next=another#here",
            "HTTPS://example.test:8443/a",
            "http://[::1]:8080/",
        ).forEach { assertTrue(it, canOpenTerminalLink(it)) }
    }

    @Test
    fun unsupportedSchemesAmbiguousAuthoritiesAndHiddenControlsRemainCopyOnly() {
        listOf(
            "example.test",
            "//example.test",
            "mailto:user@example.test",
            "ftp://example.test",
            "content://example.test/path",
            "file:///path",
            "intent://example.test/#Intent;end",
            "javascript:alert(1)",
            "http:example.test",
            "https:///missing",
            "https://example.test@other.test",
            "https://example.test%40other.test",
            "https://example.test\\@other.test",
            "https://example.test:65536/",
            "https://example.test:/",
            "https://example.test/\nmore",
            "https://example.test/\u202Epath",
            "https://example.test/\u200Bpath",
        ).forEach { assertFalse(it, canOpenTerminalLink(it)) }
    }
}
