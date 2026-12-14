package website.sung.mangossh.presentation.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute
import website.sung.mangossh.session.QuickConnectIdentity
import website.sung.mangossh.session.TransferHostIdentity
import website.sung.mangossh.session.tsnet.TsnetDevice

class TsnetQuickConnectTest {
    private val lab = TsnetDevice(
        id = "n1",
        hostName = "lab-server",
        dnsName = "lab.example.ts.net",
        os = "linux",
        addresses = listOf("100.64.0.2"),
        online = true,
        lastSeenEpochMillis = 0,
        tailscaleSshEnabled = true,
    )

    @Test
    fun findsOnlySavedEmbeddedTailscaleHostsForTheDevice() {
        val embedded = profile("a", "lab", ConnectionRoute.TSNET, "root")
        val system = profile("b", "lab.example.ts.net", ConnectionRoute.TAILNET, "admin")
        val other = profile("c", "laptop", ConnectionRoute.TSNET, "me")

        assertEquals(listOf(embedded), savedTsnetHostsFor(lab, listOf(system, embedded, other)))
        assertEquals("admin", suggestedTsnetUsername(lab, listOf(system, embedded, other)))
        assertEquals("", suggestedTsnetUsername(lab, listOf(other)))
    }

    @Test
    fun defaultsToTailscaleSshOnlyWhereTheDeviceOffersIt() {
        assertEquals(AuthenticationMethod.TAILSCALE_SSH, defaultTsnetAuthentication(lab))
        assertEquals(
            AuthenticationMethod.AUTOMATIC,
            defaultTsnetAuthentication(lab.copy(tailscaleSshEnabled = false)),
        )
    }

    @Test
    fun quickConnectProfileTargetsMagicDnsThroughTheEmbeddedNode() {
        val profile = tsnetQuickConnectProfile(
            device = lab,
            username = " root ",
            protocol = ConnectionProtocol.MOSH,
            authentication = AuthenticationMethod.TAILSCALE_SSH,
            authenticationId = "ignored",
        )

        assertEquals("lab", profile.label)
        assertEquals("lab.example.ts.net", profile.hostname)
        assertEquals(22, profile.port)
        assertEquals("root", profile.username)
        assertEquals(ConnectionProtocol.MOSH, profile.protocol)
        assertEquals(ConnectionRoute.TSNET, profile.route)
        assertEquals(AuthenticationMethod.TAILSCALE_SSH, profile.authentication)
        assertNull(profile.authenticationId)
    }

    @Test
    fun quickConnectProfileKeepsKeyOnlyForKeyAuthentication() {
        val profile = tsnetQuickConnectProfile(
            device = lab.copy(dnsName = ""),
            username = "root",
            protocol = ConnectionProtocol.SSH,
            authentication = AuthenticationMethod.AUTOMATIC,
            authenticationId = "key-1",
        )

        assertEquals("100.64.0.2", profile.hostname)
        assertEquals("key-1", profile.authenticationId)
    }

    @Test fun passwordReferenceIsKeptOnlyForPasswordAuthentication() {
        for (method in AuthenticationMethod.entries) {
            val profile = tsnetQuickConnectProfile(lab, "test", ConnectionProtocol.SSH, method, "authentication")
            assertEquals(if (method == AuthenticationMethod.AUTOMATIC) "authentication" else null, profile.authenticationId)
        }
    }

    @Test fun temporaryProfileFollowsPeerAndAccountWithoutDependingOnASavedCredential() {
        fun quick(device: TsnetDevice = lab, user: String = "user", control: String = "") =
            tsnetQuickConnectProfile(device, user, ConnectionProtocol.SSH, AuthenticationMethod.AUTOMATIC,
                controlUrl = control).id
        val first = quick()
        assertEquals(first, quick(user = " user "))
        assertNotEquals(first, quick(lab.copy(id = "other")))
        assertNotEquals(first, quick(user = "other"))
        assertNotEquals(first, quick(control = "https://other.invalid"))
        assertNotEquals(quick(lab.copy(id = "")), quick(lab.copy(id = "")))
    }

    @Test fun temporaryDraftAlsoRequiresAnAuthenticatedMatchAndDoesNotChangeSavedHostIds() {
        val key = java.util.UUID.randomUUID().toString()
        val id = QuickConnectIdentity.profile("", lab.id, lab.connectHost, "user")
        val host = TransferHostIdentity(id, lab.connectHost, 22, "user", ConnectionRoute.TSNET, emptyList(), key)
        val owner = QuickConnectIdentity.draftOwner(id, host)
        assertEquals(owner, QuickConnectIdentity.draftOwner(id, host.copy()))
        listOf(host.copy(hostKey = java.util.UUID.randomUUID().toString()), host.copy(username = "second"),
            host.copy(port = 2222), host.copy(hostname = "other.invalid"), host.copy(jumpProfileIds = listOf("jump")))
            .forEach { assertNotEquals(owner, QuickConnectIdentity.draftOwner(id, it)) }
        assertTrue(runCatching { QuickConnectIdentity.draftOwner(id, null) }.isFailure)
        assertTrue(runCatching { QuickConnectIdentity.draftOwner(id, host.copy(profileId = "other")) }.isFailure)
        assertEquals("saved", QuickConnectIdentity.draftOwner("saved", null))
    }

    private fun profile(id: String, hostname: String, route: ConnectionRoute, username: String) =
        ConnectionProfile(id = id, label = id, hostname = hostname, username = username, route = route)
}
