package com.music.aalap.ui.theme

import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Liquid Glass, as on the iPhone (iOS 26): a nearly clear pane that bends what's behind it at its
 * rounded edge, softens it a little, darkens it a touch and catches a thin line of light on its
 * rim, while the page keeps moving live underneath.
 *
 * How: a layer ([liquidSource]) is drawn into a node; each pane redraws the piece of that layer
 * under it through a small shader that does the bending, tint and rim.
 *  - The tab bar and mini player ([liquidGlass]) are outside the pages, over the app's layer.
 *  - Glass inside a page ([glass]: cards, chips, search boxes, buttons) is the same material
 *    drawn in place ([ClearGlassNode]): a clear body, the same light rim and inner edge glow from
 *    the same kind of shader. It sits on the page's plain background (nothing there to bend), and
 *    drawing it in place keeps it in order with what covers it, fading and gliding with its page.
 * This is the same technique as the backdrop library, without raising Kotlin/Compose for it.
 *
 * Android 13+ gets all of it (shaders in the drawing pipeline arrived in 13). Android 12 gets the
 * blur only, with the tint and a drawn rim. Older phones keep the see-through fill glass. The cost
 * is the layer (what the old frosted blur already did) plus a shader over each pane's area, only on
 * frames where something under it moves.
 */
object LiquidGlass {
    /** Bending needs runtime shaders in the drawing pipeline: Android 13. */
    val lens: Boolean get() = Build.VERSION.SDK_INT >= 33
    /** Live blur of what's behind: Android 12. */
    val blur: Boolean get() = Build.VERSION.SDK_INT >= 31
    /** The app's layer, for the tab bar and mini player. */
    val pages = staticCompositionLocalOf<LiquidGlassState?> { null }
    /** A dark wash of about 16% on indigo, a light one on cream. */
    val tint: Color get() = if (AalapPalette.isLight) Color(0x38FFFFFF) else Color(0x29100B1C)
    /** The body of glass in pages: the page is plain behind it, so clear glass there is a faint
     *  brightening (as the iPhone's glass buttons on a dark page), not a darkening. */
    val clearBody: Color get() = if (AalapPalette.isLight) Color(0x59FFFFFF) else Color(0x12FFFFFF)
    /** The tab bar and mini player: smoky glass (about 55%), so their labels and the song's name
     *  read over any cover scrolling under them; still clear enough to see the page move. */
    val barTint: Color get() = if (AalapPalette.isLight) Color(0x99FFF8F1) else Color(0x8C07040E)
}

/** One piece of glass over a [LiquidGlassState]'s layer. Values that move are read while drawing. */
@Stable
class GlassPane {
    /** Where the pane is, in the root (set from its layout). */
    var rootBounds by mutableStateOf(Rect.Zero)
    /** Or, when set, where it is inside the layer's own box (the tab bar's drop). */
    var localRect: (() -> Rect)? = null
    /** Corner radius in px; null = fully round ends (a capsule). */
    var corner: (() -> Float)? = null
    var blurPx = 0f
    /** How far in from the edge the glass curves, and how far its rim reaches for what's beyond it (px). */
    var refractHeight: () -> Float = { 0f }
    var refractAmount: () -> Float = { 0f }
    /** Above 1 the pane enlarges what's under it (the drop over the tab icons). */
    var magnify: () -> Float = { 1f }
    var tint: () -> Color = { Color.Transparent }
    /** Colour boost of what shows through (1 = as is); glass makes colours a little richer. */
    var vibrancy = 1.15f
    var rim = 1f
    var rimWidth = 2f
    /** Split of colours at the rim, like thick glass (0 = none). */
    var chroma = 0.35f
    var alpha: () -> Float = { 1f }
    /** Hide what's under the pane in the layer itself (needed when the layer is see-through,
     *  as the tab row under the drop, or the icons would show twice). */
    var cutOut = false

    internal var node: Any? = null
    internal var clip: Any? = null
    internal var shader: Any? = null

    internal fun rectIn(origin: Offset): Rect = localRect?.invoke() ?: rootBounds.translate(-origin)
    internal fun cornerFor(r: Rect): Float = min(corner?.invoke() ?: (r.height / 2f), min(r.width, r.height) / 2f)
}

/** A layer panes can show through: the app, a page, or the tab row for its drop. */
@Stable
class LiquidGlassState {
    internal val panes = mutableStateListOf<GlassPane>()
    internal var origin by mutableStateOf(Offset.Zero)
    internal var content: Any? = null

