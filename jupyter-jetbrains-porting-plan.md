
/
Yupiter

Beta
Yupiter







Recents
Revisione architettura port progetto
just now
Instructions
Add instructions to tailor Claude’s responses

Context
1% of project capacity used

jupyter-jetbrains-porting-plan.md
1,254 lines

md



Scheduled
Set up recurring tasks for this project.

Notifications are turned off for Claude. Enable them in System Settings to get alerts when Claude finishes a task.
jupyter-jetbrains-porting-plan.md


> **Stato e priorità reali**: questo documento resta valido come target
> architetturale (moduli, dependency rules, decisioni chiave), ma la sua
> sezione 4 (PR Roadmap) riflette un caso d'uso generico ipotizzato prima
> di conoscere l'uso reale del plugin. Per cosa è stato fatto davvero, le
> deviazioni deliberate da questo piano, il debito tecnico tracciato, e la
> roadmap rivista secondo l'uso reale, vedi
> `jupyter-jetbrains-piano-stato-e-roadmap.md`.

Native JetBrains Jupyter Plugin — Architectural Porting Plan
1. Objective
Port the behavioral capabilities of vscode-jupyter into a native JetBrains plugin written entirely in Kotlin, targeting IntelliJ IDEA and RustRover.

The architecture must follow:

Domain-Driven Design
Clean Architecture
Ports & Adapters / Hexagonal Architecture
Kotlin coroutines and Flow
IntelliJ Platform lifecycle and concurrency rules
Native IntelliJ Editor instances for code cells
JCEF for rich/interactive outputs
Kotlin UI DSL 2 for settings and appropriate platform UI
Dynamic plugin lifecycle with strict Disposable ownership
The key architectural principle is:

The Jupyter domain must never depend on the IntelliJ Platform, Swing, JCEF, PSI, VFS, or JetBrains-specific APIs.

2. Architectural Target
text
                    ┌──────────────────────────────┐
                    │      JetBrains Plugin        │
                    │       IDEA / RustRover       │
                    └──────────────┬───────────────┘
                                   │
             ┌─────────────────────┼─────────────────────┐
             │                     │                     │
       IntelliJ UI             JCEF UI             Rust Adapter
             │                     │                     │
             └─────────────────────┼─────────────────────┘
                                   │
                         Application Layer
                                   │
          ┌────────────────────────┼────────────────────────┐
          │                        │                        │
   Notebook Use Cases       Kernel Use Cases        Execution Use Cases
          │                        │                        │
          └────────────────────────┼────────────────────────┘
                                   │
                              Domain Layer
                                   │
       ┌───────────────────────────┼───────────────────────────┐
       │                           │                           │
    Notebook                  KernelSession                 Output
    Aggregate                 Aggregate                     Model
       │                           │                           │
       └───────────────────────────┼───────────────────────────┘
                                   │
                                  Ports
                                   │
       ┌───────────────────────────┼───────────────────────────┐
       │                           │                           │
NotebookRepository          KernelGateway             ProcessLauncher
       │                           │                           │
       ▼                           ▼                           ▼
 IntelliJ VFS                   ZMQ                     OS Process
3. Module Structure
Recommended multi-module Gradle structure:

text
jupyter-jetbrains/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
│
├── jupyter-domain/
│   └── src/main/kotlin/...
│
├── jupyter-application/
│   └── src/main/kotlin/...
│
├── jupyter-infrastructure/
│   └── src/main/kotlin/...
│
├── jupyter-platform/
│   └── src/main/kotlin/...
│
├── jupyter-ui/
│   └── src/main/kotlin/...
│
├── jupyter-jcef/
│   └── src/main/kotlin/...
│
├── jupyter-plugin/
│   ├── src/main/kotlin/...
│   └── src/main/resources/META-INF/plugin.xml
│
└── jupyter-test-fixtures/
    └── src/test/resources/notebooks/...
Dependency direction:

text
domain
   ↑
application
   ↑
infrastructure

platform ──────┐
ui ────────────┼──> application
jcef ──────────┘

plugin
   ├── platform
   ├── ui
   ├── jcef
   └── infrastructure
domain must have zero IntelliJ dependencies.

4. PR Roadmap
PR 0 — Architecture & Gradle Foundation
Scope
Create the Gradle multi-module project and establish dependency boundaries.

DDD Components
No business entities yet.

Introduce:

module boundaries
architectural dependency rules
test fixtures module
IntelliJ SDK
Use IntelliJ Platform Gradle Plugin 2.x.

