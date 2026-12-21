package io.github.jackwener.dsh.core.capability.tools

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure classification (no Android API, JVM-unit-testable): does a shared-storage write call move
 * data to ordinary shared storage, which other apps can read (i.e. an outward egress that Full/Ask
 * presets must confirm)?
 *
 * Fixes a review finding in SessionStore.isOutward, which used `args.contains("/sdcard")`:
 *  - a relative target such as `Download/a.txt` resolves into shared storage but never matched;
 *  - `/Android/data` appearing anywhere in the args marked the WHOLE call private, so a mixed call
 *    silently skipped confirmation.
 * Here we parse the real target paths for each tool, normalise them against the external root and
 * classify each target. Anything we cannot resolve is treated as outward (fail closed): one extra
 * confirmation is cheaper than letting data leave unasked.
 */
object SharedStorageEgress {
    val WRITE_TOOLS = setOf("file_write", "file_move", "file_mkdir", "archive_extract")

    /**
     * [argsJson] is the recorded call arguments; [externalRoot] is Environment.getExternalStorageDirectory().path.
     * Returns true when at least one target is NOT inside the private Android/data|obb scope.
     */
    fun isOutward(tool: String, argsJson: String?, externalRoot: String): Boolean {
        if (tool !in WRITE_TOOLS) return false
        if (argsJson.isNullOrBlank()) return true // a write tool with no args: cannot classify -> ask
        val targets = parseTargets(tool, argsJson, externalRoot) ?: return true // unparseable -> ask
        if (targets.isEmpty() || targets.any { it.isBlank() }) return true
        return targets.any { raw -> !PrivateStorage.isPrivate(canonicalize(raw, externalRoot)) }
    }

    /** Real target paths for a write tool, or null when arguments are unparseable/unknown. */
    fun targets(tool: String, args: String?, externalRoot: String): List<String>? {
        if (args.isNullOrBlank()) return null
        return parseTargets(tool, args, externalRoot)
    }

    /** Real parameter names of each write tool, mirroring FileTools. Unknown tool -> null. */
    private fun parseTargets(tool: String, args: String, externalRoot: String): List<String>? = runCatching {
        val obj = RpcJson.parseToJsonElement(args) as? JsonObject ?: return@runCatching null
        fun JsonObject.field(name: String) = this[name]?.jsonPrimitive?.contentOrNull
        when (tool) {
            "file_write" -> listOfNotNull(obj.field("path"))
            "file_mkdir" -> (obj["paths"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
            // dest is the write target. When omitted, FileTools.archive_extract (line 547) resolves
            // the target to `File(zipFile.parentFile, zipFile.nameWithoutExtension)` — i.e. a sibling
            // folder next to the archive, NOT the archive file itself. Classify the same effective
            // destination, otherwise a private-archive/default-shared-dest extract skips confirmation.
            "archive_extract" -> obj.field("dest")?.let { listOf(it) } ?: run {
                val archive = obj.field("archive") ?: return@runCatching null
                val resolved = canonicalize(archive, externalRoot)
                val slash = resolved.lastIndexOf('/')
                val parent = if (slash <= 0) "" else resolved.substring(0, slash)
                val name = resolved.substring(slash + 1).substringBeforeLast('.')
                listOf(if (parent.isEmpty()) "/$name" else "$parent/$name")
            }
            "file_move" -> {
                val items = obj["items"] as? JsonArray ?: return@runCatching null
                items.flatMap { el ->
                    val o = el as? JsonObject ?: return@flatMap emptyList()
                    listOfNotNull(o.field("from"), o.field("to"))
                }
            }
            else -> null
        }
    }.getOrNull()

    /**
     * Normalise a possibly relative path against [root], collapsing '.' and '..' without touching the
     * filesystem (so it mirrors FileTools.resolve's canonicalFile for the segments that matter here,
     * including a `Android/data/../foo` trick that would otherwise masquerade as private).
     */
    fun canonicalize(raw: String, root: String): String {
        val combined = if (raw.startsWith("/")) raw else "$root/$raw"
        val parts = ArrayDeque<String>()
        combined.split('/').forEach { p ->
            when (p) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(p)
            }
        }
        return "/" + parts.joinToString("/")
    }
}