    fun add(p: GlassPane) { if (p !in panes) panes.add(p) }
    fun remove(p: GlassPane) { panes.remove(p) }
}

/** What's drawn here shows through the panes of [state]. Keep the panes outside this box. */
fun Modifier.liquidSource(state: LiquidGlassState): Modifier =
    if (!LiquidGlass.blur) this else this
        .onGloballyPositioned { state.origin = it.positionInRoot() }
        .drawWithContent { if (Build.VERSION.SDK_INT >= 31) state.drawSource(this) else drawContent() }

/**
 * This box is Liquid Glass over the app's layer (the tab bar, the mini player): see [LiquidGlass].
 * [cornerRadius] null = capsule. Below Android 12 it's the see-through fill glass at [solidStrength].
 */
@Composable
fun Modifier.liquidGlass(
    cornerRadius: Dp? = null,
    tint: () -> Color = { LiquidGlass.tint },
    blur: Dp = 3.dp,
    refractHeight: Dp = 18.dp,
    refractAmount: Dp = 12.dp,
    alpha: () -> Float = { 1f },
    solidStrength: Float = 2.4f,
    state: LiquidGlassState? = LiquidGlass.pages.current,
): Modifier {
    val shape = if (cornerRadius == null) androidx.compose.foundation.shape.CircleShape
        else androidx.compose.foundation.shape.RoundedCornerShape(cornerRadius)
    if (state == null || !LiquidGlass.blur) return glassFill(shape, strength = solidStrength)
    val d = LocalDensity.current
    val pane = remember { GlassPane() }
    pane.corner = cornerRadius?.let { r -> { with(d) { r.toPx() } } }
    pane.blurPx = with(d) { blur.toPx() }
    pane.refractHeight = { with(d) { refractHeight.toPx() } }
    pane.refractAmount = { with(d) { refractAmount.toPx() } }
    pane.tint = tint
    pane.alpha = alpha
    pane.rimWidth = with(d) { 1.1.dp.toPx() }
    DisposableEffect(state) {
        state.add(pane)
        onDispose { state.remove(pane) }
    }
    val placed = this.onGloballyPositioned { pane.rootBounds = it.boundsInRoot() }
    // Android 13+: the shader draws the tint and the rim. Android 12: blur only, so the wash and
    // a light rim are drawn here, over it.
    return if (LiquidGlass.lens) placed else placed.glassRim(shape, tint)
}

/** Android 12's stand-in for the shader's tint and rim. */
private fun Modifier.glassRim(shape: Shape, tint: () -> Color): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }
    val edge = Brush.linearGradient(*Glass.specular.toTypedArray(), start = Offset.Zero, end = Offset(size.width, size.height))
    val rim = Stroke(width = 1.1.dp.toPx() * 2)
    onDrawWithContent {
        drawPath(path, tint())
        drawContent()
        clipPath(path) { drawPath(path, edge, style = rim) }
    }
}

// ── Glass inside pages ────────────────────────────────────────────────────────────────────────

internal data class ClearGlassElement(
    val shape: Shape,
    val tint: Color?,
    val tintAmount: Float,
    val strength: Float,
) : ModifierNodeElement<ClearGlassNode>() {
    override fun create() = ClearGlassNode(shape, tint, tintAmount, strength)
    override fun update(node: ClearGlassNode) = node.set(shape, tint, tintAmount, strength)
    override fun InspectorInfo.inspectableProperties() { name = "glass" }
}

/**
 * Glass in a page, drawn in place. Android 13+: Liquid Glass's material (a clear body, the light
 * caught on the rim top-left and fainter bottom-right, a soft glow just inside the edge), from the
 * same kind of shader as the bars. Older phones: the see-through fill glass. [strength] above 1.5
 * asks for a nearly solid pane (menus and notes over busy content), which keeps the fill.
 */
