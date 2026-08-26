# Jupyter Spike — kernel execution inside JetBrains IDEs

Spike to validate the riskiest part of the port: **talking directly to a
Jupyter kernel from Kotlin, over ZMQ, without a Jupyter server**.

This isn't the plugin. It's the proof that the transport works.

## What it does

A ToolWindow with Python input and streaming output. On the first Run:

1. finds a Python interpreter (`.venv` → `venv` → `env` → `PATH`)
2. checks that `ipykernel` is installed
3. allocates 5 ports and writes a connection file
4. launches `python -m ipykernel_launcher -f <file>`
5. connects to the shell / iopub / control channels
6. sends `execute_request` and turns iopub into a `Flow<ExecutionEvent>`

No `jupyter lab`, no token, no `localhost:8888`.

## Requirements

- JDK 21
- Gradle 9.0+ (use the wrapper once generated)
- A Python with `ipykernel`:

```bash
python3 -m pip install ipykernel
```

## Build

```bash
gradle wrapper --gradle-version 9.0
./gradlew runIde
```

In the sandbox: **View → Tool Windows → Jupyter Spike**.

## Verifying on RustRover

`plugin.xml` only depends on `com.intellij.modules.platform`, so the
artifact is installable anywhere. To confirm:

```bash
./gradlew buildPlugin
```

then in RustRover: *Settings → Plugins → ⚙ → Install Plugin from Disk* and
pick `build/distributions/jupyter-rustrover-spike-0.1.0.zip`.

To run the sandbox directly against RustRover, change in
`gradle.properties`:

```properties
platformType = RR
platformVersion = 2025.1.3
```

## What it does now (beyond the ToolWindow)

Opening an `.ipynb` (bottom tab **"Jupyter Notebook"** -- IntelliJ 2025.1
also bundles its own Jupyter plugin that accepts `.ipynb`, so you'll see
two tabs, see "Known fragile points"):

- a native IntelliJ editor for every code cell (not plain text), auto-sized
  to its content -- one scrollbar for the whole notebook, not one per cell
- **Run** per cell, **Run All** and **Interrupt** at the notebook level
- **structural editing**: `+ Code Cell`/`+ Markdown Cell` (insert after the
  selected cell, or at the tail if nothing is selected), Delete/Up/Down per
  cell -- structural changes are pure in-memory mutations, same "no
  repository, dirty flag" pattern as source editing; deleting or moving a
  cell that's currently executing is an explicit no-op, not silently
  applied
- **cell selection**: clicking a cell, or Tab-focusing into its editor,
  selects it -- shown with a highlighted border, and drives where a new
  cell gets inserted
- kernel started lazily on the first Run/Run All/Interrupt, never on file
  open
- a clear per-cell execution indicator (border + `[n]`/`[ ]`/`[*]` label,
  Jupyter-style) -- `[*]` while running, `[n]`/`[ ]` otherwise (applying a
  fresh `execution_count` after a Run is PR 8's streaming-reducer work, not
  done here)
