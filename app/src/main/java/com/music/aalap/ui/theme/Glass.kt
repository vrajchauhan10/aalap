package com.music.aalap.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeChild
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility

/**
 * The glass, minimal look (the same as the iPhone's): see-through cards and bars with a soft light
 * at the top edge and a thin bright rim, over [aalapBackdrop]'s saffron glow.
 *
 * No live blur of what's behind: Android has no system glass, and blurring the page under every
 * bar redraws it on each scrolled frame (battery). A see-through fill over a soft, still glow
 * reads as glass at no extra cost: these are plain fills, drawn like the solid colours before.
 *
 * The colours are read from [AalapPalette] while the screen is built, so switching between the
 * cream and indigo themes restyles every glass surface at once.
 */
object Glass {
    /** The glass itself: the theme's card colour, mostly see-through, as the iPhone's frosted cards
     *  (about 38% on indigo, 50% on cream; it was 62% / 65% and read as flat panels on the vivo).
     *  Cards sit on the page's still glow, so nothing moving shows through them. */
    val fill: Color get() = if (AalapPalette.isLight) Color(0x80FFFFFF) else Color(0x611C1530)
    /** The light caught along the top of the glass (a touch brighter, so thinner glass still reads as a pane). */
    val sheen: Color get() = if (AalapPalette.isLight) Color(0x66FFFFFF) else Color(0x1FFFFFFF)
    /** The rim: brighter at the top, fading toward the bottom. */
    val rimTop: Color get() = if (AalapPalette.isLight) Color(0xE6FFFFFF) else Color(0x52FFFFFF)
    val rimBottom: Color get() = if (AalapPalette.isLight) Color(0x1A1A1226) else Color(0x0FFFFFFF)

    // Liquid Glass's edge, as on the iPhone (iOS 26): light caught bright on the top-left edge,
    // fainter on the bottom-right, almost none on the sides between; and a soft bright band just
    // inside the edge, so the glass reads as thick and curved (the iPhone also bends what's
    // behind at that band, which Android 12's drawing can't do).
    /** The specular edge, top-left → bottom-right. */
    val specular: List<Pair<Float, Color>> get() = if (AalapPalette.isLight)
        listOf(0f to Color(0xF2FFFFFF), 0.32f to Color(0x80FFFFFF), 0.68f to Color(0x26FFFFFF), 1f to Color(0x33201A30))
    else listOf(0f to Color(0x8CFFFFFF), 0.3f to Color(0x24FFFFFF), 0.7f to Color(0x0DFFFFFF), 1f to Color(0x47FFFFFF))
    /** The lens band inside the edge. */
    val lens: Color get() = if (AalapPalette.isLight) Color(0x40FFFFFF) else Color(0x14FFFFFF)
}

/**
 * Glass in [shape]. [tint] washes it with a colour (the mini player takes the cover's), at
 * [tintAmount]; [strength] makes it more (1.2) or less (0.8) see-through.
 */
fun Modifier.glass(shape: Shape, tint: Color? = null, tintAmount: Float = 0.45f, strength: Float = 1f): Modifier {
    val base = Glass.fill.let { it.copy(alpha = (it.alpha * strength).coerceIn(0f, 1f)) }
    val fill = if (tint == null) base else androidx.compose.ui.graphics.lerp(base, tint.copy(alpha = base.alpha), tintAmount)
    val sheen = Glass.sheen
    val specular = Glass.specular.toTypedArray()
    val lens = Glass.lens
    return this
        .clip(shape)
        .background(fill)
        // Built once per size (the shape's outline and brushes); each frame just draws them.
        .drawWithCache {
            val path = androidx.compose.ui.graphics.Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
            val top = Brush.verticalGradient(0f to sheen, 0.5f to Color.Transparent)
            val edge = Brush.linearGradient(*specular, start = Offset.Zero, end = Offset(size.width, size.height))
            // Strokes are centred on the outline and clipped to the shape, so each shows its inner half.
            val rim = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2.dp.toPx() * 2)
            val band = androidx.compose.ui.graphics.drawscope.Stroke(width = 5.dp.toPx() * 2)
            val glow = Brush.linearGradient(0f to lens, 0.5f to Color.Transparent, 1f to lens.copy(alpha = lens.alpha * 0.6f), start = Offset.Zero, end = Offset(size.width, size.height))
            onDrawWithContent {
                drawPath(path, top)
                drawContent()
                drawPath(path, glow, style = band)
                drawPath(path, edge, style = rim)
            }
        }
}

/**
 * Real frosted glass, Android 12 and later: the pages are drawn into one layer ([Modifier.haze]
 * in App) and the tab bar and mini player blur what's under them ([frosted]). Earlier Android
 * has no cheap blur, so there they keep the nearly solid glass.
 */
