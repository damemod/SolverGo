package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.ReasoningTranslator
import io.github.jackwener.dsh.core.session.ReasoningTranslator.Failure
import io.github.jackwener.dsh.core.session.ReasoningTranslator.State
import io.github.jackwener.dsh.core.data.SettingsRepository

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReasoningTranslatorEntryPoint {
    fun reasoningTranslator(): ReasoningTranslator
    fun settingsRepository(): SettingsRepository
}

private fun translatorOf(context: Context): ReasoningTranslator =
    EntryPointAccessors.fromApplication(context.applicationContext, ReasoningTranslatorEntryPoint::class.java).reasoningTranslator()

private fun settingsOf(context: Context): SettingsRepository =
    EntryPointAccessors.fromApplication(context.applicationContext, ReasoningTranslatorEntryPoint::class.java).settingsRepository()

/**
 * 翻译 under an expanded thinking row (#15): with 自动翻译思考 on, the translation replaces the
 * original via [onTranslated] rather than adding a second copy; manual translation keeps the
 * original and shows the translation below with 隐藏译文 / 显示译文 toggles (per row). Failures
 * say why with 重试. Not offered when the text is already in the UI language's script.
 */
@Composable
fun ReasoningTranslation(rowKey: String, text: String, live: Boolean = false, onTranslated: (String?) -> Unit = {}) {
    if (LocalInspectionMode.current) return
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current
    val translator = remember { translatorOf(context) }
    val settings by settingsOf(context).settings.collectAsStateWithLifecycle(null)
    val auto = settings?.autoTranslateThinking == true
    val language = remember(locale) { ReasoningTranslator.targetTag(locale) }
    var snapshot by remember(rowKey) { mutableStateOf(text) }
    LaunchedEffect(rowKey, text, live) {
        if (live) { delay(700); snapshot = text } else snapshot = text
    }
    val wanted = remember(snapshot, locale) { snapshot.isNotBlank() && ReasoningTranslator.needsTranslation(snapshot, locale) }
    LaunchedEffect(wanted) { if (!wanted) onTranslated(null) }
    if (!wanted) return
    val states by translator.states.collectAsStateWithLifecycle()
    val state = states[ReasoningTranslator.Key(snapshot, language)]
    var shown by rememberSaveable(rowKey) { mutableStateOf(auto) }
    val replace = auto && shown
    val c = Dsh.colors
    val translate = { shown = true; translator.request(snapshot, language) }
    LaunchedEffect(auto, snapshot, language) { if (auto) { shown = true; translator.request(snapshot, language) } }
    LaunchedEffect(replace, state) {
        when {
            !replace -> onTranslated(null)
            state is State.Done -> onTranslated(state.text)
            state is State.Failed -> onTranslated(null)
            // Loading a newer snapshot: keep the previous translation instead of
            // flashing the original thinking text on every streaming update.
        }
    }

    if (replace) return
    Column(Modifier.padding(top = 6.dp)) {
        when (state) {
            is State.Done -> if (shown) {
                Text(stringResource(R.string.translation_label), style = DshType.xxxs11, color = c.labelCaption)
                DshMarkdown(state.text, Modifier.padding(top = 2.dp), compact = true)
                if (live && snapshot != text) Text(stringResource(R.string.translation_partial), style = DshType.xxxs11, color = c.labelTertiary)
                Action(stringResource(R.string.translation_hide)) { shown = false }
            } else Action(stringResource(R.string.translation_show)) { shown = true }
            State.Loading -> Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner(12.dp)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.translation_running), style = DshType.xxs12, color = c.labelTertiary)
            }
            is State.Failed -> {
                Text(failureText(state), Modifier.padding(top = 2.dp), style = DshType.xxs12, color = c.error)
                Action(stringResource(R.string.retry), translate)
            }
            null -> Action(stringResource(if (live) R.string.translation_translate_partial else R.string.translation_translate), translate)
        }
    }
}

@Composable
private fun Action(label: String, onClick: () -> Unit) {
    Text(label, Modifier.pressable(onClick, Radius.sm).padding(vertical = 4.dp), style = DshType.xxs12m, color = Dsh.colors.labelSecondary)
}

@Composable
private fun failureText(f: State.Failed): String = when (f.reason) {
    Failure.Unreachable -> stringResource(R.string.translation_err_unreachable)
    Failure.BadResponse -> stringResource(R.string.translation_err_response)
    Failure.Engine -> stringResource(R.string.translation_err_engine)
    Failure.Other -> stringResource(R.string.translation_err_other, f.detail.ifBlank { "?" })
}
