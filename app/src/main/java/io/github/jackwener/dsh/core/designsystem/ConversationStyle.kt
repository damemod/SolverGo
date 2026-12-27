package io.github.jackwener.dsh.core.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R

/** Responsive conversation metrics for small / medium / large phones and foldables, no hard-coded screen widths. */
enum class ScreenBand { Compact, Medium, Expanded }

/** Where the turn navigator lives; Off hides it completely. */
enum class TurnRailStyle(val id: String) {
    Right("right"), Edge("edge"), Off("off");
    companion object { fun of(raw: String?): TurnRailStyle = entries.firstOrNull { it.id == raw } ?: Right }
}

data class ConversationMetrics(
    val band: ScreenBand,
    val gutter: Dp,
    val heroArt: Dp,
    val railWidth: Dp,
    val resultMaxWidth: Dp,
) {
    /**
     * README composer width: comfortable at rest (hero ≈84%, bottom dock ≈92%), full width once focused
     * or carrying content. Derived from the actual window so compact/medium/large screens never overflow.
     */
    fun composerWidth(windowWidth: Dp, expanded: Boolean, restFraction: Float = 0.84f): Dp {
        val full = (windowWidth - gutter * 2).coerceAtLeast(200.dp)
        if (expanded) return full
        return minOf((windowWidth * restFraction).coerceIn(248.dp, 360.dp), full)
    }

    companion object {
        fun of(width: Dp): ConversationMetrics = when {
            width < 360.dp -> ConversationMetrics(ScreenBand.Compact, 12.dp, 96.dp, 28.dp, 480.dp)
            width < 600.dp -> ConversationMetrics(ScreenBand.Medium, 16.dp, 114.dp, 32.dp, 560.dp)
            else -> ConversationMetrics(ScreenBand.Expanded, 20.dp, 132.dp, 36.dp, 640.dp)
        }
    }
}

/** Soft luminous halo for the single high-attention primary action (consent send). */
fun Modifier.glow(shape: androidx.compose.ui.graphics.Shape, color: Color) = shadow(
    6.dp, shape,
    ambientColor = color.copy(alpha = 0.24f), spotColor = color.copy(alpha = 0.18f),
)

/** A compact 20dp tinted icon tile used by folded thinking / tool rows and result bars. */
@Composable
fun DshTile(
    @DrawableRes icon: Int,
    tint: Color = Dsh.colors.labelTertiary,
    background: Color = Dsh.colors.hoverSolid,
    size: androidx.compose.ui.unit.Dp = 24.dp,
) {
    val c = Dsh.colors
    Box(
        Modifier.size(size).clip(Radius.sm).background(background)
            .border(Hairline, c.borderL1, Radius.sm),
        contentAlignment = Alignment.Center,
    ) {
        DIcon(icon, size = 13.dp, tint = tint)
    }
}

/** Default-folded thinking / tool summary row: tile · title · optional trailing · chevron. */
@Composable
fun DshFoldRow(
    @DrawableRes icon: Int,
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    live: Boolean = false,
    think: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val tileBg = if (think) c.businessTertiary else c.hoverSolid
    val tileFg = if (think) c.business else c.labelSecondary
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp).pressable(onToggle, Radius.sm)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshTile(icon, tint = tileFg, background = tileBg)
        if (live) ShimmerText(title, DshType.xs13, c.labelSecondary, true, Modifier.weight(1f, fill = false))
        else Text(title, Modifier.weight(1f, fill = false), style = DshType.xs13, color = c.labelSecondary, maxLines = 1)
        trailing?.invoke()
        Chevron(open = expanded, size = 12.dp, tint = c.labelTertiary)
    }
}

/** Expanded fold content: a quiet 1dp guide line with step rows. */
@Composable
fun DshFoldBody(
    modifier: Modifier = Modifier,
    onCollapse: (() -> Unit)? = null,
    guide: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Dsh.colors
    Row(
        modifier.fillMaxWidth()
            .then(if (onCollapse != null) Modifier.tapToCollapse(onCollapse) else Modifier)
            .padding(start = if (guide) 12.dp else 4.dp, top = 2.dp, bottom = 4.dp),
    ) {
        if (guide) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(c.borderL2))
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            content()
            if (onCollapse != null) DshCollapseHint(onCollapse)
        }
    }
}

/** A tap anywhere in an expanded fold collapses its owner; nested controls consume their taps first. */
fun Modifier.tapToCollapse(onCollapse: () -> Unit): Modifier =
    pointerInput(onCollapse) { detectTapGestures(onTap = { onCollapse() }) }

/** One-tap collapse affordance for expanded folds: large target, unobtrusive at the bottom edge. */
@Composable
fun DshCollapseHint(onCollapse: () -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 30.dp).pressable(onCollapse, Radius.sm).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        Text(stringResource(R.string.fold_collapse), style = DshType.xxs12, color = c.labelCaption)
        Spacer(Modifier.width(3.dp))
        Chevron(open = true, size = 11.dp, tint = c.labelCaption)
    }
}

/** 5dp status dot for expanded fold steps (done / running / waiting). */
@Composable
fun DshStepDot(kind: DshStepKind) {
    val c = Dsh.colors
    val color = when (kind) {
        DshStepKind.Done -> c.success
        DshStepKind.Running -> c.business
        DshStepKind.Waiting -> c.warn
    }
    Box(Modifier.size(6.dp).clip(CircleShape).background(color))
}

enum class DshStepKind { Done, Running, Waiting }

/** Home visual anchor: original whale vector inside a soft circular wash, never redrawn. */
@Composable
fun DshHeroArt(size: Dp = 114.dp) {
    val c = Dsh.colors
    val from = if (c.isDark) c.businessTertiary.copy(alpha = 0.55f) else c.bubble.copy(alpha = 0.85f)
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(Brush.radialGradient(listOf(from, Color.Transparent))),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size * 0.82f).clip(CircleShape)
                .border(Hairline, if (c.isDark) c.borderL3 else c.borderL2, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Whale(width = size * 0.386f, tint = c.labelPrimary)
        }
    }
}
