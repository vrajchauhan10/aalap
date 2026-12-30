package com.music.aalap.ui.navigation

import com.music.aalap.ui.components.kickOn
import com.music.aalap.ui.components.pressSquish
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.music.aalap.ui.components.MiniPlayer
import com.music.aalap.ui.theme.AppBackground
import com.music.aalap.ui.theme.Hairline
import com.music.aalap.ui.theme.OnSaffron
import com.music.aalap.ui.theme.Saffron
import com.music.aalap.ui.theme.Surface
import com.music.aalap.ui.theme.glass
import com.music.aalap.ui.theme.frosted
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.navigationBars
import com.music.aalap.ui.theme.TextMuted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class NoRippleInteractionSource : MutableInteractionSource {

    override val interactions: Flow<Interaction> = emptyFlow()

    override suspend fun emit(interaction: Interaction) {}

    override fun tryEmit(interaction: Interaction) = true
}

@Composable
fun MainBottomNavigation(navController: NavHostController, bottomBarState: MutableState<Boolean>, bottomBarPlayerState : MutableState<Boolean>) {

    val navItems = listOf(
        Routes.Home,
        Routes.Search,
        Routes.Library
    )
    AnimatedVisibility(
        visible = bottomBarState.value,
        enter = slideInVertically(initialOffsetY = { it }),
        exit = slideOutVertically(targetOffsetY = { it }),
        content = {
            Box(
                contentAlignment = Alignment.BottomCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    // A soft fade under the bar so the gesture area isn't busy; light where the bar
                    // is real glass, or the blur would be painted over.
                    .background(Brush.verticalGradient(listOf(Color.Transparent, if (com.music.aalap.ui.theme.Frost.on) AppBackground.copy(alpha = 0.55f) else AppBackground)))
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {

                    AnimatedVisibility(
                        visible = bottomBarPlayerState.value,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it }),
                        content = {
                            MiniPlayer(navController)
                        }
                    )

                    val navStack by navController.currentBackStackEntryAsState()
                    // The player, queue and pages over the player are layers over the tab you came
                    // from: keep that tab lit (it went dark and grew back each time the player closed).
                    val route = navStack?.destination?.route
                    val lastTab = remember { arrayOfNulls<String>(1) }
                    if (route != null && route != Routes.Player.route && route != Routes.Queue.route && !route.startsWith(PlayerReturn.ROUTE)) lastTab[0] = route
                    val currentRoute = lastTab[0] ?: route
                    val barShape = RoundedCornerShape(32.dp)
                    // The bar sinks below the screen as the player grows out of the mini player
                    // (it showed over the player's buttons for the whole movement), and rises back
                    // as the player goes down. A move of its place only: nothing is rebuilt.
                    val sinkBy = with(androidx.compose.ui.platform.LocalDensity.current) {
                        androidx.compose.foundation.layout.WindowInsets.navigationBars.getBottom(this) + 24.dp.roundToPx()
                    }

                    // Aalap's floating tab bar: a rounded capsule above the gesture area,
                    // where the active tab grows into a saffron pill with its label.
                    Row(
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .layout { m, c ->
                                val p = m.measure(c)
                                layout(p.width, p.height) {
                                    val r = com.music.aalap.ui.navigation.SheetCover.rise
                                    p.placeRelativeWithLayer(0, ((p.height + sinkBy) * r).toInt()) { alpha = 1f - r * 0.7f }
                                }
                            }
                            .padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 10.dp)
                            .fillMaxWidth()
                            .height(62.dp)
                            // Frosted glass: the page scrolling under it is blurred (Android 12+).
                            // Older phones: nearly solid (~90%), as at the cards' 62% song titles
                            // showed through the tab labels (checked on the vivo).
                            .frosted(barShape, solidStrength = 1.45f),
                    ) {
                        navItems.forEach { item ->
                            NavTab(
                                item = item,
                                selected = currentRoute == item.route,
                                onClick = {
                                    if (item == Routes.Home && currentRoute == Routes.Home.route) {
                                        val now = System.currentTimeMillis()
                                        if (now - HomeTabEvents.lastHomeTap < 450) {
                                            HomeTabEvents.refresh.tryEmit(Unit)
                                            HomeTabEvents.lastHomeTap = 0L
                                        } else HomeTabEvents.lastHomeTap = now
                                        return@NavTab
                                    }
                                    // Search tapped while on Search (a double tap from anywhere):
                                    // straight into typing, as in YouTube Music.
                                    if (item == Routes.Search && currentRoute == Routes.Search.route) {
                                        SearchTabEvents.focus.value = true
                                        return@NavTab
                                    }
                                    navController.navigate(item.route) {
                                        navController.graph.startDestinationRoute?.let {
                                            popUpTo(item.route)
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    )
}

/** Double-tapping Home while on Home: jump to the top and refresh the page. */
/** Tapping Search while on Search: the search box gets the cursor and the keyboard opens. */
object SearchTabEvents {
    val focus = kotlinx.coroutines.flow.MutableStateFlow(false)
}

object HomeTabEvents {
    val refresh = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal var lastHomeTap = 0L
}

@Composable
private fun NavTab(item: Routes, selected: Boolean, onClick: () -> Unit) {
    val pill by animateColorAsState(if (selected) Saffron else Color.Transparent, label = "tabPill")
    val content by animateColorAsState(if (selected) OnSaffron else TextMuted, label = "tabContent")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .pressSquish(0.9f)
            .clip(RoundedCornerShape(24.dp))
            .background(pill)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .animateContentSize(),
    ) {
        // Chosen: the icon pops in with a small spring and a tilt that straightens.
        Icon(
            painter = painterResource(id = item.icon),
            contentDescription = item.label,
            tint = content,
            modifier = Modifier.size(22.dp).kickOn(selected, enabled = selected),
        )
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn() + expandHorizontally(),
            exit = fadeOut() + shrinkHorizontally(),
        ) {
            Row {
                Spacer(Modifier.width(8.dp))
                Text(item.label, color = content, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
