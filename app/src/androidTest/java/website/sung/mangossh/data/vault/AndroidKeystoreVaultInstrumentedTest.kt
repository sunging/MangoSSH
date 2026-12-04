package website.sung.mangossh.data.vault

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises a real Android Keystore AES-GCM vault key rather than a JVM
 * [javax.crypto.spec.SecretKeySpec]. Android Keystore rejects caller-provided
 * IVs when randomized encryption is required, so this test prevents the local
 * vault from regressing to the write failure seen when persisting encrypted data.
 */
@RunWith(AndroidJUnit4::class)
class AndroidKeystoreVaultInstrumentedTest {
    @Test
    fun writesAndReadsVaultDataUsingKeystoreGeneratedNonce() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(baseContext.cacheDir, "vault-test-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = directory
            override fun getNoBackupFilesDir(): File = directory
        }
        val alias = "vault-test-${UUID.randomUUID()}"
        val key = TrustedHostKey("${UUID.randomUUID()}.invalid", 22, "ssh-rsa", UUID.randomUUID().toString(), "")
        val conflicting = key.copy(algorithm = "rsa-sha2-512", keyBlobBase64 = UUID.randomUUID().toString())
        val expected = VaultSnapshot(
            knownHosts = listOf(key, conflicting),
            snippets = listOf(
                CommandSnippet(
                    id = "round-trip-marker",
                    label = "Round-trip marker",
                    script = "",
                ),
            ),
        )

        try {
            val vault = AndroidKeystoreVault(context, alias)
            // Schema 8 allowed the same RSA key to occupy more than one signature-name slot.
            vault.write(expected.copy(knownHosts = listOf(key, key.copy(algorithm = "rsa-sha2-256"), conflicting)))

            assertEquals(expected, vault.read())
        } finally {
            directory.deleteRecursively()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
    @Test fun schemaFiveUpgradePreservesEncryptedRecoveryBeforeMutation() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "migration-test-${UUID.randomUUID()}").apply { mkdirs() }
        val alias = "migration-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(directory, "recovery").apply { mkdirs() }
        }
        try {
            val vault = AndroidKeystoreVault(context, alias)
            vault.write(VaultSnapshot(schemaVersion = 5))
            val original = context.filesDir.listFiles()!!.single().readBytes()
            val migrated = vault.read()!!
            assertEquals(VaultSnapshot.CURRENT_SCHEMA_VERSION, migrated.schemaVersion)
            org.junit.Assert.assertArrayEquals(original, context.noBackupFilesDir.listFiles()!!.single().readBytes())
            vault.write(migrated)
            org.junit.Assert.assertArrayEquals(original, context.noBackupFilesDir.listFiles()!!.single().readBytes())
        } finally {
            directory.deleteRecursively()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

}
