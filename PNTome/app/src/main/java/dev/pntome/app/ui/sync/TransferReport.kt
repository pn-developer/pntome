package dev.pntome.app.ui.sync

import dev.pntome.app.net.garmin.messages.Stats

/**
 * The watch's own report of its LAST sync, carried in the `rpt*` fields of `STATS` (see
 * `SyncReport.mc` on the watch). It says what the watch really stored, which the phone cannot
 * see: the phone's server only knows what it sent.
 *
 * @property at when the sync ended, epoch millis; null when the watch didn't say.
 * @property total tracks the sync had to process (tracks already on the watch are not counted).
 * @property stored tracks downloaded and stored.
 * @property failed tracks that failed.
 * @property skipped tracks skipped as an unsupported format.
 * @property error why the sync stopped early (`cancelled`, `interrupted`, `storage full`, ...), or
 *   null when it ran to the end.
 * @property rawFails the wire list `<idPrefix>=<reason>;...`, kept as-is so it can be persisted.
 */
data class TransferReport(
    val at: Long?,
    val total: Int,
    val stored: Int,
    val failed: Int,
    val skipped: Int,
    val error: String?,
    val rawFails: String,
) {
    /** One track that was not stored: its id prefix and the watch's reason code/label. */
    data class Entry(val idPrefix: String, val reason: String)

    /** The parsed failure list (malformed entries are dropped). */
    val entries: List<Entry>
        get() = parseEntries(rawFails)

    companion object {
        /** The report in [stats], or null when the watch sent none (older build / no sync yet). */
        fun from(stats: Stats): TransferReport? {
            val total = stats.rptTotal ?: return null
            return TransferReport(
                at = stats.rptAt?.let(WatchStats::toEpochMillis),
                total = total,
                stored = stats.rptStored ?: 0,
                failed = stats.rptFailed ?: 0,
                skipped = stats.rptSkipped ?: 0,
                error = stats.rptError?.takeIf { it.isNotBlank() },
                rawFails = stats.rptFails.orEmpty(),
            )
        }

        /** Parse `a1b2c3d4=-1005;9f8e7d6c=404` into entries; malformed pieces are skipped. */
        fun parseEntries(raw: String): List<Entry> =
            raw.split(';').mapNotNull { piece ->
                val eq = piece.indexOf('=')
                if (eq <= 0 || eq == piece.length - 1) return@mapNotNull null
                Entry(piece.substring(0, eq).trim(), piece.substring(eq + 1).trim())
            }

        /**
         * Human-readable text for a watch reason: an HTTP status, a Connect IQ
         * `Communications` error code (negative; names from the SDK docs), or a watch label.
         */
        fun describeReason(reason: String): String {
            val label = LABELS[reason]
            if (label != null) return label
            val code = reason.toIntOrNull() ?: return reason
            if (code > 0) return "HTTP $code"
            val ciq = CIQ_ERRORS[code] ?: return "error $code"
            return "$ciq ($code)"
        }

        private val LABELS = mapOf(
            "nomedia" to "watch returned no media file",
            "storage" to "watch storage full",
            "setup" to "could not start the download",
            "exception" to "watch app error while downloading",
            "unsupported" to "unsupported format",
            "404" to "file no longer on the phone (404)",
        )

        /** Connect IQ `Toybox.Communications` error codes (SDK 9.2 docs). */
        private val CIQ_ERRORS = mapOf(
            -1 to "Bluetooth error",
            -2 to "timed out waiting for the phone",
            -3 to "timed out waiting for the server",
            -4 to "no data in response",
            -5 to "request cancelled by the system",
            -101 to "too many requests queued",
            -102 to "request too large",
            -103 to "send failed",
            -104 to "no Bluetooth connection",
            -200 to "invalid request headers",
            -201 to "invalid request body",
            -202 to "invalid request method",
            -300 to "request timed out",
            -400 to "invalid response body",
            -401 to "invalid response headers",
            -402 to "response too large",
            -403 to "watch out of memory",
            -1000 to "watch storage full",
            -1001 to "HTTPS required",
            -1002 to "content type not supported",
            -1003 to "request cancelled by the system",
            -1004 to "connection dropped",
            -1005 to "watch could not read the media file",
            -1006 to "watch could not process the image",
            -1007 to "HLS download failed",
        )
    }
}

/**
 * A failed/skipped track resolved for display.
 *
 * @property name the phone's file name (or title) for the track, or a placeholder with the id
 *   prefix when the phone no longer knows it.
 * @property reason [TransferReport.describeReason] of the watch's code.
 */
data class FailedFileRow(val name: String, val reason: String)

/** What the "Last transfer" card shows. */
data class LastTransferUi(
    val report: TransferReport,
    val failedFiles: List<FailedFileRow>,
) {
    companion object {
        /**
         * Resolve [report]'s entries to file names by matching each id prefix against [tracks]
         * (`id` → display name). Null when there is no report.
         */
        fun from(report: TransferReport?, tracks: Map<String, String>): LastTransferUi? {
            if (report == null) return null
            val rows = report.entries.map { entry ->
                val name = tracks.entries
                    .firstOrNull { it.key.startsWith(entry.idPrefix) }
                    ?.value
                    ?: "Unknown track (${entry.idPrefix})"
                FailedFileRow(name = name, reason = TransferReport.describeReason(entry.reason))
            }
            return LastTransferUi(report, rows)
        }
    }
}