internal class ClearGlassNode(
    private var shape: Shape,
    private var tint: Color?,
    private var tintAmount: Float,
    private var strength: Float,
) : Modifier.Node(), DrawModifierNode {
    private var cachedFor: Size = Size.Unspecified
    private var cachedDir: LayoutDirection? = null
    private var path: androidx.compose.ui.graphics.Path? = null
    private var rimShader: Any? = null
    private var rimBrush: androidx.compose.ui.graphics.Brush? = null

    fun set(shape: Shape, tint: Color?, tintAmount: Float, strength: Float) {
        if (shape != this.shape) cachedFor = Size.Unspecified
        this.shape = shape; this.tint = tint; this.tintAmount = tintAmount; this.strength = strength
        invalidateDraw()
    }

    private val clear: Boolean get() = LiquidGlass.lens && strength <= 1.5f

    private fun ContentDrawScope.cache() {
        if (cachedFor == size && cachedDir == layoutDirection && (rimBrush != null || !clear)) return
        val o = shape.createOutline(size, layoutDirection, this)
        path = androidx.compose.ui.graphics.Path().apply { addOutline(o) }
        cachedFor = size; cachedDir = layoutDirection
        if (clear && Build.VERSION.SDK_INT >= 33) {
            val r = when (o) {
                is androidx.compose.ui.graphics.Outline.Rounded -> o.roundRect.topLeftCornerRadius.x
                is androidx.compose.ui.graphics.Outline.Rectangle -> 0f
                else -> min(size.width, size.height) / 2f
            }
            val sh = (rimShader as? RuntimeShader) ?: RuntimeShader(RIM).also { rimShader = it }
            sh.setFloatUniform("size", size.width, size.height)
            sh.setFloatUniform("radius", min(r, min(size.width, size.height) / 2f))
            sh.setFloatUniform("rim", if (AalapPalette.isLight) 0.9f else 0.6f)
            sh.setFloatUniform("rimWidth", 1.1.dp.toPx())
            sh.setFloatUniform("glow", min(14.dp.toPx(), min(size.width, size.height) * 0.4f))
            rimBrush = androidx.compose.ui.graphics.ShaderBrush(sh)
        }
    }

    override fun ContentDrawScope.draw() {
        cache()
        val p = path ?: run { drawContent(); return }
        if (!clear || rimBrush == null) { drawFill(p); return }
        val body = LiquidGlass.clearBody.let { b ->
            val t = tint
            val c = if (t == null) b else androidx.compose.ui.graphics.lerp(b, t.copy(alpha = b.alpha), tintAmount)
            c.copy(alpha = (c.alpha * max(strength, 0.6f)).coerceIn(0f, 1f))
        }
        clipPath(p) {
            drawRect(body)
            this@draw.drawContent()
            drawRect(rimBrush!!)
        }
    }

    /** The see-through fill glass (as before Liquid Glass). */
    private fun ContentDrawScope.drawFill(p: androidx.compose.ui.graphics.Path) {
        val base = Glass.fill.let { it.copy(alpha = (it.alpha * strength).coerceIn(0f, 1f)) }
        val t = tint
        val fill = if (t == null) base else androidx.compose.ui.graphics.lerp(base, t.copy(alpha = base.alpha), tintAmount)
        val top = Brush.verticalGradient(0f to Glass.sheen, 0.5f to Color.Transparent)
        val edge = Brush.linearGradient(*Glass.specular.toTypedArray(), start = Offset.Zero, end = Offset(size.width, size.height))
        val lens = Glass.lens
        val glow = Brush.linearGradient(0f to lens, 0.5f to Color.Transparent, 1f to lens.copy(alpha = lens.alpha * 0.6f), start = Offset.Zero, end = Offset(size.width, size.height))
        clipPath(p) {
            drawRect(fill)
            drawPath(p, top)
            this@drawFill.drawContent()
            drawPath(p, glow, style = Stroke(width = 5.dp.toPx() * 2))
            drawPath(p, edge, style = Stroke(width = 1.2.dp.toPx() * 2))
        }
    }
}

/** Glass in pages (and the bars' stand-in with no layer): see [ClearGlassNode]. */
internal fun Modifier.glassFill(shape: Shape, tint: Color? = null, tintAmount: Float = 0.45f, strength: Float = 1f): Modifier =
    this.then(ClearGlassElement(shape, tint, tintAmount, strength))