- per-cell Run/Delete/Up/Down controls are hidden by default and appear on
  hover or when the cell is selected (also reachable by keyboard: Tab into
  a cell's editor selects it and reveals its controls)
- a MINIMAL and EXPLICITLY TEMPORARY output area under each cell (raw
  text, replaced by the JCEF renderer in PR 7, not incrementally) -- the
  only formatting applied is recognizing `http`/`https` URLs and making
  them clickable; see "Links in output" below
- **Run All**: runs every CodeCell in the notebook in order, one at a time,
  stopping at the first one that produces an error (`stop_on_error`,
  Jupyter's own default behavior, not an arbitrary choice made here).
  Interrupt during Run All stops the whole sequence, not just the cell in
  flight
- **editing a CodeCell's source**, wired to the in-memory notebook (400ms
  debounce, not a dispatch per keystroke)
- **Save Notebook** (explicit button) persists to disk; the notebook shows
  as "modified" to the IDE until saved. Native Ctrl+S/Cmd+S does NOT reach
  saving (see "Saving" below) -- a local shortcut on the same key from the
  keymap is a best-effort attempt, the button is the only guaranteed
  mechanism
- if the `.ipynb` changes outside the IDE, it reloads automatically when
  there's no pending local edit; if there is one, it's never overwritten --
  a warning appears instead
- adapts to the IDE's light/dark theme via platform color/border/font
  tokens, not hardcoded values

### Links in output

Output from these notebooks (real datasets, logs, external API responses)
is often text with URLs in it, not charts or rich HTML -- hence making
URLs in the output area clickable instead of pulling JCEF forward
(deferred, PR 7, see below). Only `http`/`https` become clickable links;
any other scheme (`javascript:`, `file:`, `data:`, etc.) stays plain text,
both at render time and -- as an independent, second control -- at click
time, because the output comes from an external kernel/API this plugin
doesn't control.

### Saving

The IDE's default Ctrl+S/Cmd+S doesn't reach notebook saving: the action
this pinned platform's default keymap actually binds that shortcut to
(`SaveAll`, verified by decompiling the bytecode and the default keymap,
not `SaveDocument` as one might assume) calls
`FileDocumentManager.saveAllDocuments()`, which only saves `Document`s
registered against a `VirtualFile` -- CodeCells' never are, on purpose
(the source lives in the domain model, not on disk, until an explicit
save). The **Save Notebook** button is therefore the only guaranteed
saving mechanism; a local shortcut dynamically bound to the same key from
the active keymap is a second, best-effort attempt, not a guarantee.

## What it does NOT do (on purpose)

- editing markdown/raw cell content (only a CodeCell's source is editable;
  markdown/raw cells can be inserted/deleted/moved, just not edited in
  place)
- reloading a notebook that changed externally in a structural way (cells
  added/removed/reordered outside the IDE) -- shows a warning instead;
  there is no `NotebookIntent` yet for reloading a structurally different
  notebook from disk, only for the same-cell-list case
- JCEF rendering (images are only counted, not shown) -- deliberately
  deferred past these features too: these notebooks' output is text with
  URLs, not charts or rich HTML, so the clickable link covers the real use
  case without needing to open the plan's first surface of untrusted
  content (HTML/JS)
- output applied to the domain `Cell` (the stream exists, but doesn't touch
  the model yet -- that's a real reducer, PR 8)

All of this is PR 7–8 of the plan.

## Modules

The porting plan (`jupyter-jetbrains-porting-plan.md`) is being built on
top of this spike, one Gradle module at a time:

| Module | PR | Contents |
|---|---|---|
| `jupyter-domain` | PR 1 | Pure domain model (`Notebook`, `Cell`, `CellOutput`), nbformat DTOs, `NotebookRepository` (port) |
| `jupyter-application` | PR 2, PR 6 | `KernelGateway` (port), use cases, `ExecutionEvent`, `NotebookController` MVI (`state`/`events`) |
| `jupyter-infrastructure` | PR 3 | `JupyterKernelGateway` (real ZMQ), `ConnectionInfo`, `MessageCodec`, `PythonInterpreterResolver` |
| `jupyter-platform` | PR 4, PR 5 | `IntellijNotebookRepository`, `JupyterFileEditorProvider`, `NotebookEditorPanel`/`CodeCellView` (native editors) |
| (root, plugin module) | — | `JupyterToolWindowFactory`, PR3+5+6 wiring in `JupyterFileEditor`, `plugin.xml` -- root and `jupyter-platform` are the only modules with an IntelliJ Platform dependency |

`jupyter-domain`/`jupyter-application`/`jupyter-infrastructure` never
depend on IntelliJ Platform or Swing (verified by a grep-based
`ArchitectureTest` in each) and build/test standalone.

## Known fragile points

- **Port race**: ports are closed before the kernel reopens them.
  Standard practice (`jupyter_client` does the same) but occasionally
  flaky. Not fixed yet.
- **SUB late joiner -- FIXED (PR 3)**: there used to be a `Thread.sleep(300)`
  after iopub's connect. Replaced with a real handshake in
  `JupyterKernelGateway.awaitKernelInfoReply()`: sends `kernel_info_request`
  on the shell channel and waits for both the shell reply and the matching
  `status: idle` on iopub. Shell alone isn't enough (it only proves the
  process is alive, not that the SUB subscription has propagated) --
  measured: it still hung about 1 in 3 times. The iopub confirmation can
  itself be lost to the same late-joiner effect, so the handshake resends
  `kernel_info_request` every 250ms until it observes a busy/idle bracket
  for the current attempt. Verified over 15 consecutive runs of the
  integration suite: 0 failures (was 7/20 with no wait, 2/20 with the fixed
  sleep).
- **`kotlinx-serialization-json`**: declared as `implementation` in
  `jupyter-infrastructure`. If a `NoSuchMethodError` shows up at runtime,
  switch it to `compileOnly` — the platform already bundles a version.
- **`kotlinx-coroutines` must never be declared in the plugin module**: the
  platform provides it. `jupyter-application`/`jupyter-infrastructure`
  declare it for real (they need to build standalone); the plugin module
  excludes that transitive dependency in its own `build.gradle.kts` to
  avoid two copies at runtime.
- **Platform version**: `2025.1.3` is a placeholder. Verify it before the
  first build.
- **Bundled Jupyter plugin in IntelliJ 2025.1**: id `intellij.jupyter`,
  registers `JupyterDSFileEditorProvider` for `.ipynb` (JCEF, read-only
  without a subscription). Discovered during manual sandbox verification,
  not by automated tests -- both accept the same file, and both use
  `FileEditorPolicy.HIDE_DEFAULT_EDITOR` (not `HIDE_OTHER_EDITORS`), so
  they coexist as separate tabs at the bottom. Opening an `.ipynb` for the
  first time shows the bundled plugin's tab by default, not ours ("Jupyter
  Notebook") -- you need to click the right tab. Not fixed, only annotated:
  if it becomes a real problem, a `<fileEditorProvider order="first">` (or
  checking whether the bundled one can be disabled in the sandbox) is the
  next thing to try.

## Git

```bash
git init
git add .
git commit -m "spike: Jupyter kernel transport over ZMQ"
git remote add origin git@github.com:<your-user>/<repo>.git
git push -u origin main
```
