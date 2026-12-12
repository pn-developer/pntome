package dev.pntome.app.domain.model

/**
 * User-configurable application settings (design §5.5, Req 8.1).
 *
 * Pure domain model — no framework/persistence annotations (Proto DataStore schema lives in
 * the data layer, see task 3).
 *
 * mp3 is always required and therefore has no flag. AAC/M4A is enabled by default (Garmin
 * lists AAC as supported and the app has no toggle for it); WAV and FLAC are opt-in.
 *
 * @property allowM4aAac include AAC/M4A files when scanning (default true).
 * @property allowWav include WAV files when scanning.
 * @property allowFlac include FLAC files when scanning.
 * @property serverPort preferred local HTTP server port (default 8080, design §5.5).
 */
data class AppSettings(
    val allowM4aAac: Boolean = DEFAULT_ALLOW_M4A_AAC,
    val allowWav: Boolean = false,
    val allowFlac: Boolean = false,
    val serverPort: Int = DEFAULT_SERVER_PORT
) {
    companion object {
        /** Default local HTTP server port (design §5.5). */
        const val DEFAULT_SERVER_PORT: Int = 8080

        /** AAC/M4A scanning is on unless explicitly turned off. */
        const val DEFAULT_ALLOW_M4A_AAC: Boolean = true
    }
}