/** The rim and edge glow of glass in pages (AGSL), white over what's under it, smooth at the edge. */
private const val RIM = """
uniform float2 size;
uniform float radius;
uniform float rim;
uniform float rimWidth;
uniform float glow;

float sdRoundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 xy) {
    float2 hs = size * 0.5;
    float2 p = xy - hs;
    float d = sdRoundRect(p, hs, radius);
    float cover = clamp(0.5 - d, 0.0, 1.0);
    if (cover <= 0.0) { return half4(0.0); }
    float2 g = float2(
        sdRoundRect(p + float2(1.0, 0.0), hs, radius) - sdRoundRect(p - float2(1.0, 0.0), hs, radius),
        sdRoundRect(p + float2(0.0, 1.0), hs, radius) - sdRoundRect(p - float2(0.0, 1.0), hs, radius));
    float gl = length(g);
    float2 n = gl > 0.0001 ? g / gl : float2(0.0);
    float2 light = normalize(float2(-0.45, -1.0));
    float band = clamp(1.0 - (-d) / rimWidth, 0.0, 1.0);
    float lit = pow(max(dot(n, light), 0.0), 3.0) + 0.45 * pow(max(dot(n, -light), 0.0), 3.0);
    float edge = clamp(1.0 - (-d) / glow, 0.0, 1.0);
    float hl = rim * (band * (0.18 + lit) + 0.07 * edge * edge * (0.5 + lit));
    hl = min(hl, 1.0);
    return half4(half3(hl), half(hl)) * cover;
}
"""

// ── Drawing the layer and its panes ───────────────────────────────────────────────────────────

@RequiresApi(31)
private fun LiquidGlassState.drawSource(scope: ContentDrawScope) = with(scope) {
    val live = panes.filter { it.alpha() > 0.01f }
    val canvas = drawContext.canvas.nativeCanvas
    if (live.isEmpty() || !canvas.isHardwareAccelerated || size.width < 1f || size.height < 1f) {
        drawContent(); return@with
    }
    val node = (content as? RenderNode) ?: RenderNode("aalapGlassSource").also { content = it }
    node.setPosition(0, 0, ceil(size.width).toInt(), ceil(size.height).toInt())
    val rec = node.beginRecording()
    val ctx = drawContext
    val screen = ctx.canvas
    ctx.canvas = androidx.compose.ui.graphics.Canvas(rec)
    try { drawContent() } finally { ctx.canvas = screen; node.endRecording() }

    val cuts = live.filter { it.cutOut }
    if (cuts.isEmpty()) canvas.drawRenderNode(node)
    else {
        canvas.save()
        for (p in cuts) {
            val r = p.rectIn(origin)
            if (r.width <= 0f || r.height <= 0f) continue
            val c = p.cornerFor(r)
            canvas.clipOutPath(android.graphics.Path().apply {
                addRoundRect(r.left + 0.5f, r.top + 0.5f, r.right - 0.5f, r.bottom - 0.5f, c, c, android.graphics.Path.Direction.CW)
            })
        }
        canvas.drawRenderNode(node)
        canvas.restore()
    }
    for (p in live) drawPane(canvas, node, p)
}

@RequiresApi(31)
private fun LiquidGlassState.drawPane(canvas: android.graphics.Canvas, source: RenderNode, p: GlassPane) {
    val r = p.rectIn(origin)
    if (r.width < 1f || r.height < 1f) return
    val amount = p.refractAmount()
    val mag = p.magnify()
    // Room beyond the edge: the rim reads what's just outside it, and the blur reaches a little further.
    val m = ceil(max(amount * 1.5f, p.blurPx * 3f) + max(r.width, r.height) * (mag - 1f) + 4f)
    val left = floor(r.left - m)
    val top = floor(r.top - m)
    val w = ceil(r.width + 2 * m).toInt()
    val h = ceil(r.height + 2 * m).toInt()
    val ox = r.left - left
    val oy = r.top - top
    val corner = p.cornerFor(r)

    val pane = (p.node as? RenderNode) ?: RenderNode("aalapGlassPane").also { p.node = it }
    pane.setPosition(0, 0, w, h)
    val rec = pane.beginRecording()
    rec.translate(-left, -top)
    rec.drawRenderNode(source)
    pane.endRecording()
    val blur = if (p.blurPx >= 0.5f) RenderEffect.createBlurEffect(p.blurPx, p.blurPx, Shader.TileMode.CLAMP) else null

    canvas.save()
    canvas.translate(left, top)
    if (Build.VERSION.SDK_INT >= 33) {
        val shader = (p.shader as? RuntimeShader) ?: RuntimeShader(LENS).also { p.shader = it }
        val tint = p.tint()
        shader.setFloatUniform("origin", ox, oy)
        shader.setFloatUniform("size", r.width, r.height)
        shader.setFloatUniform("radius", corner)
        shader.setFloatUniform("refractH", max(p.refractHeight(), 1f))
        shader.setFloatUniform("refractAmt", amount)
        shader.setFloatUniform("magnify", max(mag, 0.5f))
        shader.setFloatUniform("tint", tint.red, tint.green, tint.blue, tint.alpha)
        shader.setFloatUniform("vibrancy", p.vibrancy)
        shader.setFloatUniform("rim", p.rim * if (AalapPalette.isLight) 0.9f else 0.55f)
        shader.setFloatUniform("rimWidth", p.rimWidth)
        shader.setFloatUniform("chroma", p.chroma)
        // The effect copies the shader's values when it's made, so it's made again each drawn frame
        // (only frames where the page or the pane moved).
        val lens = RenderEffect.createRuntimeShaderEffect(shader, "content")
        pane.setRenderEffect(if (blur != null) RenderEffect.createChainEffect(lens, blur) else lens)
        pane.alpha = p.alpha()
        canvas.drawRenderNode(pane)
    } else {
        // Android 12: the blurred piece, clipped to the pane's shape by a smooth outline clip.
        pane.setRenderEffect(blur)
        val clip = (p.clip as? RenderNode) ?: RenderNode("aalapGlassClip").also { p.clip = it }
        clip.setPosition(0, 0, w, h)
        clip.setOutline(Outline().apply { setRoundRect(ox.toInt(), oy.toInt(), (ox + r.width).toInt(), (oy + r.height).toInt(), corner) })
        clip.clipToOutline = true
        clip.alpha = p.alpha()
        val c = clip.beginRecording()
        c.drawRenderNode(pane)
        clip.endRecording()
        canvas.drawRenderNode(clip)
    }
    canvas.restore()
}

