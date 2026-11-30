package website.sung.mangossh.session

import java.security.KeyPair
import website.sung.mangossh.data.keys.SshKeyManager
import website.sung.mangossh.data.vault.StoredSshKey
import website.sung.mangossh.session.ssh.SshAgent
import website.sung.mangossh.session.ssh.SshAgentIdentity
import website.sung.mangossh.session.ssh.SshKeyCodec

/**
 * Exposes vaulted allowlisted SSH keys through [SshAgent] and re-checks the session
 * grant both before and after prompting the user for signature approval.
 */
internal class VaultSshAgent(
    keys: List<StoredSshKey>,
    keyManager: SshKeyManager,
    private val authorized: () -> Boolean,
    private val authorizeSignature: suspend () -> Boolean,
) : SshAgent {
    private val keys = keys
        .filter { (!it.requiresPassphrase || it.savedPassphrase != null) && it.algorithm != "ssh-dss" }
        .mapNotNull { stored ->
            runCatching {
                keyManager.decodeKeyPair(stored).let { pair ->
                    Triple(stored.label, SshKeyCodec.publicKey(pair).publicKeyBlob, pair)
                }
            }.getOrNull()
        }

    override fun identities(): List<SshAgentIdentity> =
        if (authorized()) keys.map { SshAgentIdentity(it.first, it.second) } else emptyList()

    override suspend fun keyForSignature(publicKey: ByteArray): KeyPair? =
        keys.firstOrNull { it.second.contentEquals(publicKey) }
            ?.third
            ?.takeIf { authorized() && authorizeSignature() && authorized() }
}
