package dev.pntome.app.data.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pntome.app.ui.sync.WatchStats
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the last `STATS` the watch reported, so the Sync screen still shows it after the app
 * restarts. The record is tied to the pairingId it was received for; [load] returns null for any
 * other pairing, so an old pairing's counts are never shown.
 */
@Singleton
class WatchStatsStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun save(pairingId: String, stats: WatchStats) {
        prefs.edit()
            .putString(KEY_PAIRING_ID, pairingId)
            .putInt(KEY_FILES, stats.fileCount)
            .putInt(KEY_FOLDERS, stats.folderCount)
            .putLong(KEY_LAST_SYNC_AT, stats.lastSyncAt ?: NONE)
            .apply()
    }

    fun load(pairingId: String): WatchStats? {
        if (prefs.getString(KEY_PAIRING_ID, null) != pairingId) return null
        val last = prefs.getLong(KEY_LAST_SYNC_AT, NONE)
        return WatchStats(
            fileCount = prefs.getInt(KEY_FILES, 0),
            folderCount = prefs.getInt(KEY_FOLDERS, 0),
            lastSyncAt = last.takeIf { it != NONE },
        )
    }

    private companion object {
        const val FILE_NAME = "watch_stats"
        const val KEY_PAIRING_ID = "pairing_id"
        const val KEY_FILES = "file_count"
        const val KEY_FOLDERS = "folder_count"
        const val KEY_LAST_SYNC_AT = "last_sync_at"
        const val NONE = -1L
    }
}