For a multi-module project:

root module → org.jetbrains.intellij.platform
submodules → org.jetbrains.intellij.platform.module
JetBrains documentation explicitly recommends this structure for multi-module plugin projects.

Acceptance Criteria
./gradlew build
./gradlew test
./gradlew verifyPlugin
sandbox IDE starts
IDEA target works
RustRover target strategy documented
jupyter-domain has no IntelliJ dependency
architecture dependency test passes
PR 1 — Jupyter Domain Model & .ipynb Parsing
Scope
Create the SDK-independent Jupyter domain model and JSON DTO/mapping layer.

Bounded Contexts
Initial contexts:

Notebook
Execution
Kernel
Output
Aggregate Roots
kotlin
Notebook
KernelSession
Entities
kotlin
Cell
CodeCell
MarkdownCell
RawCell
Value Objects
kotlin
@JvmInline
value class NotebookId(val value: String)

@JvmInline
value class CellId(val value: String)

@JvmInline
value class ExecutionCount(val value: Int)
Sealed Domain Types
kotlin
sealed interface Cell {
    val id: CellId
    val metadata: CellMetadata
    val source: Source
}

data class CodeCell(...) : Cell
data class MarkdownCell(...) : Cell
data class RawCell(...) : Cell
Outputs:

kotlin
sealed interface CellOutput

data class StreamOutput(...) : CellOutput
data class DisplayDataOutput(...) : CellOutput
data class ExecuteResultOutput(...) : CellOutput
data class ErrorOutput(...) : CellOutput
Persistence Boundary
Do NOT make the domain model itself the .ipynb serialization model.

Use:

text
NotebookJsonDto
CellJsonDto
OutputJsonDto
        ↓
NotebookMapper
        ↓
Notebook Aggregate
kotlinx.serialization belongs to the serialization/infrastructure boundary.

Ports
kotlin
interface NotebookRepository {
    suspend fun load(id: NotebookId): Notebook
    suspend fun save(notebook: Notebook)
}
IntelliJ SDK
None.

Testing
Fixtures:

text
empty.ipynb
python.ipynb
markdown.ipynb
outputs.ipynb
errors.ipynb
attachments.ipynb
malformed.ipynb
Tests:

valid notebook parsing
malformed JSON
missing optional fields
multiple cell types
rich outputs
attachments
round-trip normalization
PR 2 — Application Layer & Kernel Ports
Scope
Introduce use cases and asynchronous execution contracts.

Application Use Cases
kotlin
StartKernel
RestartKernel
InterruptKernel
ShutdownKernel
ExecuteCell
SaveNotebook
LoadNotebook
UpdateCellSource
ClearCellOutput
Kernel Port
kotlin
interface KernelGateway {
    suspend fun start(spec: KernelSpec): KernelId

    suspend fun interrupt(id: KernelId)

    suspend fun shutdown(id: KernelId)

    fun execute(
        id: KernelId,
        request: ExecuteRequest
    ): Flow<KernelMessage>
}
Execution Events
kotlin
sealed interface ExecutionEvent {
    data object Started : ExecutionEvent
    data class Stream(...) : ExecutionEvent
    data class DisplayData(...) : ExecutionEvent
    data class Result(...) : ExecutionEvent
    data class Error(...) : ExecutionEvent
    data object Completed : ExecutionEvent
}
Important DDD Rule
Notebook does not own KernelSession.

The notebook references execution context, but kernel lifecycle is a separate aggregate.

IntelliJ SDK
None in the domain/application contracts.

Testing
Use:

kotlin
FakeKernelGateway
Test:

text
Started
→ Stream
→ DisplayData
→ Result
→ Completed
No real process and no ZeroMQ in this PR.

PR 3 — Jupyter Kernel Transport Adapter
Scope
Implement the real Jupyter kernel communication infrastructure.

Infrastructure
text
jupyter-infrastructure/
└── kernel/
    ├── JupyterKernelGateway.kt
    ├── KernelProcessLauncher.kt
    ├── KernelConnectionFile.kt
    ├── ZmqChannel.kt
    ├── JupyterMessageCodec.kt
    └── KernelHeartbeat.kt
Protocol
Support:

shell
iopub
stdin
control
heartbeat
Architecture:

text
Jupyter Kernel
      ↓
     ZMQ
      ↓
JupyterMessageCodec
      ↓
KernelMessage
      ↓
Application
Never expose ZMQ types to the domain.

IntelliJ SDK
Only infrastructure/process integration where required.

