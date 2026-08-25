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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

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

    private fun withEditableView(
        debounceMs: Int = TEST_DEBOUNCE_MS,
        initialSource: String = "1 + 1",
        onSourceChanged: (CellId, String) -> Unit,
        block: (CodeCellView) -> Unit,
    ) {
        val cell = CodeCell(id = CellId("c1"), metadata = CellMetadata(), source = Source(initialSource))
        lateinit var view: CodeCellView
        ApplicationManager.getApplication().invokeAndWait {
            view = CodeCellView(project, cell, onRun = {}, onSourceChanged = onSourceChanged, debounceMs = debounceMs)
        }
        try {
            block(view)
        } finally {
            ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(view) }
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

    @Test
    fun `editing the source eventually calls onSourceChanged with the full text`() {
        val calls = CopyOnWriteArrayList<Pair<CellId, String>>()
        withEditableView(initialSource = "", onSourceChanged = { cellId, text -> calls += cellId to text }) { view ->
            ApplicationManager.getApplication().invokeAndWait {
                "1+1".forEach { view.typeForTest(it) }
            }

            waitUntil(timeoutMs = 2_000) { calls.isNotEmpty() }

            assertEquals(listOf(CellId("c1") to "1+1"), calls)
        }
    }

    @Test
    fun `N rapid keystrokes produce exactly one onSourceChanged call, not N -- the debounce`() {
        val calls = CopyOnWriteArrayList<Pair<CellId, String>>()
        withEditableView(initialSource = "", onSourceChanged = { cellId, text -> calls += cellId to text }) { view ->
            ApplicationManager.getApplication().invokeAndWait {
                // All within the same debounce window -- each keystroke
                // restarts the timer, so nothing should fire until this loop
                // is done and the window has actually elapsed.
                "print('hello world')".forEach { view.typeForTest(it) }
            }
            assertTrue(calls.isEmpty()) { "expected no dispatch yet, mid-burst: $calls" }

            waitUntil(timeoutMs = 2_000) { calls.isNotEmpty() }
            // Give a second debounce window's worth of margin to catch a
            // regression that fires more than once (e.g. per keystroke).
            Thread.sleep((TEST_DEBOUNCE_MS * 3).toLong())

            assertEquals(1, calls.size) { "expected exactly one dispatch for the whole burst, got: $calls" }
            assertEquals("print('hello world')", calls.single().second)
        }
    }

    @Test
    fun `setSource does not trigger onSourceChanged -- the recursion guard`() {
        val calls = CopyOnWriteArrayList<Pair<CellId, String>>()
        withEditableView(initialSource = "old", onSourceChanged = { cellId, text -> calls += cellId to text }) { view ->
            ApplicationManager.getApplication().invokeAndWait {
                view.setSource("reloaded from disk")
            }

            assertEquals("reloaded from disk", view.currentSource)
            // Long enough that a real (buggy) dispatch would have fired.
            Thread.sleep((TEST_DEBOUNCE_MS * 3).toLong())
            assertTrue(calls.isEmpty()) { "setSource must never trigger onSourceChanged, got: $calls" }
        }
    }

    @Test
    fun `setSource with identical text is a no-op`() {
        val calls = CopyOnWriteArrayList<Pair<CellId, String>>()
        withEditableView(initialSource = "same", onSourceChanged = { cellId, text -> calls += cellId to text }) { view ->
            ApplicationManager.getApplication().invokeAndWait {
                view.setSource("same")
            }

            assertEquals("same", view.currentSource)
        }
    }

    @Test
    fun `disposing with an in-flight debounce timer does not fire onSourceChanged afterwards`() {
        val calls = CopyOnWriteArrayList<Pair<CellId, String>>()
        val cell = CodeCell(id = CellId("c1"), metadata = CellMetadata(), source = Source(""))
        lateinit var view: CodeCellView
        ApplicationManager.getApplication().invokeAndWait {
            view = CodeCellView(
                project,
                cell,
                onRun = {},
                onSourceChanged = { cellId, text -> calls += cellId to text },
                debounceMs = TEST_DEBOUNCE_MS,
            )
            view.typeForTest('x')
        }

        ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(view) }

        Thread.sleep((TEST_DEBOUNCE_MS * 3).toLong())
        assertFalse(calls.isNotEmpty()) { "expected no post-dispose dispatch, got: $calls" }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(condition()) { "condition not met within ${timeoutMs}ms" }
    }

    private companion object {
        const val TEST_DEBOUNCE_MS = 100
    }
}
