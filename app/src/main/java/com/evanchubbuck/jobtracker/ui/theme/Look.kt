package com.evanchubbuck.jobtracker.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

/** One color theme: a soft backdrop of [base] and four [tints], with see-through cards on top. */
class Look internal constructor(val dark: Boolean, accent: Long, fill: Long, base: Long, sheet: Long, tints: List<Long>) {
    val accent = Color(accent)
    /** Main buttons. Their text is always white. */
    val fill = Color(fill)
    val base = Color(base)
    /** Menus, dialogs and bottom sheets are solid, so what's behind them never mixes with their text. */
    val sheet = Color(sheet)
    val tints = tints.map { Color(it) }
    val glass = if (dark) Color(0xFF20262B).copy(alpha = 0.58f) else Color.White.copy(alpha = 0.66f)
    val glassEdge = Color.White.copy(alpha = if (dark) 0.12f else 0.75f)
    val button = if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.72f)
    val ink = if (dark) Color(0xFFF1F4F6) else Color(0xFF15212B)
    val muted = if (dark) Color(0xFFC6CED4) else Color(0xFF3F4C56)
    val error = if (dark) Color(0xFFFFB9B1) else Color(0xFF9B1511)

    val scheme: ColorScheme = run {
        val soft = this.accent.copy(alpha = if (dark) 0.24f else 0.16f).compositeOver(this.sheet)
        val variant = ink.copy(alpha = 0.08f).compositeOver(this.sheet)
        val edge = ink.copy(alpha = 0.38f).compositeOver(this.sheet)
        (if (dark) darkColorScheme() else lightColorScheme()).copy(
            primary = this.accent, onPrimary = if (dark) Color(0xFF10161B) else Color.White,
            primaryContainer = soft, onPrimaryContainer = ink, secondary = this.accent,
            secondaryContainer = soft, onSecondaryContainer = ink, tertiary = this.accent,
            background = this.base, onBackground = ink, surface = this.sheet, onSurface = ink,
            surfaceVariant = variant, onSurfaceVariant = muted, surfaceTint = this.accent,
            surfaceContainerLowest = this.sheet, surfaceContainerLow = this.sheet, surfaceContainer = this.sheet,
            surfaceContainerHigh = this.sheet, surfaceContainerHighest = variant,
            outline = edge, outlineVariant = ink.copy(alpha = 0.18f).compositeOver(this.sheet), error = error)
    }

    companion object {
        val Light = Look(false, 0xFF0E5A42, 0xFF176B51, 0xFFE3F0EA, 0xFFF8FBF9, listOf(0xFFB5E3CF, 0xFFC6E0F2, 0xFFDDEDC9, 0xFFBFE4DC))
        val Dark = Look(true, 0xFF8FD9B5, 0xFF1D7354, 0xFF101A22, 0xFF1B2933, listOf(0xFF1B4A3A, 0xFF1B3750, 0xFF26323E, 0xFF153C39))
        val Ocean = Look(false, 0xFF00557F, 0xFF00648F, 0xFFBDE1EC, 0xFFF3FAFD, listOf(0xFF85D3EC, 0xFF95D9E9, 0xFFC8D6EE, 0xFFB9E7E3))
        val Sunset = Look(false, 0xFF8A2A10, 0xFFB03A17, 0xFFF0D2C2, 0xFFFFF8F4, listOf(0xFFF6CF8D, 0xFFF3BBB1, 0xFFE8C6EB, 0xFFF2D6BC))
        val Lavender = Look(false, 0xFF4A2890, 0xFF6A42BC, 0xFFE4C6E8, 0xFFFCF7FE, listOf(0xFFE8AEE1, 0xFFDFB2DF, 0xFFCFCBEC, 0xFFF0C8DE))
        val Midnight = Look(true, 0xFFBCC5FF, 0xFF4A55C8, 0xFF262C4B, 0xFF262A40, listOf(0xFF2F3A6E, 0xFF143546, 0xFF43204D, 0xFF303058))
        val Ember = Look(true, 0xFFFFBC7D, 0xFFAD4512, 0xFF40251F, 0xFF33251F, listOf(0xFF5E3919, 0xFF5A2323, 0xFF3A2F20, 0xFF522D1E))
    }
}

val LocalLook = staticCompositionLocalOf { Look.Dark }

/** The backdrop. It's painted once at a tiny size and stretched, so scrolling costs older phones almost nothing. */
fun Modifier.backdrop(look: Look): Modifier = drawWithCache {
    val small = Size(72f, (72f * size.height / size.width.coerceAtLeast(1f)).coerceIn(32f, 220f).roundToInt().toFloat())
    val image = ImageBitmap(small.width.toInt(), small.height.toInt())
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), small) {
        drawRect(look.base)
        val spots = listOf(Offset(0.95f, 0.14f), Offset(0.02f, 0.62f), Offset(1f, 0.92f), Offset(0.1f, 0.02f))
        spots.zip(look.tints).forEach { (spot, tint) ->
            drawRect(Brush.radialGradient(listOf(tint, tint.copy(alpha = 0f)), Offset(spot.x * size.width, spot.y * size.height), size.height * 0.45f))
        }
    }
    val target = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
    onDrawBehind { drawImage(image, dstSize = target, filterQuality = FilterQuality.Low) }
}
