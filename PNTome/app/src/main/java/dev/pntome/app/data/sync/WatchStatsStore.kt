package dev.pntome.app.data.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pntome.app.ui.sync.TransferReport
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
        val editor = prefs.edit()
            .putString(KEY_PAIRING_ID, pairingId)
            .putInt(KEY_FILES, stats.fileCount)
            .putInt(KEY_FOLDERS, stats.folderCount)
            .putLong(KEY_LAST_SYNC_AT, stats.lastSyncAt ?: NONE)
        val r = stats.report
        if (r == null) {
            // No report (older watch build, or no sync yet): don't show a stale one.
            listOf(KEY_RPT_AT, KEY_RPT_TOTAL, KEY_RPT_STORED, KEY_RPT_FAILED, KEY_RPT_SKIPPED,
                KEY_RPT_ERROR, KEY_RPT_FAILS).forEach { editor.remove(it) }
        } else {
            editor.putLong(KEY_RPT_AT, r.at ?: NONE)
                .putInt(KEY_RPT_TOTAL, r.total)
                .putInt(KEY_RPT_STORED, r.stored)
                .putInt(KEY_RPT_FAILED, r.failed)
                .putInt(KEY_RPT_SKIPPED, r.skipped)
                .putString(KEY_RPT_ERROR, r.error)
                .putString(KEY_RPT_FAILS, r.rawFails)
        }
        editor.apply()
    }

    fun load(pairingId: String): WatchStats? {
        if (prefs.getString(KEY_PAIRING_ID, null) != pairingId) return null
        val last = prefs.getLong(KEY_LAST_SYNC_AT, NONE)
        return WatchStats(
            fileCount = prefs.getInt(KEY_FILES, 0),
            folderCount = prefs.getInt(KEY_FOLDERS, 0),
            lastSyncAt = last.takeIf { it != NONE },
            report = loadReport(),
        )
    }

    private fun loadReport(): TransferReport? {
        if (!prefs.contains(KEY_RPT_TOTAL)) return null
        return TransferReport(
            at = prefs.getLong(KEY_RPT_AT, NONE).takeIf { it != NONE },
            total = prefs.getInt(KEY_RPT_TOTAL, 0),
            stored = prefs.getInt(KEY_RPT_STORED, 0),
            failed = prefs.getInt(KEY_RPT_FAILED, 0),
            skipped = prefs.getInt(KEY_RPT_SKIPPED, 0),
            error = prefs.getString(KEY_RPT_ERROR, null),
            rawFails = prefs.getString(KEY_RPT_FAILS, null).orEmpty(),
        )
    }

    private companion object {
        const val FILE_NAME = "watch_stats"
        const val KEY_PAIRING_ID = "pairing_id"
        const val KEY_FILES = "file_count"
        const val KEY_FOLDERS = "folder_count"
        const val KEY_LAST_SYNC_AT = "last_sync_at"
        const val KEY_RPT_AT = "rpt_at"
        const val KEY_RPT_TOTAL = "rpt_total"
        const val KEY_RPT_STORED = "rpt_stored"
        const val KEY_RPT_FAILED = "rpt_failed"
        const val KEY_RPT_SKIPPED = "rpt_skipped"
        const val KEY_RPT_ERROR = "rpt_error"
        const val KEY_RPT_FAILS = "rpt_fails"
        const val NONE = -1L
    }
}