Testing
Integration tests against a real local Jupyter/Python kernel:

text
execute("1 + 1")
→ execute_result = 2
Also test:

stdout/stderr
errors
interrupt
timeout
kernel crash
restart
malformed messages
rich display
heartbeat failure
PR 4 — .ipynb FileEditorProvider
Scope
Integrate .ipynb files with IntelliJ's editor infrastructure.

IntelliJ SDK
Implement:

kotlin
class JupyterFileEditorProvider : FileEditorProvider
Use:

FileEditorProvider
FileEditor
VirtualFile
Project
Disposable
Architecture
text
VirtualFile
    ↓
FileEditorProvider
    ↓
NotebookEditor
    ↓
Application Layer
    ↓
Notebook Aggregate
Do not make the UI directly mutate VirtualFile.

Acceptance Criteria
.ipynb opens in custom editor
unsupported files use normal editor
editor closes/disposes correctly
no VFS writes on every keystroke
save behavior is deterministic
reopening restores notebook state
PR 5 — Native Code Cell Editors
Scope
Render code cells using native IntelliJ editors.

IntelliJ SDK
Use:

kotlin
EditorFactory
Editor
EditorEx
Document
Avoid coupling application code to concrete EditorImpl.

UI Structure
text
NotebookEditorPanel
│
├── MarkdownCellView
├── CodeCellView
│   └── IntelliJ Editor
├── OutputView
├── CodeCellView
│   └── IntelliJ Editor
└── ...
Concurrency
UI operations:

kotlin
withContext(Dispatchers.EDT) {
    // create/update UI
}
Background work:

kotlin
withContext(Dispatchers.Default) {
    // CPU-bound work
}
Never use runBlocking from UI actions.

Lifecycle
Every native editor must have explicit ownership:

text
create
→ register with Disposable tree
→ use
→ dispose
Testing
multiple cells
insert/delete cells
reorder cells
edit source
undo/redo
editor disposal
project close
plugin unload/reload
PR 6 — Notebook MVI / UDF State Management
Scope
Introduce a single source of truth for notebook UI state.

State
kotlin
data class NotebookUiState(
    val notebook: Notebook,
    val selectedCell: CellId?,
    val executingCells: Set<CellId>,
    val kernelState: KernelUiState
)
Intent
kotlin
sealed interface NotebookIntent {
    data class ExecuteCell(val cellId: CellId) : NotebookIntent
    data class SelectCell(val cellId: CellId) : NotebookIntent
    data class UpdateSource(
        val cellId: CellId,
        val source: String
    ) : NotebookIntent

    data object Interrupt : NotebookIntent
}
State Flow
kotlin
class NotebookController {
    val state: StateFlow<NotebookUiState>

    fun dispatch(intent: NotebookIntent)
}
Flow:

text
User
 ↓
Intent
 ↓
Controller
 ↓
Use Case
 ↓
Domain
 ↓
StateFlow
 ↓
View
Testing
Use coroutine test utilities and verify:

state transitions
concurrent execution state
cancellation
kernel failures
output streaming
cell selection
PR 7 — JCEF Output Rendering
Scope
Render rich notebook outputs using JCEF.

IntelliJ SDK
Use:

kotlin
JBCefBrowser
with proper lifecycle management.

Output Renderers
text
MarkdownRenderer
HtmlRenderer
ImageRenderer
PlotRenderer
ErrorRenderer
TextRenderer
Port:

kotlin
interface OutputRenderer {
    fun supports(output: CellOutput): Boolean
    suspend fun render(output: CellOutput): RenderedOutput
}
Architecture
text
CellOutput
   ↓
OutputRenderer
   ↓
RenderedOutput
   ↓
JcefOutputView
IPC
Kotlin → JS:

text
renderOutput
updateOutput
disposeOutput
JS → Kotlin:

text
ready
resize
openLink
requestResource
Use versioned, explicit messages.

Security
Notebook HTML/JS is untrusted.

Required:

strict CSP
controlled origins/schemes
controlled resource handlers
no arbitrary filesystem access
no generic JavaScript → JVM bridge
no unrestricted navigation
explicit URL policy
output size/resource limits
Testing
Markdown
HTML
PNG/JPEG base64
SVG
errors
interactive plots
resize
browser disposal
malicious HTML/JS
navigation restrictions
PR 8 — Streaming Output & Renderer Lifecycle
Scope
Separate kernel streaming from UI rendering.

Architecture:

text
Kernel
 ↓
