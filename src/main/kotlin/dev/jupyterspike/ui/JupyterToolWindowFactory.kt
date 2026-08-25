package dev.jupyterspike.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.application.usecase.ExecuteCell
import dev.jupyterspike.application.usecase.InterruptKernel
import dev.jupyterspike.application.usecase.StartKernel
import dev.jupyterspike.infrastructure.kernel.JupyterKernelGateway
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
 *
 * Talks to the kernel through jupyter-application's KernelGateway port
 * (JupyterKernelGateway underneath) instead of a plugin-local client; see
 * jupyter-jetbrains-porting-plan.md, PR 3.
 */
private class JupyterSpikePanel(project: Project) : Disposable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val gateway = JupyterKernelGateway(projectBasePath = project.basePath)
    private val startKernel = StartKernel(gateway)
    private val interruptKernel = InterruptKernel(gateway)
    private val executeCell = ExecuteCell(gateway)

    // KernelGateway has no isAlive() query (see the port in jupyter-
    // application) -- a dead kernel is detected from the event stream itself
    // (ExecutionEvent.Error("KernelDied", ...), see render()) and clears this
    // so the next Run starts a fresh one, same end-user behavior as before.
    private var kernelId: KernelId? = null

    private val input = JTextArea("print('hello from the kernel')\n1 + 1\n").apply {
        border = JBUI.Borders.empty(8)
    }
    private val output = JTextArea().apply {
        isEditable = false
        border = JBUI.Borders.empty(8)
    }

    private val runButton = JButton("Run")
    private val interruptButton = JButton("Interrupt").apply { isEnabled = false }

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
        Disposer.register(this, Disposable { gateway.close() })
        runButton.addActionListener { run() }
        interruptButton.addActionListener {
            val id = kernelId ?: return@addActionListener
            scope.launch { interruptKernel(id) }
        }
    }

    private fun run() {
        val code = input.text
        runButton.isEnabled = false
        interruptButton.isEnabled = true

        scope.launch {
            try {
                val id = ensureKernel() ?: return@launch

                executeCell(id, ExecuteRequest(code))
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

    private suspend fun ensureKernel(): KernelId? {
        kernelId?.let { return it }

        append("Starting kernel...\n")
        return try {
            startKernel(KernelSpec(name = "python3")).also { kernelId = it }
        } catch (e: Exception) {
            append("Failed to start kernel: ${e.message}\n")
            null
        }
    }

    private fun render(event: ExecutionEvent): String = when (event) {
        is ExecutionEvent.Started -> "--- run ---\n"
        is ExecutionEvent.Stream -> event.text
        is ExecutionEvent.Result -> "${event.text}\n"
        is ExecutionEvent.DisplayData -> "[${event.mimeType}, ${event.data.length} bytes]\n"
        is ExecutionEvent.Error -> {
            if (event.name == "KernelDied") kernelId = null
            "${event.name}: ${event.value}\n"
        }
        is ExecutionEvent.Completed -> "--- done ---\n\n"
    }

    private suspend fun append(text: String) = withContext(Dispatchers.Main) {
        output.append(text)
        output.caretPosition = output.document.length
    }

    override fun dispose() {
        scope.cancel()
        kernelId = null
    }
}
