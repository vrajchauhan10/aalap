package com.music.aalap.ui.screens

import com.music.aalap.ui.theme.aalapBackdrop
import com.music.aalap.ui.theme.glass
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.Edit
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.music.aalap.data.preferences.CROSSFADE_MAX_MS
import com.music.aalap.data.preferences.StreamQuality
import com.music.aalap.data.preferences.getCellularQuality
import com.music.aalap.data.preferences.getCrossfadeMs
import com.music.aalap.data.preferences.setCrossfadeMs
import com.music.aalap.data.preferences.getDownloadQuality
import com.music.aalap.data.preferences.getLyricTranslateLang
import com.music.aalap.data.preferences.isVideoFallbackEnabled
import com.music.aalap.data.preferences.getWifiQuality
import com.music.aalap.data.preferences.setCellularQuality
import com.music.aalap.data.preferences.setDownloadQuality
import com.music.aalap.data.preferences.setLyricTranslateLang
import com.music.aalap.data.preferences.setVideoFallbackEnabled
import com.music.aalap.data.preferences.setWifiQuality
import com.music.aalap.data.preferences.MusicSource
import com.music.aalap.data.preferences.getPrimaryMusicSource
import com.music.aalap.data.preferences.isYoutubeLoggedIn
import com.music.aalap.data.preferences.setPrimaryMusicSource
import com.music.aalap.ui.theme.AppBackground
import com.music.aalap.ui.theme.AppPalette
import java.util.Locale