/**
 * The glass itself (AGSL). Per pixel of the pane: how far in from the rounded edge it is; near the
 * edge it reads from a little further out along the edge's direction (what's behind appears to
 * wrap round the rim, as through a thick curved pane), the split growing toward the rim; then the
 * colour boost, the tint, a thin highlight where light from the top-left catches the rim (and a
 * fainter one bottom-right), and a smooth edge.
 */
private const val LENS = """
uniform shader content;
uniform float2 origin;
uniform float2 size;
uniform float radius;
uniform float refractH;
uniform float refractAmt;
uniform float magnify;
uniform float4 tint;
uniform float vibrancy;
uniform float rim;
uniform float rimWidth;
uniform float chroma;

float sdRoundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;
}

half4 main(float2 xy) {
    float2 hs = size * 0.5;
    float2 c = origin + hs;
    float2 p = xy - c;
    float d = sdRoundRect(p, hs, radius);
    float cover = clamp(0.5 - d, 0.0, 1.0);
    if (cover <= 0.0) { return half4(0.0); }

    float2 g = float2(
        sdRoundRect(p + float2(1.0, 0.0), hs, radius) - sdRoundRect(p - float2(1.0, 0.0), hs, radius),
        sdRoundRect(p + float2(0.0, 1.0), hs, radius) - sdRoundRect(p - float2(0.0, 1.0), hs, radius));
    float gl = length(g);
    float2 n = gl > 0.0001 ? g / gl : float2(0.0);

    float edge = 1.0 - clamp(-d / refractH, 0.0, 1.0);
    float bend = refractAmt * (1.0 - sqrt(max(1.0 - edge * edge, 0.0)));
    float2 s = c + p / magnify + n * bend;

    half4 col = content.eval(s);
    if (bend > 0.5 && chroma > 0.0) {
        float2 ca = n * bend * chroma;
        col.r = content.eval(s + ca).r;
        col.b = content.eval(s - ca).b;
    }
    float l = dot(float3(col.rgb), float3(0.2126, 0.7152, 0.0722));
    col.rgb = half3(clamp(mix(float3(l), float3(col.rgb), vibrancy), float3(0.0), float3(col.a)));

    float t = tint.a;
    half4 outc = half4(col.rgb * (1.0 - t) + half3(tint.rgb) * t, col.a * (1.0 - t) + t);

    float2 light = normalize(float2(-0.45, -1.0));
    float band = clamp(1.0 - (-d) / rimWidth, 0.0, 1.0);
    float lit = pow(max(dot(n, light), 0.0), 3.0) + 0.45 * pow(max(dot(n, -light), 0.0), 3.0);
    float hl = rim * band * lit + 0.05 * edge * edge * rim;
    outc.rgb = half3(min(float3(outc.rgb) + hl, float3(1.0)));
    outc.a = max(outc.a, half(hl));
    return outc * cover;
}
"""