Flow<ExecutionEvent>
 ↓
OutputStateReducer
 ↓
StateFlow
 ↓
JCEF / native output views
Example:

text
print("hello")
wait(5)
print("world")
must update the output incrementally.

Testing
multiple stream events
interleaved stdout/stderr
display data
repeated output updates
cancellation
browser recreation
kernel restart
PR 9 — RustRover Integration
Scope
Add Rust-specific support without coupling the core plugin to RustRover.

Principle
Core:

text
jupyter-core
Optional integration:

text
rust integration
The core plugin must remain usable in IntelliJ IDEA without Rust-specific dependencies.

Domain
A cell is simply:

text
CodeCell(language = rust)
The domain must not reference Rust PSI.

Adapter
kotlin
interface LanguageEditorAdapter {
    fun supports(language: CellLanguage): Boolean
    fun configure(editor: Editor, context: EditorContext)
}
Implementation:

text
RustLanguageEditorAdapter
IntelliJ SDK
Potential integration points:

Rust language/plugin APIs
PSI
syntax highlighting
editor infrastructure
code insight where supported
Avoid coupling the generic notebook editor to Rust-specific implementation classes.

Acceptance Criteria
In RustRover:

Rust cell recognized as Rust
syntax highlighting
code insight where supported
PSI-aware integration where feasible
execution remains mediated through KernelGateway
In IntelliJ IDEA:

core notebook functionality works
Rust-specific integration is absent unless the required Rust plugin is available
PR 10 — Dynamic Plugin Lifecycle & Leak Hardening
Scope
Guarantee clean plugin unload/reload and project lifecycle behavior.

Ownership Tree
text
Project Disposable
│
├── NotebookManager
│   ├── CoroutineScope
│   ├── KernelSessions
│   ├── Editors
│   └── Flow subscriptions
│
└── JCEF resources
Every long-lived resource must have an owner
coroutine
Flow collection
Editor
JCEF browser
listeners
process handler
kernel session
message connection
timer
Testing
project open/close
editor open/close
kernel start/stop
plugin unload
plugin reload
repeated notebook opening
JCEF recreation
cancellation propagation
No orphan coroutine or browser instance may remain after disposal.

PR 11 — Settings & Tool Window
Scope
Add configuration and operational UI.

UI DSL 2
Use Kotlin UI DSL 2 for:

settings
dialogs
simple forms
Avoid forcing UI DSL into notebook rendering itself.

Settings
text
Jupyter
├── Default Kernel
├── Jupyter executable
├── Server URL
├── Connection timeout
├── Output size limits
└── Security settings
Tool Window
Use appropriate IntelliJ platform/Swing components where notebook-style UI is more appropriate than UI DSL.

Testing
settings persistence
validation
defaults
invalid executable/server configuration
UI disposal
PR 12 — Compatibility Matrix & Release Hardening
Scope
Final verification for supported JetBrains IDEs.

Compatibility Matrix
Capability	IntelliJ IDEA	RustRover
.ipynb	Yes	Yes
Markdown	Yes	Yes
Jupyter kernel	Yes	Yes
Native code cells	Yes	Yes
JCEF outputs	Yes	Yes
Rust cells	Optional	Yes
Rust syntax	Optional	Yes
Rust code insight	Optional	Yes
Dynamic reload	Yes	Yes
CI
Required checks:

text
./gradlew test
./gradlew testIde
./gradlew testIdeUi
./gradlew verifyPlugin
./gradlew buildPlugin
Also test:

clean installation
upgrade
uninstall
plugin unload/reload
IDEA
RustRover
multiple OS targets if supported
5. Domain Model Summary
Notebook Aggregate
text
Notebook
├── NotebookId
├── Metadata
└── Cells
    ├── CodeCell
    ├── MarkdownCell
    └── RawCell
Kernel Aggregate
text
KernelSession
├── KernelId
├── KernelSpec
├── KernelState
└── ConnectionInfo
Execution
text
Execution
├── ExecutionId
├── CellId
├── ExecutionCount
├── ExecutionState
└── Outputs
Execution can be modeled as an application/domain concept without making it part of the Notebook aggregate if that better matches the lifecycle semantics.

6. Ports
Core ports should include:

kotlin
interface NotebookRepository

interface KernelGateway

interface KernelProcessLauncher

interface Clock

interface IdGenerator

interface OutputRenderer

interface ResourceResolver

interface NotebookSerializer
IntelliJ implementations belong outside the domain:

