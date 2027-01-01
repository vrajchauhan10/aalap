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
import androidx.compose.ui.draw.drawWithCache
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
                    // Liquid Glass phones (12+): nothing behind the bars, so the page stays visible
                    // round and through them. Older phones: a fade so the gesture area isn't busy.
                    .then(if (com.music.aalap.ui.theme.LiquidGlass.blur) Modifier else Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, AppBackground))))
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
                    // The bar sinks below the screen as the player grows out of the mini player
                    // (it showed over the player's buttons for the whole movement), and rises back
                    // as the player goes down. A move of its place only: nothing is rebuilt.
                    val sinkBy = with(androidx.compose.ui.platform.LocalDensity.current) {
                        androidx.compose.foundation.layout.WindowInsets.navigationBars.getBottom(this) + 24.dp.roundToPx()
                    }
                    val selectedIndex = navItems.indexOfFirst { it.route == currentRoute }
                    LiquidTabBar(
                        items = navItems,
                        selectedIndex = selectedIndex,
                        modifier = Modifier.layout { m, c ->
                            val p = m.measure(c)
                            layout(p.width, p.height) {
                                val r = com.music.aalap.ui.navigation.SheetCover.rise
                                p.placeRelativeWithLayer(0, ((p.height + sinkBy) * r).toInt()) { alpha = 1f - r * 0.7f }
                            }
                        },
                        onSelect = { item ->
                            if (item == Routes.Home && currentRoute == Routes.Home.route) {
                                val now = System.currentTimeMillis()
                                if (now - HomeTabEvents.lastHomeTap < 450) {
                                    HomeTabEvents.refresh.tryEmit(Unit)
                                    HomeTabEvents.lastHomeTap = 0L
                                } else HomeTabEvents.lastHomeTap = now
                                return@LiquidTabBar
                            }
                            // Search tapped while on Search (a double tap from anywhere):
                            // straight into typing, as in YouTube Music.
                            if (item == Routes.Search && currentRoute == Routes.Search.route) {
                                SearchTabEvents.focus.value = true
                                return@LiquidTabBar
                            }
                            if (item.route == currentRoute) return@LiquidTabBar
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

