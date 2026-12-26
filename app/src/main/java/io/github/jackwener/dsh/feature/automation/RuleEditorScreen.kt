package io.github.jackwener.dsh.feature.automation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.RuleDao
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.dshBackground
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.trigger.TriggerHub
import io.github.jackwener.dsh.feature.settings.isZh
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RuleEditorViewModel @Inject constructor(
    private val hub: TriggerHub,
    private val dao: RuleDao,
    saved: SavedStateHandle,
) : ViewModel() {
    val id: Long? = saved.get<String>("id")?.toLongOrNull()
    private val template: String? = saved.get<String>("template")
    private val _initial = MutableStateFlow<RuleSpec?>(if (id == null) template?.let { RulePresets.find(it) } else null)
    val initial: StateFlow<RuleSpec?> = _initial
    private val existing = MutableStateFlow<List<Pair<Long, RuleSpec?>>>(emptyList())

    init {
        viewModelScope.launch { existing.value = dao.all().map { it.id to hub.decode(it) } }
        if (id != null) viewModelScope.launch { _initial.value = dao.get(id)?.let { hub.decode(it) } }
    }

    fun validate(spec: RuleSpec) = hub.validate(spec)
    fun preview(spec: RuleSpec): RulePreview {
        val v = runCatching { hub.validate(spec) }
        return RulePreview(
            problems = (v.exceptionOrNull() as? io.github.jackwener.dsh.core.trigger.RuleSpecException)?.problems ?: emptyList(),
            spec = v.getOrNull(),
            missing = v.getOrNull()?.let { hub.missingPrerequisites(it) } ?: emptyList(),
            caveats = v.getOrNull()?.let { hub.caveats(it) } ?: emptyList(),
            impact = v.getOrNull()?.let { hub.impact(it) } ?: io.github.jackwener.dsh.core.trigger.RuleImpact(emptyList()),
            conflicts = v.getOrNull()?.let {
                io.github.jackwener.dsh.core.trigger.ruleConflicts(it, existing.value, excludeId = id)
            } ?: emptyList(),
        )
    }

    fun save(spec: RuleSpec, done: () -> Unit) = viewModelScope.launch {
        val valid = runCatching { hub.validate(spec) }.getOrNull() ?: return@launch
        runCatching { if (id != null) hub.update(id, valid, null) else hub.create(valid) }
            .onSuccess { done() }
    }
}

/** Manual rule editor reusing [RuleSpecForm], [TriggerHub.validate] and the existing design system. */
@Composable
fun RuleEditorScreen(onBack: () -> Unit, onDone: () -> Unit, vm: RuleEditorViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val zh = isZh()
    val initial by vm.initial.collectAsStateWithLifecycle()
    var spec by remember(initial) { mutableStateOf(initial ?: RulePresets.all.first().spec) }
    var tried by remember { mutableStateOf(false) }
    val valid = runCatching { vm.validate(spec) }.getOrNull() != null
    Column(Modifier.fillMaxSize().dshBackground().statusBarsPadding().imePadding()) {
        DTopBar(stringResource(if (vm.id == null) R.string.rule_new_title else R.string.rule_edit_title), onBack) {
            DButton(stringResource(R.string.save), {
                tried = true
                if (valid) vm.save(spec, onDone)
            }, size = BtnSize.Sm, enabled = valid, modifier = Modifier.padding(end = 8.dp))
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            if (tried && !valid) Text(stringResource(R.string.rule_needs_fix), style = DshType.xs13, color = c.error)
            Spacer(Modifier.height(4.dp))
            RuleSpecForm(spec, { spec = it }, vm::preview, showPresets = vm.id == null, zh = zh)
        }
    }
}
