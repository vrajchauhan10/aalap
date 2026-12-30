package com.music.aalap.data.api

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Keeps the unified library fresh: every 3 hours (when online, and not on a low battery) it re-reads your Spotify
 * liked songs and followed artists and your YouTube Music likes, subscriptions and
 * recent plays. Runs in the background even when Aalap is closed.
 */
class LibrarySyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val c = applicationContext
        var ok = false
        val connected = com.music.aalap.data.api.SpotifySession.spDc(c).isNotBlank() || com.music.aalap.data.preferences.isYoutubeLoggedIn(c)
        if (com.music.aalap.data.api.SpotifySession.spDc(c).isNotBlank()) {
            runCatching {
                val api = Api(c)
                api.getLikedSongs().collect { } // saves the full list when the last page arrives
                api.getFollowedArtists().takeIf { it.isNotEmpty() }
                    ?.let { com.music.aalap.data.preferences.cacheFollowedArtists(c, YouTubeLibrary.allFollowed(c, it)) }
                ok = true
            }.onFailure { Log.w(TAG, "Spotify sync failed: $it") }
        }
        runCatching { SpotifyTaste.refreshIfDue(c) }
        if (com.music.aalap.data.preferences.isYoutubeLoggedIn(c)) {
            ok = YouTubeLibrary.syncIfDue(c, force = true) || ok
        }
        com.music.aalap.data.recommendation.engine.Personalizer.invalidate()
        // "Aalap X is available": at most one GitHub request a day, riding on this run.
        runCatching { com.music.aalap.AppUpdate.remindIfDue(c) }
        Log.d(TAG, "library sync done (ok=$ok)")
        // One more try if it failed. With no account connected there's nothing to retry: that
        // counted as a failure too, so it ran again and again until the next hour.
        return if (ok || !connected || runAttemptCount >= 1) Result.success() else Result.retry()
    }

    companion object {
        private const val TAG = "LibrarySync"
        private const val WORK = "aalap-library-sync"

        /** Schedules the sync (updates an existing schedule, keeping its timing). */
        // It was hourly, reading the whole liked list each time with the phone in your pocket.
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<LibrarySyncWorker>(3, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
