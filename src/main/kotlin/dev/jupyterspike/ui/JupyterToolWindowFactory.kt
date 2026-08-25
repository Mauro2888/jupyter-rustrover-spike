package dev.jupyterspike.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import dev.jupyterspike.infrastructure.kernel.PythonInterpreterResolver
import dev.jupyterspike.kernel.ExecutionEvent
import dev.jupyterspike.kernel.KernelClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.JSplitPane

class JupyterToolWindowFactory : ToolWindowFactory {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = JupyterSpikePanel(project)
        Disposer.register(toolWindow.disposable, panel)

        val content = ContentFactory.getInstance().createContent(panel.component, "", false)
        toolWindow.contentManager.addContent(content)
    }
}

/**
 * Deliberately plain Swing. This spike answers one question -- does the wire
 * protocol work -- so the UI stays disposable. Native cell editors are PR 5.
 */
private class JupyterSpikePanel(private val project: Project) : Disposable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val input = JTextArea("print('hello from the kernel')\n1 + 1\n").apply {
        border = JBUI.Borders.empty(8)
    }
    private val output = JTextArea().apply {
        isEditable = false
        border = JBUI.Borders.empty(8)
    }

    private val runButton = JButton("Run")
    private val interruptButton = JButton("Interrupt").apply { isEnabled = false }

    private var kernel: KernelClient? = null

    val component: JPanel = JPanel(BorderLayout()).apply {
        val split = JSplitPane(
            JSplitPane.VERTICAL_SPLIT,
            JBScrollPane(input),
            JBScrollPane(output),
        ).apply { resizeWeight = 0.5 }

        add(split, BorderLayout.CENTER)
        add(JPanel().apply {
            add(runButton)
            add(interruptButton)
        }, BorderLayout.SOUTH)
    }

    init {
        runButton.addActionListener { run() }
        interruptButton.addActionListener { kernel?.interrupt() }
    }

    private fun run() {
        val code = input.text
        runButton.isEnabled = false
        interruptButton.isEnabled = true

        scope.launch {
            try {
                val client = ensureKernel() ?: return@launch

                client.execute(code)
                    .catch { e -> append("\n[transport error] ${e.message}\n") }
                    .collect { event -> append(render(event)) }
            } finally {
                withContext(Dispatchers.Main) {
                    runButton.isEnabled = true
                    interruptButton.isEnabled = false
                }
            }
        }
    }

    private suspend fun ensureKernel(): KernelClient? {
        kernel?.takeIf { it.isAlive() }?.let { return it }

        kernel?.let { Disposer.dispose(it) }

        val python = PythonInterpreterResolver.resolve(project.basePath)
        if (python == null) {
            append("No Python interpreter found. Checked .venv, venv, env, then PATH.\n")
            return null
        }
        if (!PythonInterpreterResolver.hasIpykernel(python)) {
            append("Found $python but ipykernel is missing.\nRun: $python -m pip install ipykernel\n")
            return null
        }

        append("Starting kernel: $python\n")
        return KernelClient(python).also {
            Disposer.register(this, it)
            it.start()
            kernel = it
        }
    }

    private fun render(event: ExecutionEvent): String = when (event) {
        is ExecutionEvent.Started -> "--- run ---\n"
        is ExecutionEvent.Stream -> event.text
        is ExecutionEvent.Result -> "${event.text}\n"
        is ExecutionEvent.DisplayData -> "[${event.mimeType}, ${event.data.length} bytes]\n"
        is ExecutionEvent.Error -> "${event.name}: ${event.value}\n"
        is ExecutionEvent.Completed -> "--- done ---\n\n"
    }

    private suspend fun append(text: String) = withContext(Dispatchers.Main) {
        output.append(text)
        output.caretPosition = output.document.length
    }

    override fun dispose() {
        scope.cancel()
        kernel = null
    }
}
