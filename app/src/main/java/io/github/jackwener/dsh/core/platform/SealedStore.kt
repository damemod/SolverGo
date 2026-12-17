package io.github.jackwener.dsh.core.platform

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Turns bytes into a text form that can be stored on disk and back. */
interface Sealer {
    fun seal(plaintext: ByteArray): String
    fun unseal(sealed: String): ByteArray?
}

/**
 * Android Keystore AES-GCM sealer: text is `base64(iv):base64(ciphertext)`. The key is
 * non-exportable; [alias] is per caller so one flow can be reset without touching the others.
 */
class KeystoreSealer(private val alias: String) : Sealer {
    override fun seal(plaintext: ByteArray): String {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val enc = c.doFinal(plaintext)
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
    }

    /** null when the text is not ours or the key is gone (cleared Keystore, other device). */
    override fun unseal(sealed: String): ByteArray? = runCatching {
        val parts = sealed.trim().split(':')
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val data = Base64.decode(parts[1], Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        c.doFinal(data)
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}

/** One sealed file: sealed text on disk, bytes on the API, atomic replace via an exclusive temp file. */
class SealedFile(private val sealer: Sealer) {
    /** null when the file is missing or cannot be unsealed (treated as absent by callers). */
    fun read(file: File): ByteArray? = runCatching {
        if (!file.isFile) return null
        sealer.unseal(file.readText())
    }.getOrNull()

    /**
     * Replace [file] atomically. Each call owns a distinct temp file in the target directory, so
     * two concurrent saves cannot delete each other's committed value; the move is a single
     * rename that either replaces the whole target or leaves it untouched, and any failure is
     * propagated rather than reported as a successful save.
     */
    fun write(file: File, plaintext: ByteArray) {
        val text = sealer.seal(plaintext)
        val parent = file.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IllegalStateException("cannot create directory for sealed file: ${parent.path}")
        }
        // Fixed short prefix: target names include user-defined MCP header names with no length
        // limit, and createTempFile must fit prefix + random + suffix in the filesystem name cap.
        // A fixed prefix keeps that budget independent of the target name.
        val tmp = Files.createTempFile((parent ?: File(".")).toPath(), "dsh-", ".tmp").toFile()
        try {
            tmp.writeText(text)
            // Same-directory rename is atomic on Android (ext4/f2fs) and on CI (ext4); asking for
            // ATOMIC_MOVE pins that contract and makes a directory target fail instead of being
            // silently replaced. REPLACE_EXISTING still lets a plain file be overwritten.
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            // Only this call's temp file is ever removed; a committed move makes this a no-op.
            runCatching { Files.deleteIfExists(tmp.toPath()) }
        }
    }
}

/** Process-wide sealed-file helpers shared by the data layer and platform internals. */
object SealedStore {
    /** The API key and named secret slots (`deepseek.key`, `secret-<name>.key`). */
    val secrets = SealedFile(KeystoreSealer("dsh.apikey"))

    /** DSH's own adb key (`adb/adbkey`), in its own alias. */
    val adbKey = SealedFile(KeystoreSealer("dsh.adbkey"))
}
