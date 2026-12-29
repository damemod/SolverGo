package io.github.jackwener.dsh.core.designsystem

import android.provider.Settings
import android.graphics.BitmapFactory
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.view.WindowCompat
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.core.data.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private fun style(size: Int, line: Int, weight: Int = 400, family: FontFamily = FontFamily.Default) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), fontFamily = family)

/** dsh `--dsw-font-*` scale plus the markdown/code tokens (docs/design-tokens.md). */
object DshType {
    val xl24 = style(24, 32, 600)
    val l20 = style(20, 28, 500)
    val base16 = style(16, 24)
    val base16m = style(16, 24, 500)
    val s14 = style(14, 22)
    val s14m = style(14, 22, 500)
    val xs13 = style(13, 20)
    val xs13m = style(13, 20, 500)
    val xxs12 = style(12, 18)
    val xxs12m = style(12, 18, 500)
    val xxxs11 = style(11, 14)
    val xxxs11m = style(11, 14, 500)
    val tiny10 = style(10, 16)
    /** Process rows (DisclosureRow): 13/24. */
    val row13 = style(13, 24)
    /** Markdown body 14/24. */
    val body = style(14, 24)
    val mono11 = style(11, 16, family = FontFamily.Monospace)
    val mono12 = style(12, 19, family = FontFamily.Monospace)
    val mono13 = style(13, 20, family = FontFamily.Monospace)
}

private val M3Typography = Typography(
    headlineMedium = style(28, 36, 600),
    headlineSmall = DshType.xl24,
    titleLarge = DshType.l20,
    titleMedium = DshType.base16m,
    titleSmall = DshType.s14m,
    bodyLarge = DshType.base16,
    bodyMedium = DshType.s14,
    bodySmall = DshType.xs13,
    labelLarge = DshType.s14m,
    labelMedium = DshType.xxs12m,
    labelSmall = DshType.xxxs11m,
)

/** dsh radius tiers (docs/ui-radius.md). */
object Radius {
    val xs = RoundedCornerShape(4.dp)
    val sm = RoundedCornerShape(8.dp)
    val tile = RoundedCornerShape(10.dp)
    val md = RoundedCornerShape(12.dp)
    val lg = RoundedCornerShape(16.dp)
    val xl = RoundedCornerShape(20.dp)
    val panel = RoundedCornerShape(28.dp)
}

private val M3Shapes = Shapes(extraSmall = Radius.xs, small = Radius.sm, medium = Radius.md, large = Radius.lg, extraLarge = Radius.panel)

/** The DSH hairline: 0.5 px borders become 0.5 dp. */
val Hairline = 0.5.dp

/** True when the user turned animations off (dsh disables shimmer/whale/spinners under reduced motion). */
val LocalReducedMotion = staticCompositionLocalOf { false }

/** Optional theme-pack backdrop image, drawn behind transparent page roots. */
data class ThemeBackdrop(val image: ImageBitmap?, val dim: Float)
val LocalThemeBackdrop = staticCompositionLocalOf { ThemeBackdrop(null, 0.55f) }

/** System text size and the in-app text size multiply, capped so fixed-height rows never clip. */
internal fun combinedFontScale(systemFontScale: Float, appFontScale: Float): Float =
    (systemFontScale.coerceAtLeast(0.01f) * appFontScale.coerceAtLeast(0.01f)).coerceIn(0.85f, 2.5f)

@Composable
fun DshTheme(
    mode: ThemeMode = ThemeMode.System,
    themePack: String? = ThemePacks.DEFAULT_ID,
    customThemePacks: List<CustomThemePack> = emptyList(),
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) { ThemeMode.System -> isSystemInDarkTheme(); ThemeMode.Dark -> true; ThemeMode.Light -> false }
    val pack = remember(themePack, customThemePacks) { ThemePacks.resolve(themePack, customThemePacks) }
    val colors = if (dark) pack.dark else pack.light
    val scheme = remember(colors) { schemeOf(colors) }
    val selection = remember(colors) { TextSelectionColors(colors.business, Color(0x663B82F6)) }
    val context = LocalContext.current
    val density = LocalDensity.current
    val systemFontScale = LocalConfiguration.current.fontScale
    val effectiveFontScale = combinedFontScale(systemFontScale, fontScale)
    val scaledDensity = remember(density, effectiveFontScale) { Density(density.density, effectiveFontScale) }
    val backdrop by produceState(initialValue = ThemeBackdrop(null, pack.backgroundDim), pack.background, pack.backgroundDim) {
        val name = pack.background
        value = if (name == null) ThemeBackdrop(null, pack.backgroundDim) else ThemeBackdrop(
            withContext(Dispatchers.IO) {
                runCatching {
                    BitmapFactory.decodeFile(java.io.File(java.io.File(context.filesDir, "theme_bg"), name).absolutePath)?.asImageBitmap()
                }.getOrNull()
            },
            pack.backgroundDim,
        )
    }
    val reduced = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    // System-bar icons follow the in-app theme, not the system night mode (enableEdgeToEdge's default).
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        context.findActivity()?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    CompositionLocalProvider(
        LocalDshColors provides colors,
        LocalDensity provides scaledDensity,
        LocalReducedMotion provides reduced,
        LocalTextSelectionColors provides selection,
        LocalThemeBackdrop provides backdrop,
    ) {
        MaterialTheme(colorScheme = scheme, typography = M3Typography, shapes = M3Shapes, content = content)
    }
}

object Dsh {
    val colors: DshColors
        @Composable @ReadOnlyComposable get() = LocalDshColors.current
}

/**
 * Page-root background: solid [DshColors.bgBase], or the active theme pack's backdrop image
 * center-cropped with its scrim. Use on full-screen roots so the image shows through.
 */
@Composable
fun Modifier.dshBackground(): Modifier {
    val c = Dsh.colors
    val backdrop = LocalThemeBackdrop.current
    return drawBehind {
        drawRect(c.bgBase)
        val img = backdrop.image ?: return@drawBehind
        val scale = maxOf(size.width / img.width, size.height / img.height)
        val w = (img.width * scale).roundToInt()
        val h = (img.height * scale).roundToInt()
        drawImage(
            image = img,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(img.width, img.height),
            dstOffset = IntOffset(((size.width - w) / 2f).roundToInt(), ((size.height - h) / 2f).roundToInt()),
            dstSize = IntSize(w, h),
        )
        drawRect(c.bgBase.copy(alpha = backdrop.dim))
    }
}

fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c; c = c.baseContext }
    return null
}
