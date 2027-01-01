package com.music.aalap.ui.navigation

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.aalap.ui.components.kickOn
import com.music.aalap.ui.theme.AalapPalette
import com.music.aalap.ui.theme.GlassPane
import com.music.aalap.ui.theme.LiquidGlass
import com.music.aalap.ui.theme.LiquidGlassState
import com.music.aalap.ui.theme.TextMuted
import com.music.aalap.ui.theme.liquidGlass
import com.music.aalap.ui.theme.liquidSource
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

/** The tab colour under the drop: Aalap's orange (a deeper one on cream, to read on it). */
private val TabOrange: Color get() = if (AalapPalette.isLight) Color(0xFFD0601A) else Color(0xFFF2914A)

/**
 * The floating tab bar, Liquid Glass like the iPhone's: every tab shows its icon with a small
 * label under it, in equal widths. A glass drop sits on the chosen tab. Tap a tab, or press
 * anywhere on the bar and slide: the drop follows the finger (a little bigger while pressed,
 * stretched by speed, enlarging the icons under it), each tab turns orange as the drop passes and
 * gives a light tick, and on release the drop springs to the nearest tab and opens it. A drag that
 * is cancelled (or released far off the bar) goes back to the current tab. It also moves when the
 * tab changes any other way (the back button).
 */
