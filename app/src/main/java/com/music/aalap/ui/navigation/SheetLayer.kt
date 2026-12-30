package com.music.aalap.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch

/**
 * Closes the sheet the player or queue is in, sliding it down into the mini player.
 * Outside a sheet it falls back to going back.
 */
val LocalCloseSheet = compositionLocalOf<(() -> Unit)?> { null }

private val SheetEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * True while the player or queue is fully open. Compose 1.6 sizes this dialog window to the
 * screen minus the system bars (`DialogLayout` measures with screenHeightDp and calls
 * `setLayout`), so the bottom ~48 dp shows the page underneath. While a sheet is open the page
 * is covered with the player's own bottom colour, so that gap reads as part of the player.
 */
object SheetCover {
    /** How many sheets are fully open: the queue opens over the player, and closing it must
     *  not uncover the page under the player (it peeked out below it). */
    val open = androidx.compose.runtime.mutableIntStateOf(0)
    val shown = androidx.compose.runtime.derivedStateOf { open.intValue > 0 }
    /** The colour at the bottom of the open sheet: the player's by default, the queue's while it's open. */
    val color = androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.Color?>(null)
    /** How far each open sheet is up (0 down … 1 fully open); the tab bar sinks out of sight by
     *  the largest, in step with the player rising, and comes back as it goes down. */
    val rising = androidx.compose.runtime.mutableStateMapOf<Any, Float>()
    /** Read only while placing the tab bar, so the movement re-places it without rebuilding it. */
    val rise: Float get() = rising.values.maxOrNull() ?: 0f
    /** Where the mini player is on the screen (null when it isn't showing): the player grows out of it. */
    @Volatile var miniOnScreen: androidx.compose.ui.geometry.Rect? = null
}

/**
 * The player and queue open as a layer over the page you were on, which stays alive
 * underneath. Closing (back, the down arrow, or pulling down) only slides this layer
 * away, so the page beneath is already there: no rebuild, no pause.
 */
