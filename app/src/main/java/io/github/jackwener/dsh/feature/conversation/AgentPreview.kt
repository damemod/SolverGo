package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.hairline
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlinx.coroutines.delay

private data class FrameState(val bitmap: ImageBitmap? = null, val stamp: Int = 0, val at: Long = 0L, val misses: Int = 0)

/**
 * One polling loop for the agent screen while our app is foreground, so coming to the front always
 * shows the live background-screen picture. Unchanged JPEG bytes never trigger recomposition.
 */
@Composable
private fun rememberAgentFrame(
    vm: HomeViewModel, displayId: Int, maxWidth: Int, refreshKey: Int,
): FrameState {
    val owner = LocalLifecycleOwner.current
    return produceState(FrameState(), displayId, maxWidth, refreshKey, owner, vm) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val f = vm.agentFrame(displayId, maxWidth)
                if (f != null) {
                    if (f.stamp != value.stamp || value.at == 0L) value = FrameState(f.bitmap, f.stamp, System.currentTimeMillis())
                } else {
                    value = value.copy(misses = value.misses + 1)
                }
                delay(500)
            }
        }
    }.value
}

/** A clock for stale-frame detection, paused with the lifecycle. */
@Composable
private fun rememberClock(): Long {
    val owner = LocalLifecycleOwner.current
    return produceState(System.currentTimeMillis(), owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { value = System.currentTimeMillis(); delay(1000) }
        }
    }.value
}

/**
 * The strip above the conversation whenever a background screen exists — even between turns, while
 * waiting for approval, or after a stop-and-hold. Tap to view large; 我来接管 moves its app to the
 * user's screen in one tap (docs/AGENT-SCREEN-V2.md §1).
 */
@Composable
fun AgentPreview(vm: HomeViewModel, displayId: Int, sessionId: String = "", isCurrent: Boolean = true) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var taken by remember { mutableStateOf(false) }
    val frame = rememberAgentFrame(vm, displayId, if (open) FULL_WIDTH else PREVIEW_WIDTH, refreshKey)
    val now = rememberClock()
    val stale = frame.bitmap == null || now - frame.at > STALE_MS

    fun takeOver() {
        busy = true
        vm.takeOverAgentScreen(sessionId) { ok -> busy = false; if (ok) { taken = true; open = false } }
    }

    Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(Radius.md).background(c.bgModule)
        .pressable({ open = true }, Radius.md).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.height(64.dp).aspectRatio(frame.bitmap?.let { it.width.toFloat() / it.height } ?: 0.46f)
            .clip(Radius.sm).background(c.bgBase).hairline(Radius.sm, c.borderL2),
            contentAlignment = Alignment.Center) {
            if (frame.bitmap != null) Image(frame.bitmap, null, contentScale = ContentScale.Fit) else Spinner()
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (stale) R.string.agent_preview_stale else R.string.agent_preview_working),
                style = DshType.xs13m, color = c.labelPrimary)
            Text(stringResource(R.string.agent_preview_open), style = DshType.xxs12, color = c.labelTertiary)
        }
        if (!isCurrent) DButton(stringResource(R.string.agent_preview_switch),
            { vm.open(sessionId) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        if (!taken) DButton(stringResource(R.string.agent_preview_take_over),
            { takeOver() }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
        IconBtn(R.drawable.dsw_close_outline, { vm.closeAgentScreen { open = false } }, size = 28.dp, iconSize = 12.dp,
            contentDescription = stringResource(R.string.agent_preview_close_screen))
    }
    if (open) DDialog({ open = false }, stringResource(R.string.agent_preview_working), buttons = {
        DButton(stringResource(R.string.agent_preview_close), { open = false }, variant = BtnVariant.Outline)
        if (stale) DButton(stringResource(R.string.agent_preview_refresh), { refreshKey++ }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.agent_preview_close_screen), { vm.closeAgentScreen { open = false } }, variant = BtnVariant.Outline)
        DButton(stringResource(if (taken) R.string.agent_preview_taken else R.string.agent_preview_take_over),
            { takeOver() }, enabled = !busy && !taken)
    }) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().heightIn(max = 520.dp), contentAlignment = Alignment.Center) {
                if (frame.bitmap != null) Image(frame.bitmap, null, Modifier.clip(Radius.sm), contentScale = ContentScale.Fit)
                else Box(Modifier.height(200.dp), contentAlignment = Alignment.Center) { Spinner() }
            }
            if (stale) {
                Spacer(Modifier.height(6.dp))
                Tag(stringResource(R.string.agent_preview_stale), Tone.Warn)
            }
        }
    }
}

private const val PREVIEW_WIDTH = 360
private const val FULL_WIDTH = 720
private const val STALE_MS = 3_000L