private val translateLanguages by lazy {
    Locale.getISOLanguages()
        .map { it to Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()) }
        .filter { it.second.isNotBlank() }
        .sortedBy { it.second }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(navController: NavController) {
    val context = LocalContext.current

    Scaffold(
        // The glowing page (in the playing song's colour) behind see-through glass cards.
        modifier = Modifier.aalapBackdrop(),
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("Profile", color = com.music.aalap.ui.theme.TextPrimary, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = com.music.aalap.ui.theme.TextPrimary,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .size(26.dp)
                            .clickable { navController.popBackStack() }
                    )
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            ProfileHeader(navController)
            // What people come here for, up top: Blend, Wrapped, history, sharing.
            ProfileQuickTiles(navController)
            AppUpdateRow()
            ConnectedServicesSection(navController)
            YourTasteSection()
            PickScoreSection()

            BatteryTip()
            Spacer(Modifier.height(8.dp))
            // Every setting lives on its own page, so Profile stays about you.
            NavRow("Settings", "Playback, downloads, recommendations, sound, voice, lyrics, appearance") {
                navController.navigate(com.music.aalap.ui.navigation.Routes.AppSettings.route)
            }
            NavRow("Is everything working?", "Check music sources, sign-in, storage and background playback") {
                navController.navigate(com.music.aalap.ui.navigation.Routes.SelfCheck.route)
            }
            Text(
                "Aalap ${com.music.aalap.BuildConfig.VERSION_NAME}",
                color = com.music.aalap.ui.theme.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            // Clears the floating mini player + tab bar so Log out can scroll fully into view.
            Spacer(Modifier.height(com.music.aalap.ui.components.BottomClearance))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSettingsScreen(navController: NavController) {
    val context = LocalContext.current

    var wifiQ by remember { mutableStateOf(getWifiQuality(context)) }
    var cellQ by remember { mutableStateOf(getCellularQuality(context)) }
    var dlQ by remember { mutableStateOf(getDownloadQuality(context)) }
    var crossfadeMs by remember { mutableStateOf(getCrossfadeMs(context).toFloat()) }
    var videoFallback by remember { mutableStateOf(isVideoFallbackEnabled(context)) }
    var selectedLanguage by remember { mutableStateOf(getLyricTranslateLang(context)) }
    var languageQuery by remember { mutableStateOf("") }
    val youtubeConnected = isYoutubeLoggedIn(context)
    var primarySource by remember {
        mutableStateOf(getPrimaryMusicSource(context) ?: MusicSource.YOUTUBE_MUSIC)
    }

    Scaffold(
        // The glowing page (in the playing song's colour) behind see-through glass cards.
        modifier = Modifier.aalapBackdrop(),
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("Settings", color = com.music.aalap.ui.theme.TextPrimary, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = com.music.aalap.ui.theme.TextPrimary,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .size(26.dp)
                            .clickable { navController.popBackStack() }
                    )
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
            )
        }
    ) { padding ->
        val settingsScroll = rememberScrollState()
        var settingsQuery by remember { mutableStateOf("") }
        var jumpTo by remember { mutableStateOf<SettingEntry?>(null) }
        val anchors = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
        // Jump to the picked setting's section once the full page is back on screen.
        androidx.compose.runtime.LaunchedEffect(jumpTo) {
            val e = jumpTo ?: return@LaunchedEffect
            if (e.section == "Advanced") SettingsAdvanced.open.value = true
            kotlinx.coroutines.delay(120)
            anchors[e.section]?.let { settingsScroll.animateScrollTo((it - 24).coerceAtLeast(0)) }
            jumpTo = null
        }
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        SettingsSearchField(settingsQuery) { settingsQuery = it }
        if (settingsQuery.isNotBlank()) {
            SettingsSearchResults(settingsQuery) { e -> settingsQuery = ""; jumpTo = e }
        } else
        androidx.compose.runtime.CompositionLocalProvider(LocalSettingAnchors provides anchors) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(settingsScroll)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            SectionTitle("Playback")
            var fastLoading by remember { mutableStateOf(com.music.aalap.data.preferences.isFastLoading(context)) }
            SettingsSwitchRow(
                title = "Fast loading",
                subtitle = "Start songs sooner, load well ahead and prepare the next two. Uses more data when you skip a lot.",
                checked = fastLoading,
            ) { fastLoading = it; com.music.aalap.data.preferences.setFastLoading(context, it) }
            BackgroundPlaybackRow()
            CrashReportRow()
            SubTitle("Song videos")
            var songVideos by remember { mutableStateOf(com.music.aalap.data.preferences.getSongVideos(context)) }
            com.music.aalap.data.preferences.SongVideos.entries.forEach { mode ->
                SourceSettingRow(title = mode.label, subtitle = mode.subtitle, selected = songVideos == mode) {
                    songVideos = mode
                    com.music.aalap.data.preferences.setSongVideos(context, mode)
                }
            }

            SectionTitle("Voice")
            com.music.aalap.ui.components.HeyAalapSetting()
            com.music.aalap.ui.components.AskKeysSetting()

            SectionTitle("Recommendations")
            com.music.aalap.ui.components.RecommendationSettings()

            SectionTitle("Home")
            com.music.aalap.ui.components.HomeSectionsSetting()

            SectionTitle("Sound and your music")
            NavRow("Sound and equalizer", "Presets, bass boost, normalize volume, playback speed") {
                navController.navigate(com.music.aalap.ui.navigation.Routes.Sound.route)
            }
            NavRow("Your artists", "Follow artists, with suggestions from what you play") {
                navController.navigate(com.music.aalap.ui.navigation.Routes.ArtistPicker.route)
            }

            SectionTitle("Backup")
            if (com.music.aalap.data.cloud.CloudLibrary.available) GoogleLibraryRow()
            BackupRows()

            SectionTitle("Notifications")
            var notifButtons by remember { mutableStateOf(com.music.aalap.data.preferences.isNotificationExtraButtons(context)) }
            SettingsSwitchRow(
                title = "Like and shuffle in notification",
                subtitle = "Extra buttons next to previous / play / next",
                checked = notifButtons,
            ) {
                notifButtons = it
                com.music.aalap.data.preferences.setNotificationExtraButtons(context, it)
                com.music.aalap.ui.notification.PlaybackService.refreshNotificationButtons?.invoke()
            }
            NavRow("Notification settings", "Allow notifications, lock screen and sound options") {
                val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                runCatching { context.startActivity(intent) }
            }

            SectionTitle("Offline")
            val offline = com.music.aalap.data.preferences.OfflineState
            SettingsSwitchRow(
                title = "Offline mode",
                subtitle = "Only play downloads, no data used",
                checked = offline.manual,
            ) { offline.setManual(context, it) }
            SettingsSwitchRow(
                title = "Auto-download Liked Songs",
                subtitle = "On Wi-Fi only, in your download quality",
                checked = offline.autoDownloadLiked,
            ) { offline.setAutoDownloadLiked(context, it) }
            SettingsSwitchRow(
                title = "Go offline automatically",
                subtitle = "When there's no internet",
                checked = offline.autoWhenNoInternet,
            ) { offline.setAutoWhenNoInternet(context, it) }
            OfflineStorageCard()

            SectionTitle("Audio quality")
            QualityPicker(
                title = "Streaming over Wi-Fi",
                selected = wifiQ,
            ) { wifiQ = it; setWifiQuality(context, it) }

            QualityPicker(
                title = "Streaming over cellular",
                selected = cellQ,
            ) { cellQ = it; setCellularQuality(context, it) }

            QualityPicker(
                title = "Download quality",
                selected = dlQ,
            ) { dlQ = it; setDownloadQuality(context, it) }
            var wifiOnly by remember { mutableStateOf(com.music.aalap.di.Downloads.wifiOnly(context)) }
            SettingsSwitchRow(
                title = "Download on Wi-Fi only",
                subtitle = "Saves your mobile data; downloads wait until you're on Wi-Fi",
                checked = wifiOnly,
            ) { wifiOnly = it; com.music.aalap.di.Downloads.setWifiOnly(context, it) }
            var askQuality by remember { mutableStateOf(com.music.aalap.ui.components.shouldAskDownloadQuality(context)) }
            SettingsSwitchRow(
                title = "Ask before downloading",
                subtitle = "Choose the quality and see the size each time",
                checked = askQuality,
            ) { askQuality = it; com.music.aalap.ui.components.setAskDownloadQuality(context, it) }

            // Lossless FLAC comes from the Tidal community backend (no login). Falls back
            // to best-quality YouTube on a miss.
            if (com.music.aalap.data.preferences.LOSSLESS_OFFERED) Text(
                "Lossless uses free community FLAC servers; if a song isn't there, Aalap plays High quality instead.",
                color = com.music.aalap.ui.theme.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
            )

            Spacer(Modifier.height(12.dp))
            SectionTitle("Lyrics")
            val languageMatches = remember(languageQuery) {
                val query = languageQuery.trim()
                if (query.isBlank()) {
                    emptyList()
                } else {
                    translateLanguages.filter { (code, name) ->
                        code.contains(query, true) || name.contains(query, true)
                    }.sortedWith(
                        compareByDescending<Pair<String, String>> {
                            it.first.equals(query, true) || it.second.equals(query, true)
                        }.thenBy { it.second }
                    ).take(8)
                }
            }
            OutlinedTextField(
                value = languageQuery,
                onValueChange = {
                    languageQuery = it
                    if (it.isBlank()) {
                        selectedLanguage = ""
                        setLyricTranslateLang(context, "")
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                singleLine = true,
                label = { Text("Translate lyrics to", color = com.music.aalap.ui.theme.TextMuted) },
                placeholder = { Text("Search languages", color = Color(0xFF72728A)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = com.music.aalap.ui.theme.TextPrimary,
                    unfocusedTextColor = com.music.aalap.ui.theme.TextPrimary,
                    cursorColor = AppPalette,
                    focusedBorderColor = AppPalette,
                    unfocusedBorderColor = Color(0xFF3A3A46),
                    focusedLabelColor = AppPalette,
                    unfocusedLabelColor = com.music.aalap.ui.theme.TextMuted,
                    focusedContainerColor = AppBackground,
                    unfocusedContainerColor = AppBackground,
                ),
            )
            languageMatches.forEach { (code, name) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glass(RoundedCornerShape(8.dp))
                        .clickable {
                            selectedLanguage = code
                            setLyricTranslateLang(context, code)
                            languageQuery = ""
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(code, color = AppPalette, fontSize = 13.sp)
                }
            }
            Text(
                text = if (selectedLanguage.isBlank()) {
                    "Using phone language"
                } else {
                    "Selected: ${translateLanguages.firstOrNull { it.first == selectedLanguage }?.second ?: selectedLanguage} ($selectedLanguage)"
                },
                color = com.music.aalap.ui.theme.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )

            Spacer(Modifier.height(12.dp))
            SectionTitle("Crossfade")
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Crossfade", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    if (crossfadeMs <= 0f) "Off" else "${(crossfadeMs / 1000f).let { String.format("%.0f", it) }}s",
                    color = if (crossfadeMs <= 0f) com.music.aalap.ui.theme.TextMuted else AppPalette,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                "Blend the end of a song into the start of the next",
                color = com.music.aalap.ui.theme.TextMuted,
                fontSize = 13.sp,
            )
            Slider(
                value = crossfadeMs,
                onValueChange = { crossfadeMs = it },
                onValueChangeFinished = { setCrossfadeMs(context, crossfadeMs.toInt()) },
                valueRange = 0f..CROSSFADE_MAX_MS.toFloat(),
                steps = (CROSSFADE_MAX_MS / 1000) - 1, // 1-second stops
                colors = SliderDefaults.colors(
                    thumbColor = AppPalette,
                    activeTrackColor = AppPalette,
                    inactiveTrackColor = com.music.aalap.ui.theme.SurfaceHigh,
                ),
            )
            SectionTitle("Appearance")
            // Applies instantly: ThemeState drives the Aalap palette app-wide.
            com.music.aalap.data.preferences.ThemeMode.entries.forEach { mode ->
                SourceSettingRow(
                    title = mode.label,
                    subtitle = when (mode) {
                        com.music.aalap.data.preferences.ThemeMode.SYSTEM -> "Match your phone's dark mode"
                        com.music.aalap.data.preferences.ThemeMode.LIGHT -> "Warm cream background"
                        com.music.aalap.data.preferences.ThemeMode.DARK -> "Deep indigo background"
                    },
                    selected = com.music.aalap.ui.theme.ThemeState.mode == mode,
                ) { com.music.aalap.ui.theme.ThemeState.set(context, mode) }
            }

            Spacer(Modifier.height(12.dp))
            // Power-user options, folded away so the page stays about everyday choices.
            var showAdvanced by SettingsAdvanced.open
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .then(LocalSettingAnchors.current?.let { a -> Modifier.onGloballyPositioned { a["Advanced"] = it.positionInParent().y.toInt() } } ?: Modifier)
                    .padding(top = 16.dp, bottom = 4.dp),
            ) {
                Text("Advanced", color = AppPalette, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(if (showAdvanced) "Hide" else "Show", color = com.music.aalap.ui.theme.TextMuted, fontSize = 13.sp)
            }
            androidx.compose.animation.AnimatedVisibility(visible = showAdvanced) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    SubTitle("Song matching")
                    SettingsSwitchRow(
                        title = "Allow video fallback",
                        subtitle = "Use regular YouTube videos only after Music song results fail",
                        checked = videoFallback,
                    ) {
                        videoFallback = it
                        setVideoFallbackEnabled(context, it)
                    }

                    Spacer(Modifier.height(12.dp))
                    SubTitle("Soulseek (experimental)")
                    var soulseekOn by remember { mutableStateOf(com.music.aalap.data.preferences.isSoulseekEnabled(context)) }
                    SettingsSwitchRow(
                        title = "Soulseek lossless fallback",
                        subtitle = "When the FLAC servers miss, fetch FLACs from Soulseek (peer-to-peer). Uses data and shows your IP to peers.",
                        checked = soulseekOn,
                    ) {
                        soulseekOn = it
                        com.music.aalap.data.preferences.setSoulseekEnabled(context, it)
                        // Off: leave the network now and close the listening port.
                        if (!it) Thread { com.music.aalap.soulseek.SoulseekClient.disconnect() }.start()
                    }

                }
            }

            Spacer(Modifier.height(28.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0xFFE57373).copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .clickable {
                        com.music.aalap.data.api.AccountActions.logOut(context)
                        navController.navigate(com.music.aalap.ui.navigation.Routes.Login.route) {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                    .padding(vertical = 14.dp),
            ) {
                Text("Log out", color = Color(0xFFE57373), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(
                "Aalap ${com.music.aalap.BuildConfig.VERSION_NAME}",
                color = com.music.aalap.ui.theme.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            // The maker's mark in the corner, under the version.
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(top = 6.dp, end = 4.dp), contentAlignment = Alignment.CenterEnd) {
                com.music.aalap.ui.components.Signature()
            }
            // Clears the floating mini player + tab bar so Log out can scroll fully into view.
            Spacer(Modifier.height(com.music.aalap.ui.components.BottomClearance))
        }
        }
        }
    }
}

/** Profile's quick tiles: Blend, Wrapped, listening history and sharing Aalap. */
@Composable
private fun ProfileQuickTiles(navController: NavController) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    @Composable
    fun Tile(title: String, subtitle: String, icon: androidx.compose.ui.graphics.painter.Painter, modifier: Modifier, onClick: () -> Unit) {
        Column(
            modifier.glass(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(14.dp),
        ) {
            Icon(icon, contentDescription = null, tint = AppPalette, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, maxLines = 1)
        }
    }
    Column(Modifier.padding(top = 14.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            Tile("Blend", "Mix tastes with a friend", androidx.compose.ui.res.painterResource(com.music.aalap.R.drawable.ic_blend), Modifier.weight(1f)) {
                com.music.aalap.ui.components.BlendUi.open()
            }
            Tile("Wrapped", "Your week and month in music", androidx.compose.ui.graphics.vector.rememberVectorPainter(androidx.compose.material.icons.Icons.Default.Star), Modifier.weight(1f)) {
                navController.navigate(com.music.aalap.ui.navigation.Routes.Wrapped.route)
            }
        }
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            Tile("History", "Everything you played", androidx.compose.ui.graphics.vector.rememberVectorPainter(androidx.compose.material.icons.Icons.Default.DateRange), Modifier.weight(1f)) {
                navController.navigate(com.music.aalap.ui.navigation.Routes.History.route)
            }
            Tile("Share Aalap", "Send the app to friends", androidx.compose.ui.graphics.vector.rememberVectorPainter(androidx.compose.material.icons.Icons.Default.Share), Modifier.weight(1f)) {
                com.music.aalap.ui.share.ShareApp.start(context)
            }
        }
    }
}

@Composable
private fun SourceSettingRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .background(if (selected) com.music.aalap.ui.theme.Surface else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
        }
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = "Selected", tint = AppPalette, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * Shown only while Android may stop Aalap in the background (battery optimisation, or the
 * phone's own "restricted" setting): music then stops after a while with the screen off on
 * some phones (ColorOS, Samsung, Xiaomi...). It opens Aalap's page in the phone's settings,
 * where each maker keeps its own "allow background activity" switch. Re-checked on return.
 */
@Composable
private fun BackgroundPlaybackRow() {
    val context = LocalContext.current
    fun restricted(): Boolean {
        val power = context.getSystemService(android.os.PowerManager::class.java)
        val optimised = power?.isIgnoringBatteryOptimizations(context.packageName) == false
        val userRestricted = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
            context.getSystemService(android.app.ActivityManager::class.java)?.isBackgroundRestricted == true
        return optimised || userRestricted
    }
    var show by remember { mutableStateOf(restricted()) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) show = restricted() }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    if (!show) return
    NavRow(
        "Keep music playing in the background",
        "Your phone may pause Aalap to save battery. Open Aalap's settings → Battery and allow background use (\"Unrestricted\" or \"Allow background activity\").",
    ) {
        runCatching {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.fromParts("package", context.packageName, null))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Likes and playlists saved with a Google sign-in: sign in, or who is signed in and how it's going. */
@Composable
private fun GoogleLibraryRow() {
    val context = LocalContext.current
    val cloud = com.music.aalap.data.cloud.CloudLibrary
    val state by cloud.state.collectAsState()
    var on by remember { mutableStateOf(cloud.signedIn(context)) }
    if (!on || state == com.music.aalap.data.cloud.CloudLibrary.State.SIGN_IN_AGAIN) {
        com.music.aalap.ui.components.GoogleButton(Modifier.padding(vertical = 8.dp)) { on = true }
        Text(
            if (on) "Google needs you to sign in again to keep saving."
            else "Saves your likes and Aalap playlists to your Google account, so they come back on a new phone",
            color = com.music.aalap.ui.theme.TextMuted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp),
        )
    } else NavRow(
        "Saved to ${cloud.email(context)}",
        when (state) {
            com.music.aalap.data.cloud.CloudLibrary.State.SYNCING -> "Saving your likes and playlists…"
            com.music.aalap.data.cloud.CloudLibrary.State.OFFLINE -> "Couldn't save just now. It tries again when Aalap opens."
            else -> "Likes and Aalap playlists are saved. Tap to stop saving on this phone (nothing is deleted)."
        },
    ) { cloud.signOut(context); on = false }
}

/**
 * Back up the library to a file the user picks, or put one back (after a confirmation that
 * says what's in it). Sign-ins and downloads aren't part of it.
 */
@Composable
private fun BackupRows() {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<org.json.JSONObject?>(null) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        status = "Backing up…"
        scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.music.aalap.data.local.Backup.write(context, uri) }.isSuccess
            }
            status = if (ok) "Backed up." else "Couldn't save the backup there. Try another place."
        }
    }
    val open = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val json = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.music.aalap.data.local.Backup.read(context, uri) }
            if (json == null) status = "That file isn't an Aalap backup." else pending = json
        }
    }
    NavRow("Back up your library", "Likes, playlists, history, taste and sound settings, to a file you choose (not sign-ins or downloads)") {
        save.launch("Aalap backup ${java.time.LocalDate.now()}.json")
    }
    NavRow("Restore from a backup", "Puts a backup's library back on this phone") {
        open.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
    }
    status?.let { Text(it, color = com.music.aalap.ui.theme.TextMuted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
    pending?.let { json ->
        val info = com.music.aalap.data.local.Backup.summary(json)
        val made = java.time.Instant.ofEpochMilli(info.madeAt).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm"))
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Restore this backup?") },
            text = {
                Text(
                    "Made $made" + (if (info.appVersion.isNotBlank()) " with Aalap ${info.appVersion}" else "") +
                        ", with ${info.plays} plays. Your likes, playlists, history and settings on this phone are replaced by the backup's; " +
                        "what Aalap learned about your taste is added to.",
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pending = null
                    status = "Restoring…"
                    scope.launch {
                        val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { com.music.aalap.data.local.Backup.restore(context, json) }.isSuccess
                        }
                        status = if (ok) "Restored." else "Couldn't restore that backup."
                    }
                }) { Text("Restore") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

/**
 * "Aalap 7.9.0 · Up to date" or "Update available", from the latest GitHub release. Checked
 * when Profile opens (the answer is kept for 6 hours); tap to check again or to download.
 */
@Composable
private fun AppUpdateRow() {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val state by com.music.aalap.AppUpdate.state.collectAsState()
    val install by com.music.aalap.AppUpdate.install.collectAsState()
    LaunchedEffect(Unit) { com.music.aalap.AppUpdate.check(context) }
    val current = com.music.aalap.AppUpdate.current()
    val available = state as? com.music.aalap.AppUpdate.State.Available
    var offer by remember { mutableStateOf<com.music.aalap.AppUpdate.Release?>(null) }
    // Came from the "is available" notification or Home's chip: ask straight away.
    val asked by com.music.aalap.AppUpdate.openRequest.collectAsState()
    LaunchedEffect(asked, state) {
        if (!asked) return@LaunchedEffect
        when (val s = state) {
            is com.music.aalap.AppUpdate.State.Available -> { offer = s.release; com.music.aalap.AppUpdate.openRequest.value = false }
            null, com.music.aalap.AppUpdate.State.Checking -> Unit
            else -> com.music.aalap.AppUpdate.openRequest.value = false
        }
    }
    offer?.let { r -> com.music.aalap.ui.components.UpdateDialog(r) { offer = null } }
    val (title, subtitle) = when (val s = state) {
        is com.music.aalap.AppUpdate.State.Available -> "Update available: Aalap ${s.release.version}" to when (val i = install) {
            is com.music.aalap.AppUpdate.Install.Downloading -> "Downloading… ${i.percent}%"
            com.music.aalap.AppUpdate.Install.Verifying -> "Checking it's a genuine Aalap…"
            com.music.aalap.AppUpdate.Install.NeedsPermission -> "Allow Aalap to install updates, then come back and tap again."
            is com.music.aalap.AppUpdate.Install.Failed -> i.why
            null -> "You have $current. Tap to update; your library, likes and settings stay."
        }
        is com.music.aalap.AppUpdate.State.UpToDate -> "Aalap $current · Up to date" to "No newer version yet. Tap to check again."
        com.music.aalap.AppUpdate.State.Checking -> "Aalap $current" to "Checking for updates…"
        else -> "Aalap $current" to "Couldn't check for updates. Tap to try again."
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .glass(RoundedCornerShape(14.dp))
            .background(if (available != null) com.music.aalap.ui.theme.Saffron.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent)
            .clickable {
                if (available != null) {
                    // Already downloading: the row shows the progress, no second prompt.
                    if (install !is com.music.aalap.AppUpdate.Install.Downloading && install != com.music.aalap.AppUpdate.Install.Verifying) offer = available.release
                }
                else scope.launch {
                    // A tap always answers: "up to date", or "X is available" with Update now.
                    com.music.aalap.AppUpdate.check(context, force = true)
                    when (val s = com.music.aalap.AppUpdate.state.value) {
                        is com.music.aalap.AppUpdate.State.Available -> offer = s.release
                        is com.music.aalap.AppUpdate.State.UpToDate ->
                            android.widget.Toast.makeText(context, "You're up to date. Aalap $current is the latest version.", android.widget.Toast.LENGTH_SHORT).show()
                        else ->
                            android.widget.Toast.makeText(context, "Couldn't check for updates. Check the connection and try again.", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (available != null) com.music.aalap.ui.theme.Saffron else com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
        }
        val working = install is com.music.aalap.AppUpdate.Install.Downloading || install == com.music.aalap.AppUpdate.Install.Verifying
        if (state == com.music.aalap.AppUpdate.State.Checking || (available != null && working)) {
            androidx.compose.material3.CircularProgressIndicator(color = com.music.aalap.ui.theme.Saffron, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else if (available != null) {
            Text("Update", color = com.music.aalap.ui.theme.Saffron, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Shown when Aalap has saved problem reports: share them all as one file, or delete them. */
@Composable
private fun CrashReportRow() {
    val context = LocalContext.current
    var count by remember { mutableStateOf(com.music.aalap.CrashReport.reports(context).size) }
    if (count == 0) return
    NavRow(
        "Problem reports ($count)",
        "Aalap closed or froze ${if (count == 1) "once" else "$count times"}. Tap to share the report (phone, Android version, the error and what Aalap was doing) so it can be fixed.",
    ) { com.music.aalap.CrashReport.share(context) }
    androidx.compose.material3.TextButton(onClick = { com.music.aalap.CrashReport.clear(context); count = 0 }) {
        Text("Delete problem reports", color = com.music.aalap.ui.theme.TextMuted)
    }
}

/** A tappable row that opens another screen. */
@Composable
private fun NavRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
        }
        Text("›", color = com.music.aalap.ui.theme.TextMuted, fontSize = 22.sp)
    }
}

/** Downloads on this phone: count, size, and liked songs still waiting for Wi-Fi. */
@Composable
private fun OfflineStorageCard() {
    val context = LocalContext.current
    val (count, bytes) = remember { com.music.aalap.data.preferences.downloadStorage(context) }
    val pending = com.music.aalap.data.preferences.AutoDownloader.pendingCount
    val gb = bytes / 1_073_741_824.0
    val sizeLabel = if (gb >= 1) String.format("%.1f GB", gb) else "${bytes / 1_048_576} MB"
    // Bar relative to the phone's free space + what Aalap already uses.
    val free = remember { runCatching { context.filesDir.usableSpace }.getOrDefault(0L) }
    val fraction = if (free + bytes > 0) (bytes.toFloat() / (free + bytes)).coerceIn(0.02f, 1f) else 0f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .glass(RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Text("Storage used", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(sizeLabel, color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).glass(RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(fraction).height(6.dp).clip(RoundedCornerShape(3.dp)).background(AppPalette))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            com.music.aalap.ui.components.counted(count, "song") + if (pending > 0) " · $pending waiting for Wi-Fi" else "",
            color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp,
        )
    }
}

@Composable
private fun SubTitle(text: String) {
    Text(
        text = text,
        color = com.music.aalap.ui.theme.TextMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp)
    )
}

/** Sends this Aalap to someone (WhatsApp, Drive, Quick Share…) as an installable file. */
@Composable
fun ShareAalapRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preparing by com.music.aalap.ui.share.ShareTask.busy.collectAsState()
    // Get the file ready while Profile is open, so the tap opens the share sheet at once.
    LaunchedEffect(Unit) { runCatching { com.music.aalap.ui.share.ShareApp.prepare(context) } }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !preparing) { com.music.aalap.ui.share.ShareApp.start(context) }
            .padding(vertical = 10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(com.music.aalap.ui.theme.Saffron.copy(alpha = 0.15f)),
        ) {
            if (preparing) androidx.compose.material3.CircularProgressIndicator(color = com.music.aalap.ui.theme.Saffron, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            else Icon(Icons.Default.Share, contentDescription = null, tint = com.music.aalap.ui.theme.Saffron, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text("Share Aalap", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(if (preparing) "Getting the app ready…" else "Send the app on WhatsApp, Drive or Quick Share", color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    val anchors = LocalSettingAnchors.current
    Text(
        text = text,
        color = AppPalette,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(top = 16.dp, bottom = 4.dp)
            .then(if (anchors != null) Modifier.onGloballyPositioned { anchors[text] = it.positionInParent().y.toInt() } else Modifier)
    )
}

/** Where each section title sits on the Settings page, for jumping there from search. */
private val LocalSettingAnchors = androidx.compose.runtime.compositionLocalOf<MutableMap<String, Int>?> { null }

/** The Advanced fold, open or shut (search opens it for the settings inside). */
private object SettingsAdvanced { val open = mutableStateOf(false) }

/** One searchable setting: what it's called, the section it lives in, and other words for it. */
private data class SettingEntry(val title: String, val section: String, val words: String = "")

private val SETTINGS_INDEX = listOf(
    SettingEntry("Fast loading", "Playback", "speed start quick preload data skip"),
    SettingEntry("Keep music playing in the background", "Playback", "battery stop pause background unrestricted"),
    SettingEntry("Song videos", "Playback", "video canvas album art wifi"),
    SettingEntry("Hey Aalap", "Voice", "voice wake word assistant listen"),
    SettingEntry("Ask with a button", "Voice", "volume key accessibility button voice"),
    SettingEntry("Ask Aalap icon", "Voice", "icon shortcut side key voice"),
    SettingEntry("Follow my pace", "Recommendations", "tempo energy pace radio queue"),
    SettingEntry("Language mix", "Recommendations", "hindi punjabi tamil telugu english language queue"),
    SettingEntry("Discovery", "Recommendations", "new songs familiar explore"),
    SettingEntry("Your feedback", "Recommendations", "more like this less like this never play blocked"),
    SettingEntry("Sections on Home", "Home", "home hide show quick picks charts recently played edit"),
    SettingEntry("Sound and equalizer", "Sound and your music", "eq bass boost normalize volume playback speed presets"),
    SettingEntry("Your artists", "Sound and your music", "follow artists"),
    SettingEntry("Backup and restore", "Backup", "backup restore export import save"),
    SettingEntry("Like and shuffle in notification", "Notifications", "notification buttons lock screen"),
    SettingEntry("Notification settings", "Notifications", "notifications allow lock screen"),
    SettingEntry("Offline mode", "Offline", "offline downloads no data"),
    SettingEntry("Auto-download Liked Songs", "Offline", "download liked wifi automatic"),
    SettingEntry("Go offline automatically", "Offline", "no internet offline"),
    SettingEntry("Storage used", "Offline", "storage space downloads size delete"),
    SettingEntry("Streaming over Wi-Fi", "Audio quality", "quality wifi stream lossless high"),
    SettingEntry("Streaming over cellular", "Audio quality", "quality mobile data cellular"),
    SettingEntry("Download quality", "Audio quality", "download quality flac lossless 320"),
    SettingEntry("Download on Wi-Fi only", "Audio quality", "download wifi mobile data"),
    SettingEntry("Ask before downloading", "Audio quality", "download quality size ask chooser"),
    SettingEntry("Translate lyrics", "Lyrics", "lyrics translation language"),
    SettingEntry("Crossfade", "Crossfade", "fade blend songs gap transition"),
    SettingEntry("Theme", "Appearance", "dark light mode theme colours appearance"),
    SettingEntry("Allow video fallback", "Advanced", "youtube video matching fallback"),
    SettingEntry("Soulseek lossless fallback", "Advanced", "soulseek flac peer lossless"),
    SettingEntry("Log out", "Advanced", "sign out logout account"),
)

/** Settings whose name, section or other words contain every word typed. */
private fun searchSettings(q: String): List<SettingEntry> {
    val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
    return SETTINGS_INDEX.filter { e ->
        val hay = "${e.title} ${e.section} ${e.words}".lowercase()
        words.all { it in hay }
    }.sortedByDescending { it.title.lowercase().startsWith(words.firstOrNull().orEmpty()) }
}

@Composable
private fun SettingsSearchField(query: String, onChange: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(26.dp))
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = com.music.aalap.ui.theme.TextMuted, modifier = Modifier.size(20.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = query,
            onValueChange = onChange,
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(AppPalette),
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 12.dp),
            decorationBox = { inner ->
                if (query.isEmpty()) Text("Search settings", color = com.music.aalap.ui.theme.TextMuted, fontSize = 15.sp)
                inner()
            },
        )
        if (query.isNotEmpty()) Text(
            "✕", color = com.music.aalap.ui.theme.TextMuted, fontSize = 15.sp,
            modifier = Modifier.clip(CircleShape).clickable { onChange("") }.padding(6.dp),
        )
    }
}

@Composable
private fun SettingsSearchResults(query: String, onPick: (SettingEntry) -> Unit) {
    val found = remember(query) { searchSettings(query) }
    // Picking a result closes the keyboard, so the setting it jumps to is fully in view.
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (found.isEmpty()) Text(
            "No setting matches \"$query\"", color = com.music.aalap.ui.theme.TextMuted, fontSize = 14.sp,
            modifier = Modifier.padding(top = 24.dp).fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        found.forEach { e ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .glass(RoundedCornerShape(14.dp))
                    .clickable { keyboard?.hide(); focus.clearFocus(); onPick(e) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(e.title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(e.section, color = AppPalette, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Text("›", color = com.music.aalap.ui.theme.TextMuted, fontSize = 22.sp)
            }
        }
        Spacer(Modifier.height(com.music.aalap.ui.components.BottomClearance))
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // The whole row is the switch: tapping the words toggles it, and TalkBack reads
    // "Offline mode, switch, off" instead of an unnamed switch.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = com.music.aalap.ui.theme.OnSaffron,
                checkedTrackColor = AppPalette,
                uncheckedThumbColor = com.music.aalap.ui.theme.TextMuted,
                uncheckedTrackColor = com.music.aalap.ui.theme.SurfaceHigh,
            ),
        )
    }
}

@Composable
private fun QualityPicker(
    title: String,
    selected: StreamQuality,
    onSelect: (StreamQuality) -> Unit
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        // One compact row of choices instead of a four-item list per setting.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.music.aalap.data.preferences.offeredQualities.forEach { q ->
                val isSel = q == selected
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .glass(RoundedCornerShape(50))
                        .background(if (isSel) AppPalette else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { onSelect(q) }
                        .padding(vertical = 9.dp),
                ) {
                    Text(
                        q.label,
                        color = if (isSel) com.music.aalap.ui.theme.OnSaffron else com.music.aalap.ui.theme.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
        Text(selected.detail, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }
}

/** Profile card: who is signed in, at-a-glance listening stats, and shortcuts. */
@OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)
@Composable
private fun ProfileHeader(navController: NavController) {
    val context = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { com.music.aalap.data.api.ProfileCache.ensure(context) }
    // The Aalap name (editable) leads; the connected accounts' own names are listed under it.
    val serviceName = com.music.aalap.data.api.ProfileCache.name
    var aalapName by remember { mutableStateOf(com.music.aalap.data.preferences.getAalapName(context)) }
    val name: String? = aalapName.ifBlank { serviceName.orEmpty() }.ifBlank { null }
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        var draft by remember { mutableStateOf(name.orEmpty()) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Your Aalap name") },
            text = {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it }, singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = com.music.aalap.ui.theme.TextPrimary,
                        unfocusedTextColor = com.music.aalap.ui.theme.TextPrimary,
                        focusedBorderColor = AppPalette, cursorColor = AppPalette,
                    ),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    if (draft.isNotBlank()) {
                        com.music.aalap.data.preferences.setAalapName(context, draft)
                        aalapName = draft.trim()
                    }
                    editing = false
                }) { Text("Save", color = AppPalette) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { editing = false }) {
                    Text("Cancel", color = com.music.aalap.ui.theme.TextPrimary)
                }
            },
            containerColor = com.music.aalap.ui.theme.Surface,
            titleContentColor = com.music.aalap.ui.theme.TextPrimary,
        )
    }
    // Your own photo first, else the connected account's picture.
    val photoVersion by com.music.aalap.data.preferences.ProfilePhoto.version.collectAsState()
    val ownPhoto = remember(photoVersion) { com.music.aalap.data.preferences.ProfilePhoto.get(context) }
    val avatar: Any? = ownPhoto ?: com.music.aalap.data.api.ProfileCache.imageUrl
    val photoScope = androidx.compose.runtime.rememberCoroutineScope()
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) photoScope.launch {
            if (!com.music.aalap.data.preferences.ProfilePhoto.set(context, uri))
                android.widget.Toast.makeText(context, "Couldn't use that photo. Try another.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var photoMenu by remember { mutableStateOf(false) }
    val choosePhoto = {
        pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    if (photoMenu) androidx.compose.material3.AlertDialog(
        onDismissRequest = { photoMenu = false },
        containerColor = com.music.aalap.ui.theme.Surface,
        title = { Text("Profile photo", color = com.music.aalap.ui.theme.TextPrimary) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { photoMenu = false; choosePhoto() }) { Text("Choose a new photo", color = com.music.aalap.ui.theme.Saffron) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { photoMenu = false; com.music.aalap.data.preferences.ProfilePhoto.remove(context) }) { Text("Remove photo", color = Color(0xFFE57373)) } },
    )
    // One library: Spotify and YouTube Music together, each song and artist once
    // (the same list the Liked page shows).
    // Counted in the background so opening Profile never waits on it.
    val likeVersion by com.music.aalap.data.preferences.likedVersion.collectAsState()
    val liked by androidx.compose.runtime.produceState(0, likeVersion) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.music.aalap.data.preferences.LikedLibrary.count(context)
        }
    }
    val artists by androidx.compose.runtime.produceState(0) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.music.aalap.data.api.YouTubeLibrary.mergeArtists(
                com.music.aalap.data.preferences.getCachedFollowedArtists(context),
                com.music.aalap.data.api.YouTubeLibrary.artists(context),
            ).size
        }
    }
    // The same count as "Your taste" below (every play Aalap recorded, skips included).
    val plays by androidx.compose.runtime.produceState(com.music.aalap.data.preferences.getListeningHistory(context).size) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.music.aalap.data.recommendation.engine.Personalizer.summary(context).plays }.getOrNull()
        }?.takeIf { it > 0 }?.let { value = it }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(AppPalette.copy(alpha = 0.28f), com.music.aalap.ui.theme.Surface)
                )
            )
            .border(1.dp, com.music.aalap.ui.theme.Hairline, RoundedCornerShape(24.dp))
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(64.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(AppPalette)
                    // Tap to pick your photo (or change / remove it).
                    .clickable { if (ownPhoto != null) photoMenu = true else choosePhoto() },
            ) {
                if (avatar != null) {
                    com.bumptech.glide.integration.compose.GlideImage(
                        model = avatar,
                        contentDescription = "Profile photo",
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(64.dp),
                        requestBuilderTransform = { it.signature(com.bumptech.glide.signature.ObjectKey(photoVersion)) },
                    )
                } else {
                    Text(
                        name?.trim()?.firstOrNull()?.uppercase() ?: "A",
                        color = com.music.aalap.ui.theme.OnSaffron,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            // Small pencil badge: the photo can be changed.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.offset(x = (-20).dp, y = 22.dp).size(22.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    .background(com.music.aalap.ui.theme.Surface).border(1.5.dp, AppPalette, androidx.compose.foundation.shape.CircleShape)
                    .clickable { if (ownPhoto != null) photoMenu = true else choosePhoto() },
            ) { Icon(Icons.Default.Edit, contentDescription = "Change profile photo", tint = com.music.aalap.ui.theme.TextPrimary, modifier = Modifier.size(12.dp)) }
            Spacer(Modifier.width(14.dp - 22.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name ?: "Your profile",
                        color = com.music.aalap.ui.theme.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        "  ✎", color = AppPalette, fontSize = 16.sp,
                        modifier = Modifier.clickable { editing = true },
                    )
                }
                val email = com.music.aalap.data.preferences.getAalapEmail(context)
                if (email.isNotBlank()) Text(email, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
                // Skipped at first start: one quiet link to add it, which keeps the library safe on log out.
                else Text(
                    "Add your name and email",
                    color = AppPalette, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { navController.navigate(com.music.aalap.ui.navigation.Routes.Login.route) },
                )
                Text("Spotify + YouTube Music in one library", color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ProfileStat("$liked", "Liked", Modifier.weight(1f)) {
                navController.navigate(com.music.aalap.ui.navigation.Routes.Liked.route)
            }
            ProfileStat("$artists", "Artists", Modifier.weight(1f)) {
                navController.navigate(com.music.aalap.ui.navigation.Routes.ArtistPicker.route)
            }
            ProfileStat("$plays", "Plays", Modifier.weight(1f)) {
                navController.navigate(com.music.aalap.ui.navigation.Routes.History.route)
            }
        }
    }
}

@Composable
private fun ProfileStat(value: String, label: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(com.music.aalap.ui.theme.AppBackground.copy(alpha = 0.55f))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
    ) {
        Text(value, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(label, color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
    }
}


/**
 * Shown only when the phone won't let music play on its low-power audio chip (on Samsung this is
 * what Dolby Atmos does): then every song is decoded by the main processor for as long as music
 * plays, which is what warms the phone in an hour. Says how to switch it back.
 */
@Composable
private fun BatteryTip() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("battery_tip", android.content.Context.MODE_PRIVATE) }
    var blocked by remember { mutableStateOf(com.music.aalap.audio.LowPowerAudio.blocked(context)) }
    var hiddenUntil by remember { mutableStateOf(prefs.getLong("hidden_until", 0L)) }
    // Checked again on coming back from the phone's settings: once Dolby Atmos is off, the card
    // goes away by itself.
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) blocked = com.music.aalap.audio.LowPowerAudio.blocked(context)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    if (!blocked || System.currentTimeMillis() < hiddenUntil) return
    // Straight to the screen with the switch: Android's standard "sound effects" screen is
    // Samsung's "Sound quality and effects" (Dolby Atmos at the top) and other makers' effects
    // screens; the general sound settings only when a phone has none.
    val openEffects = {
        val effects = android.content.Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(effects) }.recoverCatching {
            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SOUND_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Unit
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 8.dp)
            .glass(RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    .background(com.music.aalap.ui.theme.Saffron.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    androidx.compose.ui.res.painterResource(com.music.aalap.R.drawable.ic_equalizer), contentDescription = null,
                    tint = com.music.aalap.ui.theme.Saffron, modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Save battery while listening", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("Dolby Atmos is keeping your phone busy", color = com.music.aalap.ui.theme.Saffron, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            "With Dolby Atmos on, your phone can't use its low-power music chip, so it warms up on long listens. Turn Dolby Atmos off to keep it cool.",
            color = com.music.aalap.ui.theme.TextMuted, fontSize = 13.sp, lineHeight = 19.sp,
            modifier = Modifier.padding(top = 12.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            androidx.compose.material3.TextButton(onClick = {
                // Out of the way for two weeks, then a gentle reminder if it's still on.
                val until = System.currentTimeMillis() + 14L * 24 * 3_600_000
                prefs.edit().putLong("hidden_until", until).apply()
                hiddenUntil = until
            }) { Text("Not now", color = com.music.aalap.ui.theme.TextMuted, fontSize = 14.sp) }
            Spacer(Modifier.width(8.dp))
            androidx.compose.material3.Button(
                onClick = openEffects,
                shape = RoundedCornerShape(50),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = com.music.aalap.ui.theme.Saffron,
                    contentColor = com.music.aalap.ui.theme.OnSaffron,
                ),
            ) { Text("Turn off Dolby Atmos", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}
