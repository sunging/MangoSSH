package website.sung.mangossh.data.drafts

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import website.sung.mangossh.data.vault.AesGcmCipher
import website.sung.mangossh.data.vault.AesGcmPayload

/**
 * An unsaved edit of a remote file.
 *
 * [baseDigest] is the SHA-256 of the remote bytes the edit started from, so a later
 * reopen can tell whether the file changed underneath it. The slot owner [profileId] binds
 * current drafts to the authenticated connection. [originalProfileId] and [hostLabel] are
 * display metadata, encrypted alongside the text and never included in portable backups.
 */
internal class RemoteDraft(
    val profileId: String,
    val path: String,
    val text: String,
    val baseDigest: ByteArray,
    val savedAtEpochMillis: Long,
    val originalProfileId: String? = null,
    val hostLabel: String? = null,
)

/** The reviewed revision has been replaced or deleted. Never overwrite the replacement. */
internal class DraftSlotChangedException : IllegalStateException()

/** Opaque evidence from an exact editor lookup. Never infer a path or owner from invalid bytes. */
internal class DamagedDraftRevision(internal val slot: String, private val digest: ByteArray) {
    fun matches(previous: DamagedDraftRevision?) = previous != null && previous.slot == slot &&
        digest.contentEquals(previous.digest)
}

/** Only malformed ciphertext or authenticated but malformed payloads produce this result. */
internal class DamagedDraftException(val revision: DamagedDraftRevision) : IllegalStateException()

/** Metadata and ciphertext revision only. Even an identical rewrite yields a new revision. */
internal class DraftEntry(draft: RemoteDraft, internal val revision: ByteArray) {
    val owner = draft.profileId
    val profileId = draft.originalProfileId ?: owner
    val hasProfileMetadata = draft.originalProfileId != null
    val hostLabel = draft.hostLabel
    val path = draft.path
    val savedAtEpochMillis = draft.savedAtEpochMillis
}

/** Unreadable slots still count toward retention and are never silently discarded by a scan. */
internal class DraftInventory(val entries: List<DraftEntry>, val unreadable: Int) {
    val count get() = entries.size + unreadable
}

/** A single authenticated read yields both the content and the revision reviewed by the user. */
internal class DraftSnapshot(val draft: RemoteDraft, val entry: DraftEntry)

/**
 * Encrypted, device-only storage for editor drafts that could not be saved.
 *
 * Each draft is AES-GCM encrypted under its own Keystore key (separate from the vault
 * and backup keys) and bound to its file name as associated data, so a file renamed
 * onto another draft's slot fails to decrypt. File names are digests of profile and
 * path, never the path itself. Files live in `noBackupFilesDir`, which Android backup
 * and device transfer skip. At most [MAX_DRAFTS] are kept; the oldest go first.
 */
