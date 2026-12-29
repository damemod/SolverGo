package io.github.jackwener.dsh.core.capability.tools

import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.session.ScopeKey
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Pure classification (no Android API, JVM-unit-testable): does a shared-storage write call move
 * data to ordinary shared storage outside the user's granted folders, which other apps can read
 * (i.e. an outward egress that Full/Ask presets must confirm)?
 *
 * A folder granted through the system SAF picker ([grantedRoots]) is the user's own choice of
 * where the app may work: FileTools already refuses everything outside those roots, so a write
 * inside one is a consented write, not an unasked egress. Ungranted shared targets stay outward.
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
    val WRITE_TOOLS: Set<String> = ScopeKey.WRITE_TOOLS

    /**
     * [argsJson] is the recorded call arguments; [externalRoot] is Environment.getExternalStorageDirectory().path.
     * Returns true when at least one target is NOT inside the private Android/data|obb scope.
     */
    fun isOutward(tool: String, argsJson: String?, externalRoot: String, grantedRoots: Collection<String> = emptyList()): Boolean {
        if (tool !in WRITE_TOOLS) return false
        if (argsJson.isNullOrBlank()) return true // a write tool with no args: cannot classify -> ask
        val targets = parseTargets(tool, argsJson, externalRoot) ?: return true // unparseable -> ask
        if (targets.isEmpty() || targets.any { it.isBlank() }) return true
        // Alias folding (/sdcard, /storage/self/primary …) must match the SAF registry's own paths.
        val roots = grantedRoots.map { ProtectedPaths.normalize(it, externalRoot).trimEnd('/').lowercase() }
        return targets.any { raw ->
            val path = ProtectedPaths.normalize(raw, externalRoot)
            !PrivateStorage.isPrivate(path) && roots.none { r -> r.isNotEmpty() && (path.equals(r, ignoreCase = true) || path.lowercase().startsWith("$r/")) }
        }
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
