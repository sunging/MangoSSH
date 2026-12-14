package website.sung.mangossh.session

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import website.sung.mangossh.domain.ConnectionRoute

/** The ephemeral ID identifies a selected peer, never a saved profile or a login credential. */
internal object QuickConnectIdentity {
    private const val PROFILE = "quick-tsnet:"
    private const val DRAFT = "quick-draft:"
    private const val SAVED_DRAFT = "saved-draft:"

    /** Missing node IDs must never coalesce into one host. Rebinding also checks [TransferHostIdentity]. */
    fun profile(controlUrl: String, nodeId: String, hostname: String, username: String): String =
        PROFILE + if (nodeId.isBlank()) UUID.randomUUID().toString()
        else digest(listOf(controlUrl.trim(), nodeId, hostname.trim(), username.trim()))

    fun isTemporary(id: String?): Boolean = id?.startsWith(PROFILE) == true

    fun isQuickDraft(owner: String) = owner.startsWith(DRAFT)

    /** Imported IDs are opaque. Never treat a reserved draft namespace as an old saved-host ID. */
    fun permitsLegacyLookup(id: String) = !isTemporary(id) && !isQuickDraft(id) && !id.startsWith(SAVED_DRAFT)

    /**
     * The quick-connect digest remains compatible with existing slots. Saved profiles can
     * change destination without changing ID, so new drafts also bind to the verified key,
     * account, endpoint, route and jumps. Only an explicit legacy lookup uses a bare profile ID.
     */
    fun draftOwner(profileId: String?, verified: TransferHostIdentity?): String? {
        if (verified == null && !isTemporary(profileId)) return profileId
        val host = requireNotNull(verified)
        val quick = isTemporary(profileId)
        require(host.profileId == profileId && (!quick || host.route == ConnectionRoute.TSNET) &&
            host.hostKey.isNotBlank() && host.username.isNotBlank())
        return (if (quick) DRAFT else SAVED_DRAFT) + digest(listOf(host.profileId, host.hostname,
            host.port.toString(), host.username, host.route.name, host.hostKey) + host.jumpProfileIds)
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
