package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.Source
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Output-area link handling only (see CodeCellView's doc comment for why the
 * output area exists at all -- MINIMAL/TEMPORARY, replaced outright by PR 7's
 * JCEF renderer). [CodeCellView.linkedUrls] reads back from the live
 * [javax.swing.text.html.HTMLDocument] rather than duplicating the linkify
 * regex, so these tests catch a real regression in renderHtml(), not just a
 * mismatch between two copies of the same logic.
 */
@TestApplication
class CodeCellViewTest {

    private val project by projectFixture()

    private fun withView(block: (CodeCellView) -> Unit) {
        val cell = CodeCell(id = CellId("c1"), metadata = CellMetadata(), source = Source("1 + 1"))
        lateinit var view: CodeCellView
        ApplicationManager.getApplication().invokeAndWait {
            view = CodeCellView(project, cell, onRun = {})
        }
        try {
            block(view)
        } finally {
            Disposer.dispose(view)
        }
    }

    @Test
    fun `http and https URLs in output become clickable links`() = withView { view ->
        view.appendOutput("see http://example.com/path and https://example.org for details\n")

        assertEquals(
            listOf("http://example.com/path", "https://example.org"),
            view.linkedUrls(),
        )
        assertTrue("http://example.com/path" in view.outputText)
    }

    @Test
    fun `dangerous schemes are never linkified`() = withView { view ->
        view.appendOutput("javascript:alert(1) file:///etc/passwd data:text/html;base64,PHNjcmlwdD4=\n")

        assertTrue(view.linkedUrls().isEmpty()) { "expected no links, got: ${view.linkedUrls()}" }
        assertTrue("javascript:alert(1)" in view.outputText)
        assertTrue("file:///etc/passwd" in view.outputText)
    }

    @Test
    fun `plain text without URLs is preserved as-is`() = withView { view ->
        view.appendOutput("no links here, just plain output\n")

        assertTrue(view.linkedUrls().isEmpty())
        assertEquals("no links here, just plain output\n", view.outputText)
    }

    @Test
    fun `output accumulates across multiple appendOutput calls`() = withView { view ->
        view.appendOutput("first ")
        view.appendOutput("second http://example.com")

        assertEquals("first second http://example.com", view.outputText)
        assertEquals(listOf("http://example.com"), view.linkedUrls())
    }
}
