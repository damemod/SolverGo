package io.github.jackwener.dsh.core.data

import android.content.Context
import java.io.File

/**
 * Read-only app storage accounting for the engine page (B6). It measures only the fixed app-owned
 * directories; it never walks the user's shared storage, never deletes anything and never follows
 * directory structure beyond a bounded depth, so a huge workspace cannot stall the page.
 */
object StorageUsageReader {
    data class Row(val key: String, val bytes: Long)
    data class Report(val rows: List<Row>) {
        val totalBytes: Long get() = rows.sumOf { it.bytes }
    }

    fun measure(context: Context): Report {
        val files = context.filesDir
        val cache = context.cacheDir
        val db = context.getDatabasePath("dsh.db")
        return Report(
            listOf(
                Row("engine", dirBytes(File(files, "engine")) + dirBytes(File(files, "bin"))),
                Row("workspace", dirBytes(File(files, "home"))),
                Row("engine_home", dirBytes(File(files, "dsh-home"))),
                Row("logs", dirBytes(File(files, "logs"))),
                Row("shots", dirBytes(File(files, "shots"))),
                Row("cache", dirBytes(cache) + dirBytes(context.getExternalFilesDir(null)?.let { File(it, "diagnostics") })),
                Row("database", dbBytes(db)),
            )
        )
    }

    internal fun dirBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        return runCatching {
            dir.walkTopDown().maxDepth(32).filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    internal fun dbBytes(db: File): Long {
        val parent = db.parentFile ?: return 0L
        return runCatching {
            parent.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(db.name) }.sumOf { it.length() }
        }.getOrDefault(0L)
    }
}