internal class RemoteDraftStore(
    private val directory: File,
    private val key: () -> SecretKey,
) {
    /**
     * All readers and mutations share this process-wide store. Check the exact revision before
     * replacing it. A legacy slot is removed only after publishing its verified replacement.
     */
    @Synchronized
    fun save(draft: RemoteDraft, previous: DraftEntry? = null): DraftEntry {
        val file = fileFor(draft.profileId, draft.path)
        val prior = previous?.let { currentFile(it) }
        if (previous != null) {
            require(previous.path == draft.path)
            require(previous.owner == draft.profileId ||
                (!previous.hasProfileMetadata && previous.owner == draft.originalProfileId))
        }
        if (prior != file && !Files.notExists(file.toPath())) throw DraftSlotChangedException()
        val plain = RemoteDraftCodec.encode(draft)
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw java.io.IOException("Draft directory unavailable")
            val sealed = AesGcmCipher.encrypt(key(), plain, associatedData(file))
            val staging = File(directory, file.name + ".tmp")
            try {
                staging.outputStream().use {
                    it.write(sealed.nonce)
                    it.write(sealed.ciphertext)
                    it.fd.sync()
                }
                Files.move(staging.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                staging.delete()
            }
            if (prior != null && prior != file) prior.delete()
            prune(file)
            val revision = MessageDigest.getInstance("SHA-256").apply { update(sealed.nonce) }.digest(sealed.ciphertext)
            return DraftEntry(draft, revision)
        } finally {
            plain.fill(0)
        }
    }

    /** Unknown or inaccessible is different from absent. Never treat a failed read as an empty slot. */
    @Synchronized
    fun snapshot(owner: String, path: String): DraftSnapshot? {
        val file = fileFor(owner, path)
        if (Files.notExists(file.toPath())) return null
        return read(file).also { check(it.draft.profileId == owner && it.draft.path == path) }
    }

    fun load(profileId: String, path: String): RemoteDraft? = snapshot(profileId, path)?.draft

    /** Picker, preview and restore callbacks carry an exact revision, never just a path. */
    @Synchronized
    fun load(entry: DraftEntry): RemoteDraft = read(fileFor(entry.owner, entry.path)).also {
        check(it.entry.revision.contentEquals(entry.revision))
    }.draft

    /** The document provider may have suspended after decryption but before the first write. */
    @Synchronized
    fun requireCurrent(entry: DraftEntry) {
        currentFile(entry)
    }

    @Synchronized
    fun delete(entry: DraftEntry, allowed: () -> Boolean = { true }) {
        val file = currentFile(entry)
        check(allowed())
        Files.delete(file.toPath())
    }

    /**
     * Retry under the store monitor. A healthy replacement, different broken file, missing key
     * or transient I/O failure must all leave the current slot alone.
     */
    @Synchronized
    fun deleteDamaged(expected: DamagedDraftRevision, allowed: () -> Boolean) {
        require(NAME.matches(expected.slot))
        val file = File(directory, expected.slot)
        val damage = try {
            read(file)
            null
        } catch (error: DamagedDraftException) {
            error.revision
        }
        check(expected.matches(damage) && allowed())
        Files.delete(file.toPath())
    }

    @Synchronized
    fun clear(allowed: () -> Boolean = { true }) {
        for (file in drafts(includeStaging = true)) {
            check(allowed())
            Files.deleteIfExists(file.toPath())
        }
    }

    @Synchronized
    fun count(): Int = drafts().size

    /** A bad slot must not hide other drafts, even if the bad slot is first in directory order. */
    @Synchronized
    fun inventory(): DraftInventory {
        val files = drafts()
        val entries = files.mapNotNull { file ->
            try { read(file).entry } catch (_: Exception) { null }
        }
        return DraftInventory(entries.sortedByDescending { it.savedAtEpochMillis }, files.size - entries.size)
    }

    private fun drafts(includeStaging: Boolean = false): List<File> {
        if (Files.notExists(directory.toPath())) return emptyList()
        return checkNotNull(directory.listFiles()).filter {
            it.isFile && NAME.matches(if (includeStaging) it.name.removeSuffix(".tmp") else it.name)
        }
    }

    private fun currentFile(entry: DraftEntry): File {
        val file = fileFor(entry.owner, entry.path)
        if (Files.notExists(file.toPath()) ||
            !MessageDigest.getInstance("SHA-256").digest(ciphertext(file)).contentEquals(entry.revision)) {
            throw DraftSlotChangedException()
        }
        return file
    }

    private fun ciphertext(file: File): ByteArray {
        if (Files.size(file.toPath()) !in (NONCE_BYTES + 16L)..MAX_FILE_BYTES.toLong()) damaged(file)
        return file.readBytes()
    }

    private fun damaged(file: File, bytes: ByteArray? = null): Nothing {
        val digest = MessageDigest.getInstance("SHA-256")
        if (bytes != null) digest.update(bytes) else {
            // A malformed oversized file is fingerprinted without allocating according to its size.
            file.inputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    digest.update(buffer, 0, length)
                }
            }
        }
        throw DamagedDraftException(DamagedDraftRevision(file.name, digest.digest()))
    }

    /** No read operation deletes data, including on a transient Keystore failure. */
    private fun read(file: File): DraftSnapshot {
        // Key lookup and all disk reads must succeed before a slot is considered damaged.
        val secret = key()
        val bytes = ciphertext(file)
        val plain = try {
            AesGcmCipher.decrypt(secret, AesGcmPayload(bytes.copyOfRange(0, NONCE_BYTES),
                bytes.copyOfRange(NONCE_BYTES, bytes.size)), associatedData(file))
        } catch (_: AEADBadTagException) {
            damaged(file, bytes)
        }
        return try {
            val draft = try {
                RemoteDraftCodec.decode(plain)
            } catch (_: IllegalArgumentException) {
                damaged(file, bytes)
            } catch (_: java.io.IOException) {
                // The decoder reads only a byte array. Storage exceptions are handled above.
                damaged(file, bytes)
            }
            check(fileFor(draft.profileId, draft.path) == file)
            DraftSnapshot(draft, DraftEntry(draft, MessageDigest.getInstance("SHA-256").digest(bytes)))
        } finally {
            plain.fill(0)
        }
    }

    private fun prune(saved: File) {
        drafts().filterNot { it == saved }.sortedByDescending { it.lastModified() }.drop(MAX_DRAFTS - 1).forEach { it.delete() }
    }

    private fun fileFor(profileId: String, path: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((profileId + "\u0000" + path).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$digest.draft")
    }

    private fun associatedData(file: File) = "remote-draft:${file.name}".encodeToByteArray()

    companion object {
        const val MAX_DRAFTS = 20
        const val WARN_AT = MAX_DRAFTS - 2
        private const val NONCE_BYTES = 12
        private const val MAX_FILE_BYTES = 1 shl 20
        private val NAME = Regex("[0-9a-f]{64}\\.draft")
        private const val KEY_ALIAS = "website.sung.mangossh.remote-draft.v1"

        /** The production store: app-private, excluded from backup, keyed in Android Keystore. */
        fun create(context: Context): RemoteDraftStore {
            val directory = File(context.noBackupFilesDir, "remote-drafts")
            return RemoteDraftStore(directory) { keystoreKey(directory) }
        }

        private fun keystoreKey(directory: File): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            // A temporarily missing key must not be replaced and misclassify all existing slots.
            check(directory.list()?.none { NAME.matches(it) } == true)
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
    }
}

