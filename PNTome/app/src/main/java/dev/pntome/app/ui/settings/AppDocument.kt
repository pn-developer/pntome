package dev.pntome.app.ui.settings

/**
 * The read-only documents reachable from Settings. Their text comes from APK assets:
 * `about.txt` and `help.txt` live in `src/main/assets`; the license files are copied from the
 * repository root into `legal/` at build time (see the `copyLegalTexts` task in
 * `app/build.gradle.kts`).
 */
enum class AppDocument(val title: String) {
    ABOUT("About"),
    LICENSE("License"),
    HELP("Help"),
}

/** One rendered piece of a document: a heading, a paragraph or a list item. */
sealed interface DocBlock {
    val text: String

    data class Heading(override val text: String) : DocBlock
    data class Paragraph(override val text: String) : DocBlock
    data class Bullet(override val text: String) : DocBlock
}

/**
 * Turns the asset texts into [DocBlock]s for a phone screen. Pure (assets are read through
 * [open]), so it is JVM-testable.
 */
object DocumentText {
    const val ABOUT_ASSET = "about.txt"
    const val HELP_ASSET = "help.txt"
    const val LICENSE_ASSET = "legal/LICENSE"
    const val NOTICE_ASSET = "legal/NOTICE"
    const val THIRD_PARTY_ASSET = "legal/THIRD_PARTY.md"

    /** THIRD_PARTY.md sections that are release-owner notes, not user information. */
    private val INTERNAL_SECTIONS = setOf("Owner verification list")

    /** Lines shorter than this are kept as real line breaks; longer ones are hard-wrapped text. */
    private const val WRAP_WIDTH = 60

    /**
     * Blocks of [doc]. [open] returns an asset's text or null when it is missing; a missing part
     * is replaced by a short notice instead of failing the screen.
     */
    fun load(doc: AppDocument, open: (String) -> String?): List<DocBlock> = when (doc) {
        AppDocument.ABOUT -> parse(open(ABOUT_ASSET) ?: missing(ABOUT_ASSET))
        AppDocument.HELP -> parse(open(HELP_ASSET) ?: missing(HELP_ASSET))
        AppDocument.LICENSE ->
            parse(open(NOTICE_ASSET) ?: missing(NOTICE_ASSET)) +
                markdown(open(THIRD_PARTY_ASSET) ?: missing(THIRD_PARTY_ASSET)) +
                DocBlock.Heading("Apache License 2.0") +
                parse(open(LICENSE_ASSET) ?: missing(LICENSE_ASSET))
    }

    private fun missing(name: String) = "($name is not included in this build.)"

    /**
     * Plain text with a light convention: `# ` starts a heading, `- ` / `• ` / `1. ` starts a
     * list item, a blank line ends a paragraph. Consecutive lines are joined with a space when
     * the previous one looks hard-wrapped (at least [WRAP_WIDTH] characters), otherwise with a
     * line break, so both reflowed license text and short address-style lines read well.
     */
    fun parse(text: String): List<DocBlock> {
        val blocks = mutableListOf<DocBlock>()
        val current = StringBuilder()
        var bullet = false
        var lastLineLength = 0

        fun flush() {
            if (current.isNotEmpty()) {
                val t = current.toString().trim()
                if (t.isNotEmpty()) blocks += if (bullet) DocBlock.Bullet(t) else DocBlock.Paragraph(t)
            }
            current.clear()
            bullet = false
        }

        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> flush()
                line.startsWith("#") -> {
                    flush()
                    blocks += DocBlock.Heading(line.trimStart('#').trim())
                }
                LIST_ITEM.matches(line) -> {
                    flush()
                    // "- " / "• " items get a bullet; numbered items keep their number as text.
                    bullet = !line.first().isDigit()
                    current.append(line.removePrefix("- ").removePrefix("• "))
                }
                else -> {
                    if (current.isNotEmpty()) current.append(if (lastLineLength >= WRAP_WIDTH) ' ' else '\n')
                    current.append(line)
                }
            }
            lastLineLength = raw.trimEnd().length
        }
        flush()
        return blocks
    }

    /**
     * The subset of Markdown THIRD_PARTY.md uses: headings, paragraphs, `- ` lists, emphasis and
     * code spans (stripped), and a table rendered as one bullet per row ("first column — last
     * column", i.e. dependency — license). [INTERNAL_SECTIONS] are left out.
     */
    fun markdown(text: String): List<DocBlock> {
        val out = StringBuilder()
        var skipping = false
        var tableRow = 0
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#")) {
                skipping = line.trimStart('#').trim() in INTERNAL_SECTIONS
            }
            if (skipping) continue
            if (line.startsWith("|")) {
                tableRow++
                val cells = line.trim('|').split('|').map { clean(it) }
                // Row 1 is the header, row 2 the |---| separator.
                if (tableRow > 2 && cells.size >= 2) {
                    out.append("- ").append(cells.first()).append(" — ").append(cells.last()).append('\n')
                }
                continue
            }
            if (tableRow > 0) {
                tableRow = 0
                out.append('\n')
            }
            out.append(clean(raw)).append('\n')
        }
        return parse(out.toString())
    }

    private fun clean(s: String): String = s.replace("**", "").replace("`", "").trim()

    private val LIST_ITEM = Regex("""^(- |• |\d+\.\s).*""")
}
