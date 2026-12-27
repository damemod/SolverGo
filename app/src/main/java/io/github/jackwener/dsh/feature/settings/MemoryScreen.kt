package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.MemoryEntry
import io.github.jackwener.dsh.core.data.MemoryKind
import io.github.jackwener.dsh.core.data.MemoryLogic
import io.github.jackwener.dsh.core.data.MemoryReceipt
import io.github.jackwener.dsh.core.data.MemoryReceipts
import io.github.jackwener.dsh.core.data.MemoryStore
import io.github.jackwener.dsh.core.data.SessionDao
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.DSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val store: MemoryStore,
    private val repo: SettingsRepository,
    private val dao: SessionDao,
) : ViewModel() {
    val enabled: StateFlow<Boolean> = repo.settings.map { it.memoryEnabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val memories: StateFlow<List<MemoryEntry>> = store.memories
        .flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val macros = store.macros
        .flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    /** Recent memory-injection receipts; parsed from existing local events, no new table. */
    val receipts: StateFlow<List<MemoryReceipt>> = flow {
        emit(runCatching { dao.recentMemoryReceipts(10).mapNotNull(MemoryReceipts::parse) }.getOrDefault(emptyList()))
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setEnabled(on: Boolean) { viewModelScope.launch { repo.setMemoryEnabled(on) } }

    /** Result of adding a memory: explicit conflict carries both sides for the user's decision. */
    sealed interface AddResult {
        data object Added : AddResult
        data object Duplicate : AddResult
        data object Invalid : AddResult
        data class Conflict(val existing: MemoryEntry, val candidate: MemoryEntry) : AddResult
    }

    suspend fun add(key: String, value: String, kind: MemoryKind): AddResult {
        val cleanKey = MemoryLogic.sanitize(key) ?: return AddResult.Invalid
        val cleanValue = MemoryLogic.sanitize(value) ?: return AddResult.Invalid
        val entry = MemoryEntry(cleanKey, cleanValue, kind, System.currentTimeMillis(), source = "user")
        return when (val d = MemoryLogic.dispose(store.memoriesNow(), entry)) {
            MemoryLogic.Disposition.Accept -> { store.remember(entry); AddResult.Added }
            MemoryLogic.Disposition.Drop -> AddResult.Duplicate
            is MemoryLogic.Disposition.Defer -> AddResult.Conflict(d.conflictWith, entry)
        }
    }

    suspend fun replace(entry: MemoryEntry) {
        store.replace(entry)
    }

    suspend fun draftMacro(title: String, prompt: String): Boolean {
        val macro = MemoryLogic.draftMacro(title, prompt, System.currentTimeMillis()) ?: return false
        store.saveMacro(macro)
        return true
    }

    private fun io(block: suspend () -> Unit) { viewModelScope.launch(Dispatchers.IO) { block() } }
    fun forget(e: MemoryEntry) = io { store.forget(e.key, e.kind) }
    fun pin(e: MemoryEntry, pinned: Boolean) = io { store.pin(e.key, e.kind, pinned) }
    fun clear() = io { store.clearMemories() }
    fun deleteMacro(id: String) = io { store.deleteMacro(id) }
}

/** 设置 → 记忆: user-level memory and task macros; [AppNotesScreen] owns per-app UI experience separately. */
@Composable
fun MemorySection(vm: MemoryViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled by vm.enabled.collectAsStateWithLifecycle()
    val memories by vm.memories.collectAsStateWithLifecycle()
    val macros by vm.macros.collectAsStateWithLifecycle()
    val receipts by vm.receipts.collectAsStateWithLifecycle()
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(MemoryKind.Preference) }
    var hint by remember { mutableStateOf<String?>(null) }
    var macroTitle by remember { mutableStateOf("") }
    var macroPrompt by remember { mutableStateOf("") }
    var clearConfirm by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf<MemoryViewModel.AddResult.Conflict?>(null) }

    val invalidText = stringResource(R.string.memory_invalid)
    val duplicateText = stringResource(R.string.memory_duplicate)
    val conflictText = stringResource(R.string.memory_conflict)
    val noSlotsText = stringResource(R.string.memory_macro_no_slots)
    // SettingsPage already owns a verticalScroll; a nested LazyColumn here crashes on infinite height.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        run {
            Text(stringResource(R.string.memory_desc), Modifier.padding(start = 4.dp, top = 4.dp, bottom = 12.dp),
                style = DshType.xs13, color = c.labelTertiary)
        }
        run {
            SettingsCard(Modifier.padding(bottom = 12.dp)) {
                SettingsRow(stringResource(R.string.memory_enabled), stringResource(R.string.memory_enabled_desc),
                    divider = false, trailing = { DSwitch(enabled, vm::setEnabled) })
            }
        }
        if (receipts.isNotEmpty()) run {
            Text(stringResource(R.string.memory_receipts_title), Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp),
                style = DshType.s14m, color = c.labelSecondary)
            receipts.forEach { r ->
                SettingsCard(Modifier.padding(bottom = 8.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.memory_receipt_line, Fmt.relative(context, r.time),
                            r.injected, r.omitted, r.tokens), style = DshType.xs13, color = c.labelSecondary)
                        if (r.expired > 0) Text(stringResource(R.string.memory_receipt_expired, r.expired),
                            style = DshType.xxs12, color = c.labelTertiary)
                        if (r.keys.isNotEmpty()) Text(stringResource(R.string.memory_receipt_keys, r.keys.joinToString(", ")),
                            style = DshType.xxs12, color = c.labelTertiary)
                        Text(stringResource(R.string.memory_receipt_session, r.sessionId.takeLast(6)),
                            style = DshType.xxs12, color = c.labelTertiary)
                    }
                }
            }
        }
        run {
            SettingsCard(Modifier.padding(bottom = 12.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.memory_add), style = DshType.s14, color = c.labelPrimary)
                    DInput(key, { key = it }, placeholder = stringResource(R.string.memory_key))
                    DInput(value, { value = it }, placeholder = stringResource(R.string.memory_value))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val selectedKind = kind
                        MemoryKind.entries.forEach { k ->
                            DButton(stringResource(kindLabel(k)), { kind = k },
                                variant = if (selectedKind == k) BtnVariant.Primary else BtnVariant.Outline,
                                size = BtnSize.Sm)
                        }
                    }
                    hint?.let { Text(it, style = DshType.xs13, color = c.labelTertiary) }
                    DButton(stringResource(R.string.memory_add), {
                        scope.launch(Dispatchers.IO) {
                            val r = vm.add(key, value, kind)
                            when (r) {
                                MemoryViewModel.AddResult.Added -> { key = ""; value = ""; hint = null }
                                MemoryViewModel.AddResult.Duplicate -> hint = duplicateText
                                MemoryViewModel.AddResult.Invalid -> hint = invalidText
                                is MemoryViewModel.AddResult.Conflict -> { hint = conflictText; conflict = r }
                            }
                        }
                    }, size = BtnSize.Sm)
                }
            }
        }
        memories.forEach { e ->
            SettingsCard(Modifier.padding(bottom = 8.dp)) {
                Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Tag(stringResource(kindLabel(e.kind)), if (e.pinned) Tone.Info else Tone.Neutral)
                            if (MemoryLogic.isExpired(e, System.currentTimeMillis())) Tag(stringResource(R.string.memory_expired), Tone.Warn)
                            Text(e.key, style = DshType.s14, color = c.labelPrimary)
                        }
                        Text(e.value, style = DshType.s14, color = c.labelPrimary)
                        Text(stringResource(R.string.memory_meta, Fmt.relative(context, e.updatedAt), e.source, e.hits),
                            style = DshType.xxs12, color = c.labelTertiary)
                    }
                    IconBtn(if (e.pinned) R.drawable.dsw_pin_fill else R.drawable.dsw_pin_outline,
                        { vm.pin(e, !e.pinned) }, contentDescription = stringResource(R.string.memory_pin))
                    IconBtn(R.drawable.dsw_trash_outline, { vm.forget(e) }, contentDescription = stringResource(R.string.delete))
                }
            }
        }
        if (memories.isEmpty()) run {
            Text(stringResource(R.string.memory_empty), Modifier.padding(start = 4.dp, top = 12.dp, bottom = 12.dp),
                style = DshType.xs13, color = c.labelTertiary)
        }
        run {
            SettingsCard(Modifier.padding(top = 12.dp, bottom = 12.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.memory_macros), style = DshType.s14, color = c.labelPrimary)
                    Text(stringResource(R.string.memory_macros_desc), style = DshType.xs13, color = c.labelTertiary)
                    DInput(macroTitle, { macroTitle = it }, placeholder = stringResource(R.string.memory_macro_title))
                    DInput(macroPrompt, { macroPrompt = it }, placeholder = stringResource(R.string.memory_macro_prompt), singleLine = false)
                    DButton(stringResource(R.string.memory_macro_draft), {
                        scope.launch(Dispatchers.IO) {
                            val ok = vm.draftMacro(macroTitle, macroPrompt)
                            hint = if (ok) { macroTitle = ""; macroPrompt = ""; null } else noSlotsText
                        }
                    }, size = BtnSize.Sm)
                }
            }
        }
        macros.forEach { m ->
            SettingsCard(Modifier.padding(bottom = 8.dp)) {
                Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(m.title, style = DshType.s14, color = c.labelPrimary)
                        Text(m.promptTemplate, style = DshType.xs13, color = c.labelSecondary)
                        Text(stringResource(R.string.memory_macro_meta, m.successCount, m.failureCount),
                            style = DshType.xxs12, color = c.labelTertiary)
                    }
                    IconBtn(R.drawable.dsw_trash_outline, { vm.deleteMacro(m.id) }, contentDescription = stringResource(R.string.delete))
                }
            }
        }
        run {
            Spacer(Modifier.height(8.dp))
            DButton(stringResource(R.string.memory_clear), { clearConfirm = true }, variant = BtnVariant.Danger, size = BtnSize.Sm)
            Spacer(Modifier.height(16.dp))
        }
    }
    if (clearConfirm) DDialog({ clearConfirm = false }, stringResource(R.string.memory_clear_title), buttons = {
        DButton(stringResource(R.string.cancel), { clearConfirm = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.memory_clear), { vm.clear(); clearConfirm = false }, variant = BtnVariant.Danger)
    }) {
        Text(stringResource(R.string.memory_clear_body, memories.size), style = DshType.s14)
    }
    conflict?.let { cfl ->
        DDialog({ conflict = null }, stringResource(R.string.memory_conflict_title), buttons = {
            DButton(stringResource(R.string.memory_keep_existing), { conflict = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.memory_replace_new), {
                val candidate = cfl.candidate
                conflict = null
                scope.launch(Dispatchers.IO) { vm.replace(candidate); key = ""; value = ""; hint = null }
            }, variant = BtnVariant.Primary)
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.memory_conflict_existing, cfl.existing.value), style = DshType.s14)
                Text(stringResource(R.string.memory_conflict_new, cfl.candidate.value), style = DshType.s14)
            }
        }
    }
}

@Composable private fun kindLabel(k: MemoryKind) = when (k) {
    MemoryKind.Preference -> R.string.memory_kind_preference
    MemoryKind.Alias -> R.string.memory_kind_alias
    MemoryKind.Path -> R.string.memory_kind_path
    MemoryKind.Fact -> R.string.memory_kind_fact
    MemoryKind.Episode -> R.string.memory_kind_episode
}
