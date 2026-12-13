package website.sung.mangossh.data.vault

import java.util.UUID
import website.sung.mangossh.domain.isValidMoshServerCommand

/** Shared pre-allocation bounds for file, HTTP and local encrypted backup reads. */
internal object BackupLimits {
    const val MAX_FILE_BYTES = 16 * 1024 * 1024

    fun readLimited(input: java.io.InputStream, limit: Int = MAX_FILE_BYTES): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > limit) throw BackupException(BackupFailure.TOO_LARGE)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

/** Sanitized backup failures; never carry payload contents into presentation or logs. */
enum class BackupFailure { VERSION, INVALID, TOO_LARGE, AUTHENTICATION, STORAGE, CHANGED, LOCKED, NETWORK, UNSAFE_SERVER, PARTIAL, BUSY, CANCELLED }

/** Boundary exception containing only a fixed category. */
class BackupException(val reason: BackupFailure) : Exception(reason.name)

/** Authenticated metadata; legacy archives have no metadata. */
data class BackupMetadata(val id: String, val createdAt: Long, val appVersion: String)

/** Decrypted data stays inside the backup coordinator. */
internal class BackupArchive(val snapshot: VaultSnapshot, val metadata: BackupMetadata?)

/** An opaque conflict handle. No host identifiers, scripts or key material are exposed. */
data class ImportConflict(val token: String, val kind: String, val ordinal: Int, val trust: Boolean = false, val label: String = "") {
    override fun toString(): String = "ImportConflict(kind=$kind, ordinal=$ordinal, trust=$trust)"
}

/** Safe summary of a prepared operation bound to a repository revision. */
data class ImportPreview(
    val operationId: String,
    val revision: Long,
    val added: Int,
    val unchanged: Int,
    val removedByReplacement: Int,
    val conflicts: List<ImportConflict>,
    val hasWebDavConfig: Boolean,
    val metadata: BackupMetadata?,
)

/** Trust conflicts require individual decisions, including in replacement mode. */
data class ImportDecision(
    val replace: Boolean = false,
    val useIncoming: Set<String> = emptySet(),
    val restoreWebDav: Boolean = false,
    val operationId: String = "",
)

/** A changed repository must be previewed again before writing. */
sealed interface ImportResult {
    data object Saved : ImportResult
    data class Changed(val preview: ImportPreview) : ImportResult
}

/** Pure, ID-based merge. Ordering and usage history belong to the receiving device. */
internal object BackupMerger {
    private data class HostTrustGroup(val slot: Triple<String, Int, String>, val records: List<TrustedHostKey>)

    private fun trustGroups(known: List<TrustedHostKey>): List<HostTrustGroup> = normalizeHostKeyAliases(known)
        .groupBy { it.hostKeySlot() }
        .map { (slot, records) -> HostTrustGroup(slot, records) }

    /** Builds opaque conflict handles in incoming order, ignoring device-owned usage differences. */
    fun preview(local: VaultSnapshot, archive: BackupArchive, revision: Long, operationId: String = UUID.randomUUID().toString()): ImportPreview {
        val conflicts = mutableListOf<ImportConflict>()
        var added = 0
        var unchanged = 0
        var removed = 0
        val profileLabels = archive.snapshot.profiles.associate { it.id to it.label }
        fun <T, K> scan(kind: String, old: List<T>, incoming: List<T>, id: (T) -> K, equivalent: (T, T) -> Boolean = { a, b -> a == b }) {
            val existing = old.associateBy(id)
            incoming.forEachIndexed { index, item ->
                val previous = existing[id(item)]
                when {
                    previous == null -> added++
                    equivalent(previous, item) -> unchanged++
                    else -> conflicts += ImportConflict("$kind:$index", kind, index + 1, kind == "trust", when (item) {
                        is website.sung.mangossh.domain.ConnectionProfile -> item.label
                        is StoredSshKey -> item.label
                        is StoredAuthentication -> item.label
                        is CommandSnippet -> item.label
                        is PortForwardRule -> profileLabels[item.profileId].orEmpty()
                        is HostTrustGroup -> "${item.slot.first}:${item.slot.second}"
                        else -> ""
                    })
                }
            }
            val ids = incoming.map(id).toSet()
            removed += old.count { id(it) !in ids }
        }
        val remote = archive.snapshot
        scan("profile", local.profiles, remote.profiles, { it.id }) { a, b ->
            a == b.copy(position = a.position, connectionCount = a.connectionCount, lastConnectedAtEpochMillis = a.lastConnectedAtEpochMillis)
        }
        scan("key", local.keys, remote.keys, { it.id })
        scan("authentication", local.authentications, remote.authentications, { it.id })
        scan("snippet", local.snippets, remote.snippets, { it.id })
        scan("forward", local.portForwards, remote.portForwards, { it.id })
        scan("trust", trustGroups(local.knownHosts), trustGroups(remote.knownHosts), { it.slot }) { a, b ->
            a.records.map { it.keyBlobBase64 }.toSet() == b.records.map { it.keyBlobBase64 }.toSet()
        }
        return ImportPreview(operationId, revision, added, unchanged, removed, conflicts, remote.webDavConfig != null, archive.metadata)
    }