@Composable
fun LiquidTabBar(
    items: List<Routes>,
    selectedIndex: Int,
    onSelect: (Routes) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val select by rememberUpdatedState(onSelect)
    val current by rememberUpdatedState(selectedIndex)

    var widthPx by remember { mutableFloatStateOf(0f) }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val count = items.size
    fun tabW() = if (count == 0) 0f else widthPx / count
    fun centerOf(i: Int) = tabW() * (i + 0.5f)
    fun indexAt(x: Float) = if (tabW() <= 0f) 0 else (x / tabW()).toInt().coerceIn(0, count - 1)

    // Where the drop is (its centre), how pressed it is (0…1) and how stretched by speed (0…~0.3).
    val dropX = remember { Animatable(Float.NaN) }
    val press = remember { Animatable(0f) }
    val stretch = remember { Animatable(0f) }
    var dragging by remember { mutableIntStateOf(0) }
    val snap = spring<Float>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)

    // First layout: sit on the chosen tab. Later: follow the chosen tab when it changes any other
    // way (back button, a link), unless a finger is moving the drop.
    LaunchedEffect(selectedIndex, widthPx) {
        if (widthPx <= 0f || selectedIndex < 0) return@LaunchedEffect
        if (dropX.value.isNaN()) dropX.snapTo(centerOf(selectedIndex))
        else if (dragging == 0) dropX.animateTo(centerOf(selectedIndex), snap)
    }

    // The drop is a pane over the tab row (the row is its own layer), so it shows those icons
    // bent and enlarged, as the iPhone's does.
    val row = remember { LiquidGlassState() }
    val drop = remember { GlassPane() }
    val dropRect: () -> Rect = {
        val x = dropX.value
        if (x.isNaN() || widthPx <= 0f) Rect.Zero else {
            val p = press.value
            val s = stretch.value
            val inset = with(density) { 5.dp.toPx() }
            val w = (tabW() - inset * 2) * (1f + 0.12f * p) * (1f + s)
            val h = (heightPx - inset * 2) * (1f + 0.16f * p) * (1f - 0.28f * s)
            Rect(x - w / 2, heightPx / 2 - h / 2, x + w / 2, heightPx / 2 + h / 2)
        }
    }
    drop.localRect = dropRect
    drop.corner = null
    drop.blurPx = 0f
    drop.cutOut = true
    drop.chroma = 0.5f
    drop.rim = 1.15f
    drop.rimWidth = with(density) { 1.2.dp.toPx() }
    drop.vibrancy = 1.05f
    drop.refractHeight = { with(density) { 14.dp.toPx() } }
    drop.refractAmount = { with(density) { (3f + 7f * press.value).dp.toPx() } }
    drop.magnify = { 1f + 0.16f * press.value }
    drop.tint = { Color.White.copy(alpha = (if (AalapPalette.isLight) 0.30f else 0.07f) + 0.05f * press.value) }
    DisposableEffect(row) {
        row.add(drop)
        onDispose { row.remove(drop) }
    }

    Box(
        modifier = modifier
            .padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 10.dp)
            .fillMaxWidth()
            .height(64.dp)
            .liquidGlass(cornerRadius = 32.dp, tint = { LiquidGlass.barTint }, blur = 8.dp, refractHeight = 20.dp, refractAmount = 12.dp,
                alpha = { 1f - SheetCover.rise * 0.7f })
            .onSizeChanged { widthPx = it.width.toFloat(); heightPx = it.height.toFloat() }
            .pointerInput(count) {
                val off = 64.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    scope.launch { press.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 600f)) }
                    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var moved = false
                    var cancelled = false
                    var last = indexAt(if (dropX.value.isNaN()) down.position.x else dropX.value)
                    var lastPos = down.position
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id }
                            if (ch == null) { cancelled = true; break }
                            if (!ch.pressed) {
                                // A lift someone else already took (a system cancel) is not a choice.
                                if (ch.isConsumed && !moved) cancelled = true
                                lastPos = ch.position
                                break
                            }
                            tracker.addPosition(ch.uptimeMillis, ch.position)
                            lastPos = ch.position
                            if (!moved && abs(ch.position.x - down.position.x) > viewConfiguration.touchSlop) {
                                moved = true
                                dragging++
                            }
                            if (moved) {
                                ch.consume()
                                val x = ch.position.x.coerceIn(centerOf(0), centerOf(count - 1))
                                val v = abs(tracker.calculateVelocity().x)
                                scope.launch {
                                    dropX.snapTo(x)
                                    stretch.snapTo(min(v / (2600.dp.toPx()), 0.3f))
                                }
                                val i = indexAt(x)
                                if (i != last) {
                                    last = i
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        cancelled = true
                        throw e
                    } finally {
                        if (moved) dragging--
                        scope.launch { press.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 500f)) }
                        scope.launch { stretch.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 400f)) }
                        // Let go far above or below the bar: treated as changing your mind.
                        val farOff = lastPos.y < -off || lastPos.y > size.height + off
                        when {
                            cancelled || (moved && farOff) ->
                                if (current >= 0) scope.launch { dropX.animateTo(centerOf(current), snap) }
                            moved -> {
                                val i = indexAt(dropX.value)
                                scope.launch { dropX.animateTo(centerOf(i), snap) }
                                select(items[i])
                            }
                            else -> {
                                val i = indexAt(down.position.x)
                                if (i != current) scope.launch { dropX.animateTo(centerOf(i), snap) }
                                select(items[i])
                            }
                        }
                    }
                }
            },
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                // Before Android 13 there is no lens: the drop is a drawn pane of orange-tinted glass.
                .then(if (LiquidGlass.lens) Modifier else Modifier.drawBehind {
                    val r = dropRect()
                    if (r.width > 0f) {
                        val c = CornerRadius(r.height / 2)
                        drawRoundRect(TabOrange.copy(alpha = 0.18f + 0.06f * press.value), Offset(r.left, r.top), Size(r.width, r.height), c)
                        drawRoundRect(Color.White.copy(alpha = 0.35f), Offset(r.left, r.top), Size(r.width, r.height), c, style = Stroke(1.dp.toPx()))
                    }
                })
                .liquidSource(row),
        ) {
            val shade = if (AalapPalette.isLight) Color.White.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.75f)
            items.forEachIndexed { i, item ->
                // Orange as the drop comes over the tab, fading back as it leaves.
                val near = if (dropX.value.isNaN() || tabW() <= 0f) (if (i == selectedIndex) 1f else 0f)
                    else (1f - abs(dropX.value - centerOf(i)) / tabW()).coerceIn(0f, 1f)
                val color = lerp(TextMuted, TabOrange, near)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics(mergeDescendants = true) {
                            role = Role.Tab
                            selected = i == selectedIndex
                            onClick(item.label) { select(item); true }
                        },
                ) {
                    // The glass is nearly clear, so over bright covers the icons and labels get a soft
                    // shade of their own (as the iPhone's do) instead of a darker bar.
                    Icon(
                        painter = painterResource(id = item.icon),
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier
                            .drawBehind { drawCircle(Brush.radialGradient(listOf(shade.copy(alpha = shade.alpha * 0.55f), Color.Transparent), radius = size.minDimension), radius = size.minDimension) }
                            .size(22.dp)
                            .kickOn(i == selectedIndex, enabled = i == selectedIndex),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(item.label, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(shade, Offset(0f, 1f), blurRadius = 10f)))
                }
            }
        }
    }
}
