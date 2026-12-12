package website.sung.mangossh.data.vault

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Encrypts the current local vault with an AES-256 key held by Android Keystore.
 * The file is authenticated before any JSON is parsed and AtomicFile prevents a
 * partially written vault from replacing a usable one.
 */
class AndroidKeystoreVault(context: Context, private val keyAlias: String = KEY_ALIAS) {
    private val appContext = context.applicationContext
    private val vaultFile = File(appContext.filesDir, VAULT_FILE_NAME)
    private val atomicFile = AtomicFile(vaultFile)

    @Synchronized
    fun read(): VaultSnapshot? {
        if (!vaultFile.exists() && !File(vaultFile.path + ".bak").exists()) return null
        val encoded = atomicFile.readFully()
        val input = DataInputStream(ByteArrayInputStream(encoded))
        val magic = ByteArray(MAGIC.size)
        input.readFully(magic)
        require(magic.contentEquals(MAGIC)) { "Unrecognized vault header" }
        require(input.readUnsignedByte() == FORMAT_VERSION) { "Unsupported vault format" }
        val nonceSize = input.readUnsignedByte()
        require(nonceSize == AES_GCM_NONCE_SIZE) { "Invalid vault nonce" }
        val nonce = ByteArray(nonceSize)
        input.readFully(nonce)
        val ciphertextSize = input.readInt()
        require(ciphertextSize in MIN_CIPHERTEXT_SIZE..MAX_CIPHERTEXT_SIZE) { "Invalid vault length" }
        require(input.available() == ciphertextSize) { "Vault has trailing or missing data" }
        val ciphertext = ByteArray(ciphertextSize)
        input.readFully(ciphertext)
        val plaintext = AesGcmCipher.decrypt(
            key = getOrCreateKey(),
            payload = AesGcmPayload(nonce = nonce, ciphertext = ciphertext),
            associatedData = ASSOCIATED_DATA,
        )
        return try {
            val snapshot = VaultPayloadCodec.decode(plaintext)
            val originalVersion = org.json.JSONObject(plaintext.decodeToString()).getInt("schemaVersion")
            if (originalVersion < VaultSnapshot.CURRENT_SCHEMA_VERSION) {
                // Preserve the encrypted original before any mutation using the current schema.
                val recovery = AtomicFile(File(appContext.noBackupFilesDir, "vault-upgrade-recovery-v$originalVersion.bin"))
                if (!recovery.baseFile.exists()) {
                    val output = recovery.startWrite()
                    try { output.write(encoded); recovery.finishWrite(output) }
                    catch (error: Throwable) { recovery.failWrite(output); throw error }
                }
            }
            snapshot
        } finally {
            plaintext.fill(0)
        }
    }

    /** Publishes the encrypted snapshot only while its caller still owns the change. */
    @Synchronized
    fun write(snapshot: VaultSnapshot, allowed: () -> Boolean = { true }) {
        val plaintext = VaultPayloadCodec.encode(snapshot)
        try {
            if (plaintext.size > MAX_PLAINTEXT_SIZE) throw BackupException(BackupFailure.TOO_LARGE)
            val payload = AesGcmCipher.encrypt(
                key = getOrCreateKey(),
                plaintext = plaintext,
                associatedData = ASSOCIATED_DATA,
            )
            if (!allowed()) throw BackupException(BackupFailure.LOCKED)
            if (vaultFile.exists() && !vaultFile.isFile) throw BackupException(BackupFailure.STORAGE)
            val output = atomicFile.startWrite()
            try {
                DataOutputStream(output).apply {
                    write(MAGIC)
                    writeByte(FORMAT_VERSION)
                    writeByte(payload.nonce.size)
                    write(payload.nonce)
                    writeInt(payload.ciphertext.size)
                    write(payload.ciphertext)
                    flush()
                }
                // AtomicFile can log sync or rename failures without propagating them.
                output.fd.sync()
                if (!allowed()) throw BackupException(BackupFailure.LOCKED)
            } catch (throwable: Throwable) {
                atomicFile.failWrite(output)
                throw throwable
            }
            atomicFile.finishWrite(output)
            verifyPublication(payload)
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Confirm the fresh encryption nonce and length before acknowledging the save. An old or
     * rolled-back file can have the right length but cannot have this write's random nonce.
     * Never call failWrite after finishWrite, even on legacy platforms that use a .bak file.
     */
    private fun verifyPublication(payload: AesGcmPayload) {
        val expectedLength = MAGIC.size + 2L + payload.nonce.size + Int.SIZE_BYTES + payload.ciphertext.size
        DataInputStream(atomicFile.openRead().buffered()).use { input ->
            val magic = ByteArray(MAGIC.size).also(input::readFully)
            if (vaultFile.length() != expectedLength || !magic.contentEquals(MAGIC) ||
                input.readUnsignedByte() != FORMAT_VERSION || input.readUnsignedByte() != payload.nonce.size ||
                !ByteArray(payload.nonce.size).also(input::readFully).contentEquals(payload.nonce) ||
                input.readInt() != payload.ciphertext.size
            ) throw BackupException(BackupFailure.STORAGE)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "website.sung.mangossh.local-vault-v1"
        private const val VAULT_FILE_NAME = "mangossh-vault.bin"
        private const val FORMAT_VERSION = 1
        private const val AES_GCM_NONCE_SIZE = 12
        private const val MIN_CIPHERTEXT_SIZE = 16
        private const val MAX_CIPHERTEXT_SIZE = 6 * 1024 * 1024
        private const val MAX_PLAINTEXT_SIZE = 5 * 1024 * 1024
        private val MAGIC = byteArrayOf('M'.code.toByte(), 'S'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte())
        private val ASSOCIATED_DATA = "MangoSSH local vault v1".encodeToByteArray()
    }
}