    /** Applies explicit choices and rejects any resulting dangling references. */
    fun merge(local: VaultSnapshot, remote: VaultSnapshot, decision: ImportDecision): VaultSnapshot {
        fun <T, K> combine(kind: String, old: List<T>, incoming: List<T>, id: (T) -> K): List<T> {
            val incomingIds = incoming.map(id).toSet()
            val result = old.filter { !decision.replace || id(it) in incomingIds }.associateByTo(linkedMapOf(), id)
            incoming.forEachIndexed { index, item ->
                val key = id(item)
                if (key !in result || (decision.replace && kind != "trust") || "$kind:$index" in decision.useIncoming) result[key] = item
            }
            return result.values.toList()
        }
        val localProfileIds = local.profiles.mapTo(hashSetOf()) { it.id }
        val mergedProfiles = combine("profile", local.profiles, remote.profiles, { it.id })
        val profiles = if (decision.replace) remote.profiles.sortedBy { it.position } else {
            val existing = mergedProfiles.associateBy { it.id }
            local.profiles.sortedBy { it.position }.map { original ->
                existing.getValue(original.id).copy(connectionCount = original.connectionCount, lastConnectedAtEpochMillis = original.lastConnectedAtEpochMillis)
            } + remote.profiles.sortedBy { it.position }.filter { it.id !in localProfileIds }
        }
        return VaultSnapshot(
            profiles = profiles.mapIndexed { index, profile -> profile.copy(position = index) },
            keys = combine("key", local.keys, remote.keys, { it.id }),
            authentications = combine("authentication", local.authentications, remote.authentications, { it.id }),
            snippets = combine("snippet", local.snippets, remote.snippets, { it.id }),
            portForwards = combine("forward", local.portForwards, remote.portForwards, { it.id }),
            knownHosts = combine("trust", trustGroups(local.knownHosts), trustGroups(remote.knownHosts), { it.slot })
                .flatMap { it.records },
            webDavConfig = if (decision.restoreWebDav && remote.webDavConfig != null) remote.webDavConfig else local.webDavConfig,
        ).also(BackupValidator::validate)
    }
}

/** Rejects ambiguous records and dangling references before any persistent mutation. */
internal object BackupValidator {
    /** Validates the complete graph before it may replace or augment the current vault. */
    fun validate(snapshot: VaultSnapshot) {
        fun valid(condition: Boolean) { if (!condition) throw BackupException(BackupFailure.INVALID) }
        fun <T> unique(items: List<T>, id: (T) -> String) {
            val ids = items.map(id)
            valid(ids.all { it.isNotBlank() } && ids.distinct().size == ids.size)
        }
        unique(snapshot.profiles) { it.id }
        unique(snapshot.keys) { it.id }
        unique(snapshot.authentications) { it.id }
        unique(snapshot.snippets) { it.id }
        unique(snapshot.portForwards) { it.id }
        validateHostKeyAlgorithms(snapshot.knownHosts)
        snapshot.webDavConfig?.let { config ->
            runCatching { website.sung.mangossh.data.sync.WebDavClient.validateConfig(config) }
                .onFailure { throw BackupException(BackupFailure.INVALID) }
        }
        val keys = snapshot.keys.map { it.id }.toSet()
        val authentications = snapshot.authentications.map { it.id }.toSet()
        val snippets = snapshot.snippets.map { it.id }.toSet()
        // Rebuild the index from this snapshot after checking uniqueness. Imported and edited
        // snapshots receive the same graph validation, even when their sources differ.
        val profiles = snapshot.profiles.associateBy { it.id }
        snapshot.profiles.forEach {
            valid(it.hostname.isNotBlank() && it.username.isNotBlank() && it.port in 1..65535)
            valid(isValidMoshServerCommand(it.moshServerCommand))
            valid(it.overrides.isValid())
            valid(it.agentPolicy.authorizationSeconds in 0..86_400)
            valid(it.agentPolicy.allowedKeyIds?.let { ids -> ids.size == ids.distinct().size && ids.all { id -> id in keys } } != false)
            valid(it.workspace.isValid())
            valid(it.workspace.mode == website.sung.mangossh.domain.WorkspaceMode.DISABLED || it.startupSnippetId == null)
            valid(it.jumpProfileIds.size <= 4 && it.jumpProfileIds.distinct().size == it.jumpProfileIds.size)
            valid(it.jumpProfileIds.isEmpty() || it.protocol == website.sung.mangossh.domain.ConnectionProtocol.SSH)
            valid(it.jumpProfileIds.all { id ->
                val jump = profiles[id]
                id != it.id && jump?.protocol == website.sung.mangossh.domain.ConnectionProtocol.SSH &&
                    jump.jumpProfileIds.isEmpty()
            })
            valid(it.authenticationId == null || it.authenticationId in authentications)
            valid(it.startupSnippetId == null || it.startupSnippetId in snippets)
            valid(it.position >= 0 && it.connectionCount >= 0 && it.lastConnectedAtEpochMillis >= 0)
        }
        snapshot.keys.forEach { valid(it.privateKeyPem.isNotBlank() && it.publicKey.isNotBlank() && it.algorithm.isNotBlank() && it.createdAtEpochMillis >= 0) }
        // A remembered passphrase is meaningful only for an encrypted private key.
        snapshot.keys.forEach { valid(it.savedPassphrase == null || it.requiresPassphrase) }
        snapshot.authentications.forEach {
            valid(it.label.isNotBlank() && it.password?.isEmpty() != true && it.createdAtEpochMillis >= 0)
            valid(it.keyId == null || it.keyId in keys)
        }
        snapshot.knownHosts.forEach { valid(it.hostname.isNotBlank() && it.port in 1..65535 && it.algorithm.isNotBlank() && it.keyBlobBase64.isNotBlank() && it.trustedAtEpochMillis >= 0) }
        snapshot.portForwards.forEach {
            valid(it.profileId in profiles && it.bindPort in 1..65535 && it.bindHost.isNotBlank())
            valid(it.destinationPort == null || it.destinationPort in 1..65535)
            if (it.type != PortForwardType.DYNAMIC) valid(!it.destinationHost.isNullOrBlank() && it.destinationPort in 1..65535)
        }
    }
}
