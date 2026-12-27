package io.github.jackwener.dsh.core.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.memoryStore by preferencesDataStore("memory")

/**
 * On-device store for task macros and user memory (F-01/04/05/06). Single source of truth is the
 * user's DataStore; no network, no credentials, no new permissions. UI reads/writes through this
 * repository and can show or delete every entry.
 */
@Singleton
class MemoryStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val macrosKey = stringPreferencesKey("macros_json")
    private val memoriesKey = stringPreferencesKey("memories_json")

    val macros: Flow<List<TaskMacro>> = context.memoryStore.data.map { prefs ->
        runCatching { Json.decodeFromString(ListSerializer(TaskMacro.serializer()), prefs[macrosKey].orEmpty()) }.getOrDefault(emptyList())
    }
    val memories: Flow<List<MemoryEntry>> = context.memoryStore.data.map { prefs ->
        runCatching { Json.decodeFromString(ListSerializer(MemoryEntry.serializer()), prefs[memoriesKey].orEmpty()) }.getOrDefault(emptyList())
    }

    suspend fun saveMacro(macro: TaskMacro) {
        if (macro.requiredSlots.isEmpty() || macro.render(macro.requiredSlots.associateWith { "<$it>" }) == null) return
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(TaskMacro.serializer()), prefs[macrosKey].orEmpty()) }.getOrDefault(emptyList())
            val next = current.filterNot { it.id == macro.id } + macro
            prefs[macrosKey] = Json.encodeToString(ListSerializer(TaskMacro.serializer()), next.take(MAX_MACROS))
        }
    }

    suspend fun deleteMacro(id: String) {
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(TaskMacro.serializer()), prefs[macrosKey].orEmpty()) }.getOrDefault(emptyList())
            prefs[macrosKey] = Json.encodeToString(ListSerializer(TaskMacro.serializer()), current.filterNot { it.id == id })
        }
    }

    /** Procedural-memory feedback: both success and failure refine the same macro. */
    suspend fun recordMacroOutcome(id: String, success: Boolean) {
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(TaskMacro.serializer()), prefs[macrosKey].orEmpty()) }.getOrDefault(emptyList())
            prefs[macrosKey] = Json.encodeToString(ListSerializer(TaskMacro.serializer()),
                current.map { if (it.id == id) it.recordOutcome(success) else it })
        }
    }

    suspend fun remember(entry: MemoryEntry) {
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(MemoryEntry.serializer()), prefs[memoriesKey].orEmpty()) }.getOrDefault(emptyList())
            val next = MemoryLogic.upsert(current, entry).take(MAX_MEMORIES)
            prefs[memoriesKey] = Json.encodeToString(ListSerializer(MemoryEntry.serializer()), next)
        }
    }

    /** User-confirmed replacement for a conflicting same (kind, key) entry. */
    suspend fun replace(entry: MemoryEntry) {
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(MemoryEntry.serializer()), prefs[memoriesKey].orEmpty()) }.getOrDefault(emptyList())
            val next = MemoryLogic.replace(current, entry).take(MAX_MEMORIES)
            prefs[memoriesKey] = Json.encodeToString(ListSerializer(MemoryEntry.serializer()), next)
        }
    }

    /** Episodic rows replace the previous episode with the same key (latest outcome wins, no conflict). */
    suspend fun rememberEpisode(entry: MemoryEntry) {
        if (entry.kind != MemoryKind.Episode) return
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(MemoryEntry.serializer()), prefs[memoriesKey].orEmpty()) }.getOrDefault(emptyList())
            val next = (current.filterNot { it.kind == MemoryKind.Episode && it.key == entry.key } + entry).take(MAX_MEMORIES)
            prefs[memoriesKey] = Json.encodeToString(ListSerializer(MemoryEntry.serializer()), next)
        }
    }

    suspend fun forget(key: String, kind: MemoryKind) {
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(MemoryEntry.serializer()), prefs[memoriesKey].orEmpty()) }.getOrDefault(emptyList())
            prefs[memoriesKey] = Json.encodeToString(ListSerializer(MemoryEntry.serializer()),
                current.filterNot { it.kind == kind && it.key.equals(key, ignoreCase = true) })
        }
    }

    suspend fun clearMemories() {
        context.memoryStore.edit { it[memoriesKey] = "[]" }
    }

    suspend fun pin(key: String, kind: MemoryKind, pinned: Boolean) {
        context.memoryStore.edit { prefs ->
            val current = runCatching { Json.decodeFromString(ListSerializer(MemoryEntry.serializer()), prefs[memoriesKey].orEmpty()) }.getOrDefault(emptyList())
            prefs[memoriesKey] = Json.encodeToString(ListSerializer(MemoryEntry.serializer()),
                current.map { if (it.kind == kind && it.key.equals(key, ignoreCase = true)) it.copy(pinned = pinned) else it })
        }
    }

    suspend fun memoriesNow(): List<MemoryEntry> = memories.first()

    companion object {
        const val MAX_MACROS = 50
        const val MAX_MEMORIES = 100
    }
}