/** Versioned binary layout of a draft before encryption. */
internal object RemoteDraftCodec {
    private const val VERSION = 2
    const val MAX_TEXT_BYTES = 256 * 1024

    fun encode(draft: RemoteDraft): ByteArray {
        val text = draft.text.encodeToByteArray()
        require(text.size <= MAX_TEXT_BYTES)
        val bytes = ByteArrayOutputStream()
        try {
            DataOutputStream(bytes).use { out ->
                out.writeInt(VERSION)
                out.writeUTF(draft.profileId)
                out.writeUTF(draft.path)
                out.writeLong(draft.savedAtEpochMillis)
                out.writeInt(draft.baseDigest.size)
                out.write(draft.baseDigest)
                out.writeInt(text.size)
                out.write(text)
                out.writeUTF(draft.originalProfileId.orEmpty())
                out.writeUTF(draft.hostLabel.orEmpty())
            }
            return bytes.toByteArray()
        } finally {
            text.fill(0)
        }
    }

    fun decode(bytes: ByteArray): RemoteDraft = DataInputStream(bytes.inputStream()).use { input ->
        val version = input.readInt().also { require(it in 1..VERSION) }
        val profileId = input.readUTF()
        val path = input.readUTF()
        val savedAt = input.readLong()
        val digest = ByteArray(input.readInt().also { require(it in 0..64) }).also(input::readFully)
        val text = ByteArray(input.readInt().also { require(it in 0..MAX_TEXT_BYTES) }).also(input::readFully)
        try {
            val origin = if (version >= 2) input.readUTF().ifEmpty { null } else null
            val label = if (version >= 2) input.readUTF().ifEmpty { null } else null
            require(input.read() == -1)
            RemoteDraft(profileId, path, text.decodeToString(), digest, savedAt, origin, label)
        } finally { text.fill(0) }
    }
}
