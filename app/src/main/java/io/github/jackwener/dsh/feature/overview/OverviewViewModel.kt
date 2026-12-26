package io.github.jackwener.dsh.feature.overview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.core.data.DshDatabase
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.session.AuditEntry
import io.github.jackwener.dsh.core.session.Projector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import javax.inject.Inject

@HiltViewModel
class OverviewViewModel @Inject constructor(db: DshDatabase) : ViewModel() {
    val sessions = db.sessions().observeTopLevel()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val rules = db.rules().observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val usage = db.usage().observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val audit = MutableStateFlow<List<AuditEntry>>(emptyList())

    init {
        viewModelScope.launch {
            audit.value = db.sessions().recentAudit(200).mapNotNull { e ->
                runCatching { Projector.auditEntry("a${e.seq}", e.time,
                    RpcJson.parseToJsonElement(e.json) as kotlinx.serialization.json.JsonObject, e.sessionId) }.getOrNull()
            }
        }
    }
}
