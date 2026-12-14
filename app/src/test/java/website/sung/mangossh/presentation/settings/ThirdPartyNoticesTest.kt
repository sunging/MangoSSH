package website.sung.mangossh.presentation.settings

import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThirdPartyNoticesTest {
    @Test
    fun tailscaleLicenseAndDependencyNoticesAreViewable() {
        val tailscale = thirdPartyNotices.firstOrNull { it.name == "Tailscale tsnet" }
        val dependencies = thirdPartyNotices.firstOrNull { it.name == "Tailscale tsnet dependency notices" }

        assertNotNull(tailscale)
        assertNotNull(dependencies)
        assertEquals("licenses/tailscale-BSD-3-Clause.txt", tailscale?.licenseAsset)
        assertEquals("licenses/tsnet-third-party-notices.txt", dependencies?.licenseAsset)
    }

    @Test
    fun cbsshBouncyCastleAndLibvtermNoticesAreViewable() {
        val cbssh = thirdPartyNotices.firstOrNull { it.name == "ConnectBot cbssh" }
        val bouncyCastle = thirdPartyNotices.firstOrNull { it.name == "Bouncy Castle (Poly1305 & SNTRUP761)" }
        val libvterm = thirdPartyNotices.firstOrNull { it.name == "libvterm" }

        assertEquals("licenses/Apache-2.0-cbssh.txt", cbssh?.licenseAsset)
        assertEquals("licenses/MIT-BouncyCastle.txt", bouncyCastle?.licenseAsset)
        assertEquals("licenses/MIT-libvterm.txt", libvterm?.licenseAsset)
    }

    @Test
    fun everyStaticLicenseAssetIsAttributed() {
        val licensesDir = locateRepositoryRoot().resolve("app/src/main/assets/licenses")
        val staticAssets = Files.list(licensesDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { "licenses/${it.fileName}" }
                .toList()
        }
        val referenced = thirdPartyNotices.mapNotNull { it.licenseAsset }.toSet()
        val missing = staticAssets.filterNot { it in referenced }
        assertTrue("Static license assets missing from thirdPartyNotices: $missing", missing.isEmpty())
    }

    @Test
    fun projectPageUsesTheCanonicalRepository() {
        assertEquals("https://github.com/sunging/MangoSSH", projectRepositoryUrl())
    }

    private fun locateRepositoryRoot(): Path {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        repeat(5) {
            if (Files.isDirectory(current.resolve("app/src/main/assets/licenses"))) {
                return current
            }
            current = current.parent ?: return@repeat
        }
        error("Unable to locate the repository root from ${System.getProperty("user.dir")}")
    }
}
