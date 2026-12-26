package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/**
 * App-side canonical digest of the exact arguments, independent of whatever `argsDigest` the
 * engine reports. Approval binds both: the engine digest is only a label if the engine can send a
 * benign digest alongside different dispatch arguments, so the execution point compares this
 * locally computed digest as well. Canonicalisation sorts object keys recursively and discards
 * insignificant whitespace, so formatting differences do not cause false mismatches.
 */
object ArgsDigest {
    fun of(args: JsonObject): String {
        val canonical = RpcJson.encodeToString(JsonElement.serializer(), canonicalize(args))
        return sha256(canonical)
    }

    /** Parses a raw JSON arguments string (approval/request `arguments` or tool/call arguments). */
    fun of(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val parsed = runCatching { RpcJson.parseToJsonElement(text) }.getOrNull() ?: return null
        return if (parsed is JsonObject) of(parsed) else null
    }

    private fun canonicalize(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.keys.sorted().associateWith { canonicalize(e.getValue(it)) })
        is JsonArray -> JsonArray(e.map(::canonicalize))
        else -> e
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
