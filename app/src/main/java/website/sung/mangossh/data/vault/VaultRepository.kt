package website.sung.mangossh.data.vault

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.normalizedPositions
import website.sung.mangossh.domain.reorderedBy
import website.sung.mangossh.core.MangoLog
import website.sung.mangossh.core.MangoLogEvent

/** Coordinates encrypted vault reads and serialized mutations on the I/O dispatcher. */
class VaultRepository(context: Context, private val storage: AndroidKeystoreVault = AndroidKeystoreVault(context)) {
    private val mutationMutex = Mutex()
    private var revision = 0L

    private val _snapshot = MutableStateFlow(VaultSnapshot())
    val snapshot = _snapshot.asStateFlow()

    private val _status = MutableStateFlow<VaultStatus>(VaultStatus.Loading)
    val status = _status.asStateFlow()

    /** Opens the Android Keystore-protected vault without exposing plaintext outside this repository. */
    suspend fun open() = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            _status.value = VaultStatus.Loading
            MangoLog.info(MangoLogEvent.VAULT_OPEN_STARTED)
            try {
                _snapshot.value = storage.read() ?: VaultSnapshot()
                revision++
                _status.value = VaultStatus.Ready
                MangoLog.info(MangoLogEvent.VAULT_OPEN_SUCCEEDED)
            } catch (error: Exception) {
                _status.value = VaultStatus.Failed(VaultFailureReason.OPEN)
                MangoLog.warn(MangoLogEvent.VAULT_OPEN_FAILED, error)
            }
        }
    }

    /**
     * Inserts a new profile or replaces an existing one by id. An edit carries only the fields
     * the editor form owns; the list position, favorite flag, last-connected timestamp, and
     * connection count of an existing profile are preserved from the stored record rather than
     * the incoming draft, so editing a host no longer resets those out-of-form fields, moves it
     * in the list, or zeroes its usage history.
     */
    suspend fun upsertProfile(profile: ConnectionProfile) = mutate { snapshot ->
        val existingIndex = snapshot.profiles.indexOfFirst { it.id == profile.id }
        val profiles = if (existingIndex >= 0) {
            val existing = snapshot.profiles[existingIndex]
            snapshot.profiles.toMutableList().also {
                it[existingIndex] = profile.copy(
                    position = existing.position,
                    favorite = existing.favorite,
                    lastConnectedAtEpochMillis = existing.lastConnectedAtEpochMillis,
                    connectionCount = existing.connectionCount,
                )
            }
        } else {
            val nextPosition = (snapshot.profiles.maxOfOrNull { it.position } ?: -1) + 1
            snapshot.profiles.plus(profile.copy(position = nextPosition))
        }
        snapshot.copy(profiles = profiles)
    }

    /** Updates just the star on the latest record, preserving order and concurrent editor changes. */
    internal suspend fun setFavorite(id: String, favorite: Boolean, allowed: () -> Boolean = { true }) =
        mutate(allowed) { snapshot ->
            val index = snapshot.profiles.indexOfFirst { it.id == id }
            if (index < 0) return@mutate null
            val profiles = snapshot.profiles.toMutableList()
            profiles[index] = profiles[index].copy(favorite = favorite)
            snapshot.copy(profiles = profiles)
        }

    /** Saves the entire reviewed import atomically and validates all new references together. */
    suspend fun importProfiles(profiles: List<ConnectionProfile>, allowed: () -> Boolean = { true }) = mutate(allowed) { snapshot ->
        if (profiles.isEmpty()) return@mutate null
        val ids = snapshot.profiles.mapTo(mutableSetOf()) { it.id }
        if (profiles.any { !ids.add(it.id) }) null else snapshot.copy(
            profiles = snapshot.profiles + profiles.mapIndexed { index, profile -> profile.copy(position = snapshot.profiles.size + index) },
        )
    }

    suspend fun removeProfile(id: String) = mutate { snapshot ->
        snapshot.copy(
            profiles = snapshot.profiles.filterNot { it.id == id }.normalizedPositions(),
            portForwards = snapshot.portForwards.filterNot { it.profileId == id },
        )
    }

    /** Persists a manual drag/menu reorder; [orderedIds] need not include every profile. */
    suspend fun reorderProfiles(orderedIds: List<String>) = mutate { snapshot ->
        snapshot.copy(profiles = snapshot.profiles.reorderedBy(orderedIds))
    }

    /**
     * Records a connection attempt: bumps [ConnectionProfile.connectionCount] and stamps
     * [ConnectionProfile.lastConnectedAtEpochMillis], backing the "recent" and "most used" host
     * sort orders and the usage line shown on the host list.
     */
    suspend fun recordProfileConnection(id: String, nowEpochMillis: Long) = mutate { snapshot ->
        snapshot.copy(
            profiles = snapshot.profiles.map { profile ->
                if (profile.id == id) {
                    profile.copy(
                        lastConnectedAtEpochMillis = nowEpochMillis,
                        connectionCount = profile.connectionCount + 1,
                    )
                } else {
                    profile
                }
            },
        )
    }

    suspend fun upsertKey(key: StoredSshKey) = mutate { snapshot ->
        snapshot.copy(keys = snapshot.keys.filterNot { it.id == key.id }.plus(key))
    }

    /** Replaces an existing key in place so its list position and profile references stay intact. */
    suspend fun replaceKey(key: StoredSshKey) = mutate { snapshot ->
        // A key removed while it was being edited must not be resurrected.
        if (snapshot.keys.none { it.id == key.id }) null
        else snapshot.copy(keys = snapshot.keys.map { if (it.id == key.id) key else it })
    }

    /**
     * Saves or clears the remembered passphrase of key [id], or does nothing when that key is gone
     * or its private key changed since [privateKeyPem] was read, so a stale answer never lands on
     * an edited key.
     */
    suspend fun setSavedKeyPassphrase(id: String, privateKeyPem: String, passphrase: String?) = mutate { snapshot ->
        snapshot.withSavedKeyPassphrase(id, privateKeyPem, passphrase)
    }

    suspend fun removeKey(id: String) = mutate { snapshot ->
        snapshot.copy(
            keys = snapshot.keys.filterNot { it.id == id },
            authentications = snapshot.authentications.map { if (it.keyId == id) it.copy(keyId = null) else it },
            profiles = snapshot.profiles.map { profile ->
                profile.copy(agentPolicy = profile.agentPolicy.copy(allowedKeyIds = profile.agentPolicy.allowedKeyIds?.filterNot { it == id }))
            },
        )
    }

    /** Adds a credential and an optional staged key in one write, rejecting ID collisions. */
    internal suspend fun addAuthentication(authentication: StoredAuthentication, stagedKey: StagedKeyChange? = null,
        allowed: () -> Boolean = { true }) = mutate { snapshot ->
        if (!allowed() || snapshot.authentications.any { it.id == authentication.id }) null
        else snapshot.withStagedKey(authentication.keyId, stagedKey)?.copy(authentications = snapshot.authentications + authentication)
    }

    /** Edits the current record under the write lock; a deleted record can never be resurrected. */
    internal suspend fun editAuthentication(id: String, label: String, replacement: String?, clearPassword: Boolean, keyId: String?,
        stagedKey: StagedKeyChange? = null, allowed: () -> Boolean = { true }) = mutate { snapshot ->
        if (!allowed()) null else snapshot.withEditedAuthentication(id, label, replacement, clearPassword, keyId, stagedKey)
    }

    /** Removes the secret and every host reference in a single persistent mutation. */
    suspend fun removeAuthentication(id: String, allowed: () -> Boolean = { true }) = mutate { snapshot ->
        if (!allowed()) null else snapshot.withRemovedAuthentication(id)
    }

    /** Saves a proven credential copy only while both original host and authentication still match. */
    suspend fun rememberAuthentication(profile: ConnectionProfile, expectedHost: ConnectionProfile?, expected: StoredAuthentication?,
        authentication: StoredAuthentication, expectedKey: StoredSshKey? = null, allowed: () -> Boolean = { true }) = mutate { snapshot ->
        if (!allowed()) null else snapshot.withRememberedAuthentication(profile, expectedHost, expected, authentication, expectedKey)
    }

    suspend fun trustHostKey(hostKey: TrustedHostKey) = mutate { snapshot ->
        snapshot.copy(
            knownHosts = replaceTrustedHostKey(snapshot.knownHosts, hostKey),
        )
    }

    suspend fun upsertSnippet(snippet: CommandSnippet) = mutate { snapshot ->
        snapshot.copy(snippets = snapshot.snippets.filterNot { it.id == snippet.id }.plus(snippet))
    }

    suspend fun removeSnippet(id: String) = mutate { snapshot ->
        snapshot.copy(
            snippets = snapshot.snippets.filterNot { it.id == id },
            profiles = snapshot.profiles.map { profile ->
                if (profile.startupSnippetId == id) profile.copy(startupSnippetId = null) else profile
            },
        )
    }

    /** A restart may write only while its original listener and approval are still current. */
    suspend fun upsertPortForward(rule: PortForwardRule, allowed: () -> Boolean = { true }) = mutate(allowed) { snapshot ->
        snapshot.copy(portForwards = snapshot.portForwards.filterNot { it.id == rule.id }.plus(rule))
    }

    suspend fun removePortForward(id: String) = mutate { snapshot ->
        snapshot.copy(portForwards = snapshot.portForwards.filterNot { it.id == id })
    }

    /** The approved destination change must still match the vault version at commit. */
    internal suspend fun changeWebDavConfig(expectedRevision: Long, config: WebDavConfig?, allowed: () -> Boolean) =
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                if (!allowed()) throw BackupException(BackupFailure.LOCKED)
                if (_status.value !is VaultStatus.Ready) throw BackupException(BackupFailure.STORAGE)
                if (revision != expectedRevision) throw BackupException(BackupFailure.CHANGED)
                val updated = _snapshot.value.copy(webDavConfig = config)
                BackupValidator.validate(updated)
                if (!allowed()) throw BackupException(BackupFailure.LOCKED)
                storage.write(updated, allowed)
                _snapshot.value = updated
                revision++
            }
        }

    /** Reads a consistent revision and snapshot for an import preview. */
    internal suspend fun backupSnapshot(): Pair<Long, VaultSnapshot> = mutationMutex.withLock {
        if (_status.value !is VaultStatus.Ready) throw BackupException(BackupFailure.STORAGE)
        revision to _snapshot.value
    }

    /** Saves recovery before the atomic vault write; stale previews never mutate storage. */
    internal suspend fun commitImport(
        expectedRevision: Long,
        incoming: VaultSnapshot,
        decision: ImportDecision,
        local: BackupLocalStore,
        allowed: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            if (!allowed()) throw BackupException(BackupFailure.LOCKED)
            if (_status.value !is VaultStatus.Ready) throw BackupException(BackupFailure.STORAGE)
            if (revision != expectedRevision) return@withLock false
            val merged = BackupMerger.merge(_snapshot.value, incoming, decision)
            val encoded = VaultPayloadCodec.encode(merged)
            try { if (encoded.size > 5 * 1024 * 1024) throw BackupException(BackupFailure.TOO_LARGE) } finally { encoded.fill(0) }
            if (!allowed()) throw BackupException(BackupFailure.LOCKED)
            local.checkpoint(_snapshot.value)
            if (!allowed()) throw BackupException(BackupFailure.LOCKED)
            storage.write(merged, allowed)
            _snapshot.value = merged
            revision++
            true
        }
    }

    /**
     * Validates references under the write lock and reports why a mutation could not commit.
     * Only Success may acknowledge a save or retain a newly generated key. A failed write
     * leaves the published snapshot and revision unchanged so the caller can preserve its draft.
     * A transform returns null to reject a mutation whose target no longer exists.
     */
    private suspend fun mutate(
        allowed: () -> Boolean = { true },
        transform: (VaultSnapshot) -> VaultSnapshot?,
    ): VaultMutationResult = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            if (_status.value !is VaultStatus.Ready) return@withLock VaultMutationResult.NotReady
            if (!allowed()) return@withLock VaultMutationResult.Invalid
            val updated = transform(_snapshot.value) ?: return@withLock VaultMutationResult.Invalid
            val nextById = updated.profiles.associateBy { it.id }
            val removedOrIncompatible = _snapshot.value.profiles.filter { old ->
                val next = nextById[old.id]
                next == null || next.protocol != website.sung.mangossh.domain.ConnectionProtocol.SSH || next.jumpProfileIds.isNotEmpty()
            }.map { it.id }.toSet()
            val dependents = updated.profiles.filter { it.jumpProfileIds.any(removedOrIncompatible::contains) }.map { it.id }
            if (dependents.isNotEmpty()) return@withLock VaultMutationResult.ReferencedBy(dependents)
            try { BackupValidator.validate(updated) } catch (_: BackupException) { return@withLock VaultMutationResult.Invalid }
            if (!allowed()) return@withLock VaultMutationResult.Invalid
            try {
                storage.write(updated, allowed)
                _snapshot.value = updated
                revision++
                MangoLog.info(MangoLogEvent.VAULT_WRITE_SUCCEEDED)
                VaultMutationResult.Success
            } catch (error: Exception) {
                if (error is BackupException && error.reason == BackupFailure.LOCKED) return@withLock VaultMutationResult.Invalid
                MangoLog.warn(MangoLogEvent.VAULT_WRITE_FAILED, error)
                VaultMutationResult.StorageFailure
            }
        }
    }
}

/**
 * This snapshot with key [id]'s remembered passphrase set to [passphrase], or null when that key
 * is gone, no longer holds [privateKeyPem], or is not encrypted.
 */
internal fun VaultSnapshot.withSavedKeyPassphrase(id: String, privateKeyPem: String, passphrase: String?): VaultSnapshot? {
    val current = keys.firstOrNull { it.id == id }
    if (current == null || current.privateKeyPem != privateKeyPem || !current.requiresPassphrase) return null
    return copy(keys = keys.map { if (it.id == id) it.copy(savedPassphrase = passphrase) else it })
}