@Composable
fun SheetLayer(onClosed: () -> Unit, growFromMini: Boolean = false, content: @Composable () -> Unit) {
    // This layer is its own window over the app, so "Share to your story" opens from here when
    // it's the top layer (from the app's root it opened underneath the player, out of sight).
    com.music.aalap.ui.share.StoryShareHost(layer = true)
    // The mini player's box when this opened: the player grows out of it and shrinks back into it.
    val from = remember { if (growFromMini) SheetCover.miniOnScreen else null }
    val origin = remember { FloatArray(2) }
    val view = LocalView.current
    // A see-through, full-screen window with no dimming and no system animation:
    // the motion is all drawn here.
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.let { w ->
            w.setDimAmount(0f)
            w.setWindowAnimations(0)
            // Drawn under the status bar too, so hiding it below leaves no strip behind.
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            w.statusBarColor = android.graphics.Color.TRANSPARENT
            w.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
            if (android.os.Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            // A dialog window is kept clear of the status and gesture bars by default (measured
            // on the S24 FE: 2205 of 2340 px, a dark band above the player and the page peeking
            // out below). Let it cover the whole screen; the player pads itself for the bars.
            if (android.os.Build.VERSION.SDK_INT >= 30) w.attributes = w.attributes.apply {
                fitInsetsTypes = 0
                gravity = android.view.Gravity.TOP
            }
        }
    }
    val height = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    // 0 = fully open, 1 = down in the mini player.
    val down = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val closing = remember { booleanArrayOf(false) }
    // Counted once while this sheet is fully open; uncounted when it starts closing or goes away.
    val counted = remember { booleanArrayOf(false) }
    val uncount = { if (counted[0]) { counted[0] = false; SheetCover.open.intValue = (SheetCover.open.intValue - 1).coerceAtLeast(0) } }
    LaunchedEffect(Unit) {
        down.animateTo(0f, tween(if (from != null) 420 else 380, easing = SheetEasing))
        if (!closing[0] && !counted[0]) { counted[0] = true; SheetCover.open.intValue += 1 }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { uncount(); SheetCover.rising.remove(down) } }
    // Only during the ~0.4 s movement (it stops once the sheet settles).
    LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { 1f - down.value }.collect { SheetCover.rising[down] = it } }
    // Light status-bar icons over the player (dark artwork and video); once it's away, the
    // page's own: this window stays on top, and its light icons put a grey band over the
    // cream page on the light theme.
    // Closing brings the clock bar back at once, while the player still covers the page: the page
    // moves down by the bar's height when it returns, and it used to do that in view.
    val leaving = remember { androidx.compose.runtime.mutableStateOf(false) }
    val open by androidx.compose.runtime.remember { androidx.compose.runtime.derivedStateOf { down.value < 0.5f && !leaving.value } }
    val lightPage = com.music.aalap.ui.theme.AalapPalette.isLight
    LaunchedEffect(open, lightPage) {
        (view.parent as? DialogWindowProvider)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !open && lightPage
                isAppearanceLightNavigationBars = !open && lightPage
                // Full screen while the player or queue is up: no clock and notification icons
                // over the artwork. A swipe down from the top shows them for a moment.
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (open) hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
                else show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
            }
        }
    }
    val close: () -> Unit = {
        if (!closing[0]) {
            closing[0] = true
            leaving.value = true
            uncount() // the page shows again as the sheet slides down (unless another sheet is under it)
            scope.launch {
                down.animateTo(1f, tween(if (from != null) 360 else 300, easing = SheetEasing))
                onClosed()
            }
        }
    }
    BackHandler(onBack = close)
    val miniCorner = with(LocalDensity.current) { 22.dp.toPx() }
    CompositionLocalProvider(LocalCloseSheet provides close) {
        if (from != null) Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { val at = IntArray(2).also { view.getLocationOnScreen(it) }; origin[0] = at[0].toFloat(); origin[1] = at[1].toFloat() }
                // Container transform: the box goes from the mini player's place, size and rounded
                // corners to the full screen; the player fades in inside it as it grows. Only the
                // layer moves (no re-layout), for the ~400 ms it takes.
                .graphicsLayer {
                    val d = down.value
                    val w = lerp(size.width, from.width, d)
                    val h = lerp(size.height, from.height, d)
                    val s = (w / size.width).coerceAtLeast(0.01f)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = s; scaleY = s
                    translationX = lerp(0f, from.left - origin[0], d)
                    translationY = lerp(0f, from.top - origin[1], d)
                    val clipH = h / s
                    val r = miniCorner * d / s
                    shape = object : androidx.compose.ui.graphics.Shape {
                        override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
                            androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, clipH, androidx.compose.ui.geometry.CornerRadius(r)))
                    }
                    clip = true
                },
        ) {
            // The box itself, in the cover's colour, shows first; the player fades in over it.
            Box(Modifier.matchParentSize().drawBehind {
                val d = down.value
                val c = androidx.compose.ui.graphics.lerp(com.music.aalap.ui.theme.ImmersiveBackground, com.music.aalap.ui.theme.BackdropTint.color.value, 0.45f)
                drawRect(c.copy(alpha = ((1f - d) / 0.12f).coerceIn(0f, 1f)))
            })
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = ((0.85f - down.value) / 0.6f).coerceIn(0f, 1f) }) { content() }
        } else Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val d = down.value
                    translationY = d * height * 0.55f
                    val s = 1f - 0.14f * d
                    scaleX = s; scaleY = s
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    alpha = (1f - d * 1.4f).coerceIn(0f, 1f)
                },
        ) { content() }
        // Liking in the player: the petals fall over this layer (the app's own shower
        // is underneath it).
        com.music.aalap.ui.components.PetalShower()
    }
}

/**
 * A page laid over the player (artist, album, sound opened from it): it glides in from the
 * right like any page, and back (or pulling down) slides it off to the right, showing the
 * player that stayed open underneath.
 */
@Composable
fun PageLayer(onClosed: () -> Unit, content: @Composable () -> Unit) {
    val view = LocalView.current
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.let { w ->
            w.setDimAmount(0f)
            w.setWindowAnimations(0)
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            w.statusBarColor = android.graphics.Color.TRANSPARENT
            w.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
            if (android.os.Build.VERSION.SDK_INT >= 30) w.attributes = w.attributes.apply {
                fitInsetsTypes = 0
                gravity = android.view.Gravity.TOP
            }
        }
    }
    val width = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    // 0 = in place, 1 = off to the right.
    val away = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val closing = remember { booleanArrayOf(false) }
    LaunchedEffect(Unit) { away.animateTo(0f, tween(340, easing = SheetEasing)) }
    val close: () -> Unit = {
        if (!closing[0]) {
            closing[0] = true
            scope.launch {
                away.animateTo(1f, tween(300, easing = SheetEasing))
                onClosed()
            }
        }
    }
    BackHandler(onBack = close)
    CompositionLocalProvider(LocalCloseSheet provides close) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = away.value * width
                    shadowElevation = 24f
                }
                .background(com.music.aalap.ui.theme.AppBackground),
        ) { content() }
    }
}