text
IntellijNotebookRepository
IntellijProcessLauncher
IntellijResourceResolver
JcefOutputRenderer
7. Dependency Rules
Strict rules:

text
DOMAIN
  ❌ IntelliJ
  ❌ Swing
  ❌ JCEF
  ❌ PSI
  ❌ VFS
  ❌ Editor
  ❌ VirtualFile

APPLICATION
  ❌ IntelliJ UI
  ❌ JCEF
  ❌ PSI
  ❌ Swing

INFRASTRUCTURE
  ✅ Jupyter protocol
  ✅ ZMQ
  ✅ process management
  ✅ serialization

PLATFORM
  ✅ IntelliJ SDK
  ✅ VFS
  ✅ Editor
  ✅ Disposable
  ✅ actions

JCEF
  ✅ JBCefBrowser
  ✅ JCEF lifecycle
  ❌ domain dependencies

RUST INTEGRATION
  ✅ Rust plugin APIs
  ✅ PSI
  ❌ core domain Rust dependencies
8. Key Architectural Decisions
Do not clone vscode-jupyter
Use the existing project as the behavioral reference, not as the architectural blueprint.

VS Code Notebook APIs, Monaco, WebView and IntelliJ Editor APIs have different lifecycle and extension models.

The port should preserve behavior while redesigning the infrastructure around IntelliJ Platform concepts.

Do not use EditorImpl as a contract
Prefer:

kotlin
Editor
EditorEx
EditorFactory
Document
and isolate implementation-specific APIs.

Do not make the Jupyter JSON model the Domain Model
Use:

text
JSON DTO
 ↓
Mapper
 ↓
Domain
Do not put Kernel inside Notebook
Notebook and KernelSession have different lifecycles.

Do not couple Rust to the core plugin
RustRover support should be an adapter/integration layer.

Do not let JCEF become the notebook UI
JCEF is for rich/interactive output.

Native IntelliJ editors remain responsible for code cells.

9. Final Target Architecture
text
                    JetBrains Platform
                           │
        ┌──────────────────┼──────────────────┐
        │                  │                  │
    FileEditor          Native Editor        JCEF
        │                  │                  │
        └──────────────────┼──────────────────┘
                           │
                     Notebook UI
                           │
                      StateFlow
                           │
                       MVI/UDF
                           │
                  Application Use Cases
                           │
        ┌──────────────────┼──────────────────┐
        │                  │                  │
     Notebook           Execution          Kernel
      UseCases           UseCases           UseCases
        │                  │                  │
        └──────────────────┼──────────────────┘
                           │
                        Domain
                           │
          ┌────────────────┼────────────────┐
          │                │                │
       Notebook       KernelSession      Output
       Aggregate       Aggregate          Model
          │                │                │
          └────────────────┼────────────────┘
                           │
                           Ports
                           │
       ┌───────────────────┼───────────────────┐
       │                   │                   │
   IntelliJ VFS           ZMQ              Process
       │                   │                   │
       ▼                   ▼                   ▼
   JetBrains          Jupyter Kernel       OS Runtime
10. Definition of Done
The project is considered architecturally complete when:

 Domain has zero IntelliJ dependencies
 Application layer depends only on domain/ports
 IntelliJ SDK is isolated in adapters
 .ipynb opens through FileEditorProvider
 code cells use native IntelliJ editors
 Markdown/rich outputs use JCEF
 kernel communication is asynchronous
 execution uses Flow
 UI state uses StateFlow
 all UI mutations respect EDT
 all resources belong to a Disposable hierarchy
 plugin unload/reload works
 IDEA is supported
 RustRover is supported
 Rust integration is optional from the core architecture
 JCEF content is sandboxed
 integration tests execute real kernels
 plugin verification passes
 no architecture dependency violations exist
11. Reference Baseline
The build plan should track the current IntelliJ Platform Gradle Plugin 2.x documentation and version rather than hard-coding an obsolete version.

At the time of this plan, the official JetBrains documentation lists IntelliJ Platform Gradle Plugin 2.18.1 as current. The 2.x plugin requires Gradle 9.0 and Java 17+; newer IntelliJ Platform releases may impose higher runtime/toolchain requirements, so the exact target IDE version should be pinned explicitly in gradle.properties.

Official references:

IntelliJ Platform Gradle Plugin 2.x documentation
IntelliJ Platform Gradle Plugin multi-module documentation
IntelliJ Platform plugin configuration documentation
The plan should be revalidated against the selected target IDE version before PR 0 is merged.