object Frost {
    val on: Boolean get() = android.os.Build.VERSION.SDK_INT >= 31
    val state = androidx.compose.runtime.staticCompositionLocalOf<dev.chrisbanes.haze.HazeState?> { null }
    /** The blur itself: clear like Liquid Glass (what's behind is softened, its colours and shapes
     *  still easy to make out), yet enough that titles under the bar can't be read through it. */
    fun style() = dev.chrisbanes.haze.HazeStyle(
        tint = if (AalapPalette.isLight) Color(0x26FFFFFF) else Color(0x14100B1C),
        blurRadius = 20.dp,
        noiseFactor = 0.04f,
    )
}

/**
 * Glass that blurs the page under it where Android can (12+), with a lighter see-through fill
 * on top; otherwise the nearly solid glass at [solidStrength].
 */
@androidx.compose.runtime.Composable
fun Modifier.frosted(shape: Shape, tint: Color? = null, tintAmount: Float = 0.45f, solidStrength: Float = 2.4f): Modifier {
    val state = Frost.state.current
    return if (Frost.on && state != null) this
        .hazeChild(state, shape, Frost.style())
        // A light fill over the blur (~27%): Liquid Glass is mostly clear.
        .glass(shape, tint, tintAmount, strength = 0.7f)
    else glass(shape, tint, tintAmount, strength = solidStrength)
}

/**
 * Once a list has scrolled, its content melts away over the top [height] instead of being cut
 * in a hard line under the clock bar (the iPhone blurs that edge). Fades in over 0.2 s when
 * scrolling starts; at the top of the page nothing is faded, so titles stay crisp. Only while
 * scrolled is the list drawn into its own layer (what the fade needs); read only while drawing.
 */
@androidx.compose.runtime.Composable
fun Modifier.fadeTopWhen(scrolled: Boolean, height: androidx.compose.ui.unit.Dp = 24.dp): Modifier {
    val k by androidx.compose.animation.core.animateFloatAsState(if (scrolled) 1f else 0f, androidx.compose.animation.core.tween(220), label = "fadeTop")
    return this
        .layerWhenFading { k }
        .drawWithContent {
            drawContent()
            val f = k
            if (f > 0f) {
                val h = height.toPx()
                drawRect(
                    Brush.verticalGradient(0f to Color.Black.copy(alpha = 1f - f), 1f to Color.Black, startY = 0f, endY = h),
                    size = androidx.compose.ui.geometry.Size(size.width, h),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                )
            }
        }
}

private fun Modifier.layerWhenFading(k: () -> Float): Modifier = this.graphicsLayer {
    compositingStrategy = if (k() > 0f) androidx.compose.ui.graphics.CompositingStrategy.Offscreen else androidx.compose.ui.graphics.CompositingStrategy.Auto
}

/**
 * Room for the clock bar at the top of a page, kept while the player has the clock bar hidden.
 * The plain padding follows it live, so every page under the player moved up by the bar's height
 * while it was open and dropped back down in view as it closed (seen on the vivo).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@androidx.compose.runtime.Composable
fun Modifier.statusBarsSteady(): Modifier =
    this.windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)

/**
 * The colour of the song that's playing, for the page's glow: it drifts there over about a second
 * when the song changes (the mini player sets it, from the colour it already reads off the cover).
 * Read only while drawing, so the drift repaints the glow without rebuilding any screen.
 */
object BackdropTint {
    val color = androidx.compose.animation.Animatable(Color(0xFFFF8A3D))
    /** True once a song's colour arrived; before that the glow is plain saffron. */
    var hasSong = false
}

/**
 * The page behind everything: the theme colour with a glow at the top left in the playing song's
 * colour (saffron before any song) and a gold one at the top right, so the glass above has a
 * little colour to show through. Nothing animates except that slow drift between songs.
 */
fun Modifier.aalapBackdrop(): Modifier {
    val page = AppBackground
    val light = AalapPalette.isLight
    val saffron = Saffron
    val gold = SaffronGold.copy(alpha = if (light) 0.12f else 0.10f)
    return this.drawBehind {
        drawRect(page)
        // A song's colour, kept a little warm (a third saffron) so the page still feels like Aalap.
        val song = if (BackdropTint.hasSong) androidx.compose.ui.graphics.lerp(BackdropTint.color.value, saffron, 0.33f) else saffron
        val tint = song.copy(alpha = if (light) 0.18f else 0.26f)
        val r1 = size.width * 1.05f
        drawRect(Brush.radialGradient(listOf(tint, Color.Transparent), center = Offset.Zero, radius = r1))
        val r2 = size.width * 0.8f
        drawRect(Brush.radialGradient(listOf(gold, Color.Transparent), center = Offset(size.width, 0f), radius = r2))
    }
}
