package io.github.jackwener.dsh.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.platform.SealedStore
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secret storage: AES-GCM with a non-exportable Android Keystore key ([SealedStore.secrets]),
 * files in noBackupFilesDir (excluded from backups). The unnamed slot is the DeepSeek API key;
 * named slots hold third-party provider keys (`provider-<routeId>`), passed to the engine only as
 * environment variables.
 */
@Singleton
class SecretStore @Inject constructor(@ApplicationContext context: Context) {
    private val dir = context.noBackupFilesDir
    private val file = File(dir, "deepseek.key")
    private fun named(name: String) = File(dir, "secret-" + name.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".key")

    fun read(): String? = read(file)
    fun write(value: String) = write(file, value)
    fun clear() { file.delete() }

    fun exists(name: String): Boolean = named(name).exists()
    fun read(name: String): String? = read(named(name))
    fun write(name: String, value: String) = write(named(name), value)
    fun clear(name: String) { named(name).delete() }

    private fun read(file: File): String? =
        SealedStore.secrets.read(file)?.let { String(it) }

    private fun write(file: File, value: String) =
        SealedStore.secrets.write(file, value.toByteArray())
}
