package website.sung.mangossh.session.tsnet

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the generated-source wiring in `app/build.gradle.kts`: the
 * [EmbeddedTsnetBuildInfo.TAILSCALE_VERSION] constant shown in Settings must
 * always match `native/tsnetbridge/go.mod` and `native/toolchains.json`.
 */
class EmbeddedTsnetBuildInfoTest {
    @Test
    fun matchesThePinnedTailscaleModuleVersion() {
        val root = locateRepositoryRoot()
        val goMod = Files.readString(root.resolve("native/tsnetbridge/go.mod"))
        val match = Regex("""(?m)^\s*(?:require\s+)?tailscale\.com\s+v(\d+\.\d+\.\d+)\s*$""")
            .find(goMod)
            ?: error("Unable to find tailscale.com pin in native/tsnetbridge/go.mod")
        val pinnedVersion = match.groupValues[1]

        assertEquals(pinnedVersion, EmbeddedTsnetBuildInfo.TAILSCALE_VERSION)

        val toolchains = Files.readString(root.resolve("native/toolchains.json"))
        assertTrue(
            "native/toolchains.json must match go.mod tailscale.com v$pinnedVersion",
            toolchains.contains("\"tailscaleVersion\": \"v$pinnedVersion\""),
        )
    }

    private fun locateRepositoryRoot(): Path {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        repeat(5) {
            if (Files.isRegularFile(current.resolve("native/toolchains.json")) &&
                Files.isRegularFile(current.resolve("native/tsnetbridge/go.mod"))
            ) {
                return current
            }
            current = current.parent ?: return@repeat
        }
        error("Unable to locate the repository root from ${System.getProperty("user.dir")}")
    }
}
