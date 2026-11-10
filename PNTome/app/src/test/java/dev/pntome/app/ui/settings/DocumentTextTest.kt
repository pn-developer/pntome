package dev.pntome.app.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pntome.app.ui.settings.DocBlock.Bullet
import dev.pntome.app.ui.settings.DocBlock.Heading
import dev.pntome.app.ui.settings.DocBlock.Paragraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Formatting of the Settings documents and the presence of the bundled assets. */
@RunWith(RobolectricTestRunner::class)
class DocumentTextTest {

    @Test
    fun parse_headingsParagraphsAndLists() {
        val blocks = DocumentText.parse(
            """
            # Title
            First paragraph.

            - item one
            - item two
            1. numbered
            """.trimIndent()
        )
        assertEquals(
            listOf(
                Heading("Title"),
                Paragraph("First paragraph."),
                Bullet("item one"),
                Bullet("item two"),
                Paragraph("1. numbered"),
            ),
            blocks,
        )
    }

    @Test
    fun parse_reflowsHardWrappedLinesButKeepsShortLineBreaks() {
        val wrapped = "This line is long enough to be a hard-wrapped line of license text and"
        val blocks = DocumentText.parse("$wrapped\ncontinues here.\n\nPavel Nemec\nhttps://example.org")
        assertEquals(
            listOf(
                Paragraph("$wrapped continues here."),
                Paragraph("Pavel Nemec\nhttps://example.org"),
            ),
            blocks,
        )
    }

    @Test
    fun markdown_tableBecomesBulletsAndInternalSectionIsDropped() {
        val md = """
            # Third-party software

            | Dependency | Group | License |
            |---|---|---|
            | **Room** | `androidx.room` | Apache-2.0 |

            ## Notes

            Some `code` text.

            ### Owner verification list

            - secret owner todo
        """.trimIndent()
        val blocks = DocumentText.markdown(md)
        assertEquals(
            listOf(
                Heading("Third-party software"),
                Bullet("Room — Apache-2.0"),
                Heading("Notes"),
                Paragraph("Some code text."),
            ),
            blocks,
        )
    }

    @Test
    fun load_missingAssetShowsNoticeInsteadOfFailing() {
        val blocks = DocumentText.load(AppDocument.HELP) { null }
        assertEquals(1, blocks.size)
        assertTrue(blocks.single().text.contains("help.txt"))
    }

    /** The build bundles about/help from src/main/assets and the legal files from the repo root. */
    @Test
    fun bundledAssets_arePresentAndRender() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val open = { name: String ->
            runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()
        }
        listOf(
            DocumentText.ABOUT_ASSET, DocumentText.HELP_ASSET, DocumentText.LICENSE_ASSET,
            DocumentText.NOTICE_ASSET, DocumentText.THIRD_PARTY_ASSET,
        ).forEach { assertTrue("missing asset $it", open(it) != null) }

        val license = DocumentText.load(AppDocument.LICENSE, open)
        val text = license.joinToString("\n") { it.text }
        assertTrue(text.contains("Apache License"))
        assertTrue(text.contains("Garmin Connect IQ Mobile SDK"))
        assertFalse("owner notes must not be shown", text.contains("Owner verification"))
        assertFalse(text.contains("not included in this build"))

        val help = DocumentText.load(AppDocument.HELP, open)
        assertTrue(help.contains(Heading("Pair the watch")))
    }
}
