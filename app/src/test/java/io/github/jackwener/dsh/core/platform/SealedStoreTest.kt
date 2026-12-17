package io.github.jackwener.dsh.core.platform

import io.github.jackwener.dsh.core.platform.adb.AdbKey
import java.io.File
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batch 7: sealed-at-rest files. The Android Keystore itself is not available under a plain JVM
 * test, so the file plumbing is exercised through the [Sealer] seam with a reversible fake; the
 * production sealer is [KeystoreSealer], which uses the same `iv:ciphertext` text form.
 */
class SealedStoreTest {
    /** Reversible stand-in for the Keystore AES-GCM sealer; prefixes to prove text was sealed. */
    private class FakeSealer : Sealer {
        override fun seal(plaintext: ByteArray) = SEALED + Base64.getEncoder().encodeToString(plaintext)
        override fun unseal(sealed: String): ByteArray? =
            if (sealed.startsWith(SEALED)) runCatching { Base64.getDecoder().decode(sealed.removePrefix(SEALED)) }.getOrNull() else null
    }

    private fun tempFile(name: String = "f"): File =
        File(kotlin.io.path.createTempDirectory("sealed").toFile(), name)

    @Test fun writtenFileHoldsNoPlaintextAndReadsBack() {
        val store = SealedFile(FakeSealer())
        val f = tempFile()
        val plain = "api-key-sk-1234567890".toByteArray()
        store.write(f, plain)
        val onDisk = f.readText()
        assertTrue(onDisk.startsWith(SEALED))
        assertFalse("plaintext must not appear on disk", onDisk.contains("api-key"))
        assertArrayEquals(plain, store.read(f))
    }

    @Test fun missingFileAndUnsealableFileReadAsNull() {
        val store = SealedFile(FakeSealer())
        assertNull(store.read(tempFile("absent")))
        val legacy = tempFile("legacy")
        legacy.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertNull("plaintext file is not treated as sealed", store.read(legacy))
        val garbage = tempFile("garbage")
        garbage.writeText("not-sealed-text")
        assertNull(store.read(garbage))
    }

    @Test fun writeReplacesExistingFileAtomically() {
        val store = SealedFile(FakeSealer())
        val f = tempFile()
        store.write(f, "old".toByteArray())
        store.write(f, "new".toByteArray())
        assertEquals("new", String(store.read(f)!!))
        assertFalse(File(f.path + ".tmp").exists())
    }

    @Test fun longTargetNameDoesNotExceedTempNameBudget() {
        // Target names embed user-defined MCP header names (McpConfig.secretName) with no length
        // cap. Deriving the temp prefix from the full target makes createTempFile exceed the
        // filesystem name limit (prefix + random + suffix) even when the target itself is writable.
        val store = SealedFile(FakeSealer())
        val f = tempFile("s".repeat(248))
        // Some hosts cannot create a 248-byte name at all; skip there instead of a false failure.
        org.junit.Assume.assumeTrue("filesystem cannot create a name this long", runCatching {
            val ok = f.createNewFile() && f.isFile
            f.delete()
            ok
        }.getOrDefault(false))
        store.write(f, "value".toByteArray())
        assertEquals("value", String(store.read(f)!!))
    }

    @Test fun writeDoesNotTouchAnotherWritersTempFile() {
        // The old implementation used the fixed path "<target>.tmp" and a failed move deleted the
        // target; two saves could wipe each other. Occupy that exact fixed path with another
        // writer's in-flight temp: a correct write uses an exclusive temp and leaves it untouched.
        val store = SealedFile(FakeSealer())
        val f = tempFile()
        store.write(f, "first".toByteArray())
        val otherWritersTemp = File(f.path + ".tmp")
        otherWritersTemp.writeText("sealed:other-writer-in-flight")
        store.write(f, "second".toByteArray())
        assertEquals("second", String(store.read(f)!!))
        assertEquals("the other writer's temp must survive untouched", "sealed:other-writer-in-flight", otherWritersTemp.readText())
    }

    @Test fun replaceFailurePropagatesAndKeepsExistingValue() {
        // An empty directory must not be silently replaced by a file. ATOMIC_MOVE makes a
        // directory target (empty or not) fail; the failure surfaces, the directory stays intact,
        // and this call's temp is cleaned up -- instead of a silent success after deleting a target.
        val store = SealedFile(FakeSealer())
        val dir = tempFile("target-dir")
        assertTrue(dir.mkdirs())
        var threw = false
        try {
            store.write(dir, "value".toByteArray())
        } catch (expected: Exception) {
            threw = true
        }
        assertTrue("write to a directory target must throw", threw)
        assertTrue("original directory must remain", dir.isDirectory)
        assertTrue("directory must stay empty", dir.listFiles()!!.isEmpty())
        assertTrue("no temp file left behind", dir.parentFile!!.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun adbKeyRoundTripsThroughSealedStorageAndIsNotPlaintextOnDisk() {
        val store = SealedFile(FakeSealer())
        val f = tempFile("adb/adbkey")
        val a = AdbKey.loadOrCreate(f, "x@y", store)
        assertTrue("file must hold sealed text, not PKCS#8 bytes", f.readText().startsWith(SEALED))
        val b = AdbKey.loadOrCreate(f, "x@y", store)
        assertEquals(a.publicKey, b.publicKey)
    }

    @Test fun adbKeyRegeneratesWhenOldPlaintextFileIsPresent() {
        // Never migrated on purpose: a legacy plaintext key is simply not decryptable, so a fresh
        // one is generated and the phone asks to pair again.
        val store = SealedFile(FakeSealer())
        val f = tempFile("adb/adbkey")
        val legacy = AdbKey.generate("x@y")
        f.parentFile?.mkdirs()
        f.writeBytes(legacy.privateKey.encoded)
        val fresh = AdbKey.loadOrCreate(f, "x@y", store)
        assertNotEquals(legacy.publicKey, fresh.publicKey)
        assertTrue("file is sealed after regeneration", f.readText().startsWith(SEALED))
        assertEquals(fresh.publicKey, AdbKey.loadOrCreate(f, "x@y", store).publicKey)
    }

    private companion object { const val SEALED = "sealed:" }
}
