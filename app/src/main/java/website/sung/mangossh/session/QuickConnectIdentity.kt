package website.sung.mangossh.session

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import website.sung.mangossh.domain.ConnectionRoute

/** The ephemeral ID identifies a selected peer, never a saved profile or a login credential. */
internal object QuickConnectIdentity {
    private const val PROFILE = "quick-tsnet:"
    private const val DRAFT = "quick-draft:"

    /** Missing node IDs must never coalesce into one host. Rebinding also checks [TransferHostIdentity]. */
    fun profile(controlUrl: String, nodeId: String, hostname: String, username: String): String =
        PROFILE + if (nodeId.isBlank()) UUID.randomUUID().toString()
        else digest(listOf(controlUrl.trim(), nodeId, hostname.trim(), username.trim()))

    fun isTemporary(id: String?): Boolean = id?.startsWith(PROFILE) == true

    /**
     * Never offer an unsaved peer's edits based on its name or address alone. A key or account
     * change isolates the old draft, even when a control server reuses its peer ID. Existing
     * saved hosts keep their original slot and do not require a migration.
     */
    fun draftOwner(profileId: String?, verified: TransferHostIdentity?): String? {
        if (!isTemporary(profileId)) return profileId
        val host = requireNotNull(verified)
        require(host.profileId == profileId && host.route == ConnectionRoute.TSNET &&
            host.hostKey.isNotBlank() && host.username.isNotBlank())
        return DRAFT + digest(listOf(host.profileId, host.hostname, host.port.toString(), host.username,
            host.route.name, host.hostKey) + host.jumpProfileIds)
    }

    /** Length framing keeps arbitrary input fields unambiguous without storing them in an ID. */
    private fun digest(fields: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in fields) {
            val bytes = field.encodeToByteArray()
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
