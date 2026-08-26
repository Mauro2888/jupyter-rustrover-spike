# AGENTS.md

Rules for anyone (human or agent) working on this repo.

## Commits

- Subject line, imperative, under 72 characters.
  Example: "Add kernel_info handshake for the iopub late-joiner".
- Body only if it needs to explain the *why*, not the *what* -- the diff
  already shows the what.
- Never "Co-Authored-By: Claude" or similar signatures.
- Never mention Claude, Anthropic, or AI tools in commit messages.
- One commit = one logical change. Don't bundle conceptually separate
  changes (e.g. a codec fix + a new test) into the same commit.
- Before every commit: `./gradlew build` must pass. Never commit broken
  code, not even temporarily.

## Technical debt

Known technical debt gets annotated as a comment in the code, near the
relevant spot -- not only in the docs. Whoever reads the file must be able
to see it without having to go dig through the docs.

## Project status

Spike to validate the ZMQ transport to a real Jupyter kernel from
Kotlin/IntelliJ Platform, without a Jupyter server, now turning into a
full port one module at a time (`jupyter-jetbrains-porting-plan.md`). So
far: `jupyter-domain` (notebook model, PR 1), `jupyter-application`
(`KernelGateway` port, use cases, `NotebookController` MVI with
`state`/`events`, PR 2 + PR 6), `jupyter-infrastructure`
(`JupyterKernelGateway` over real ZMQ, PR 3), `jupyter-platform`
(`IntellijNotebookRepository`, `JupyterFileEditorProvider`, native editors
for code cells via `NotebookEditorPanel`/`CodeCellView`, PR 4 + PR 5) plus
the root plugin module, which also bundles `jupyter-platform` alongside
`JupyterToolWindowFactory` -- the only two modules with an IntelliJ
Platform dependency.

**PR 3+5+6 wiring (not a numbered PR in the plan, precedes/enables PR
7/8)**: `JupyterFileEditor` now owns a real `NotebookController`, with a
real `JupyterKernelGateway` as `KernelGateway` -- kernel started lazily on
the first Run/Interrupt (never on file open), a per-cell Run button,
notebook-level Interrupt, an execution indicator, and a MINIMAL and
EXPLICITLY TEMPORARY output area (raw text from `controller.events`,
cleanly replaced by the JCEF renderer in PR 7). Verified manually in the
sandbox (not just automated tests): open, Run with real output, Interrupt
genuinely cutting off a `time.sleep()` in progress, close/reopen -- all
passed. Not yet done: cell editing wired to `UpdateCellSource`, saving,
JCEF rendering, output applied to the domain `Cell` (PR 7/8).

**Discovery from manual verification**: IntelliJ IDEA 2025.1 bundles a real
Jupyter plugin (id `intellij.jupyter`, `JupyterDSFileEditorProvider`, JCEF,
read-only without a subscription) that also accepts `.ipynb`. Both
providers use `FileEditorPolicy.HIDE_DEFAULT_EDITOR` (neither uses
`HIDE_OTHER_EDITORS`), so they coexist as separate tabs at the bottom of
the editor area -- ours is the one called "Jupyter Notebook". Not a bug,
but a discoverability issue worth keeping in mind: whoever opens an
`.ipynb` for the first time sees the bundled plugin's tab by default, not
ours. Not fixed, only annotated.

**Clickable links in output + Run All (not a numbered PR in the plan)**:
two features aimed at these notebooks' real use case (datasets, logs,
external API responses -- text with URLs in it, not charts or rich HTML),
chosen instead of pulling PR 7 forward. `CodeCellView` now uses an HTML
`JEditorPane` instead of `JTextArea` to make `http`/`https` URLs in output
clickable; any other scheme (`javascript:`, `file:`, `data:`...) stays
plain text both at rendering and -- second, independent barrier -- at
click time, because the output comes from an untrusted external
kernel/API. `NotebookIntent.ExecuteAll` (new) runs every CodeCell in
order, one at a time, stopping at the first one that produces an error
(`stop_on_error`, Jupyter's own default behavior, made explicit in code
instead of left implicit); Interrupt during Run All cancels the whole
sequence (`NotebookController.runAllJob`), not just the cell in flight.

**Cell editing and saving (not a numbered PR in the plan; closes the gap
left open by PR 4/PR 5)**: PR 4 planned saving ("save behavior is
deterministic", "no VFS writes on every keystroke") but never implemented
it; PR 5 created native Editors for CodeCells but left them without
wired-up editing. Three pieces, three commits:

1. Editing: `CodeCellView` has a `DocumentListener` with debounce (400ms of
   inactivity, not on focus loss -- Run/Run All/Interrupt are toolbar
   buttons reachable without ever leaving the Editor's focus) that
   dispatches `NotebookIntent.UpdateSource`.
   `NotebookController.handleUpdateSource` is a pure in-memory mutation
   (never `UpdateCellSource`, which would load+save against the repository
   on every call) with an explicit no-op guard if the source is unchanged
   -- the anti-recursion guard point 3 relies on.
2. Dirty flag + Save: `NotebookUiState.isDirty` (true after `UpdateSource`,
   false after `NotebookIntent.Save`, new) and `saveVersion` (a counter, to
   distinguish "nothing to save" from "a save just completed").
   `JupyterFileEditor.isModified()` now reads real `isDirty` and fires
   `PROP_MODIFIED` on transitions. **Not wired to native Ctrl+S/Cmd+S**:
   decompiled the bytecode of the action this platform's default keymap
   actually binds that shortcut to (`SaveAll`, not `SaveDocument` --
   verified in `keymaps/$default.xml`) and it only calls
   `FileDocumentManager.saveAllDocuments()`, which only touches `Document`s
   registered against a `VirtualFile`: CodeCells' never are, on purpose.
   An explicit "Save Notebook" button is the guaranteed mechanism; a local
   shortcut dynamically bound to the same key resolved from the active
   keymap is a second, best-effort attempt.
3. External changes: a `BulkFileListener` on `VirtualFileManager.VFS_CHANGES`
   reloads the notebook if the `.ipynb` changes outside the IDE and there
   is no pending local edit (otherwise it warns, never silently
   overwrites); a structural change to the file (cells added/removed/
   reordered) stays explicitly out of scope, warned about rather than
   ignored -- `NotebookEditorPanel` built cell views once (PR 5) and there
   was nowhere to put a new cell.

Declared out of scope: structural cell editing (needs a UI for it first)
and editing markdown/raw cells.

**(e1) -- reconstructable NotebookEditorPanel + a place for controls
(revised roadmap, section (e1), structural prerequisite for (c))**:
`NotebookEditorPanel` is no longer "built once and fixed" (PR5 debt) --
`updateCells(Notebook)` diffs against the already-rendered cell list and
only creates/disposes the `CodeCellView`s (native Editor included) for
cells actually added/removed, reusing the components of unchanged cells
instead of rebuilding everything (no-op if the `CellId` list hasn't
changed). `JupyterFileEditor` calls it on every emission of the
`NotebookController`'s StateFlow -- no UI yet *triggers* a change to the
cell list (that's (c)), but the panel now reacts correctly if one happens.
Agreed acceptance criterion -- a CYCLE test, not a single operation
(`NotebookEditorPanelLifecycleTest`, 30 insert/remove iterations):
`EditorFactory.getInstance().allEditors` returns exactly to the starting
count after every cycle, and the size of the Disposer tree (read via
reflection, no public API counts it) doesn't grow. A place for controls
made explicit without touching how it looks:
`JupyterFileEditor.notebookToolbar` (notebook-level) and
`CodeCellView.cellToolbar` (per-cell) are now named fields with a comment
about their future role -- they were already separate JPanels, just
unnamed. Explicitly OUT of scope here (deferred to (e2)): colors,
execution indicators, JBUI/JBColor, `ActionToolbar` vs `JButton`.

**(c) -- structural cell editing: insert, delete, move**: `NotebookIntent`
gained `InsertCell`/`DeleteCell`/`MoveCell`, same in-memory pattern as
`UpdateSource` (no repository, `isDirty = true`). New cell ids are a fresh
`UUID`, same precedent `NotebookMapper` already uses for nbformat cells
missing an id -- no dedicated `IdGenerator` port, none exists in this
codebase and nothing else needs one yet. `InsertCell.afterCellId == null`
inserts at the head; an id that isn't found (slightly stale UI state)
appends at the tail instead of throwing. `DeleteCell`/`MoveCell` on a cell
that's currently EXECUTING are an explicit no-op, not a silent error or an
automatic interrupt -- rejecting avoided a race with output still arriving
on `events` for a cell the UI would have already stopped rendering, and
there's no synchronous cancellation available at that point anyway.
Deleting the selected cell moves the selection to whichever cell slides
into its place (or the new last cell, or `null` if the notebook is now
empty) -- never a dangling `CellId`. `MoveCell` takes a direction (UP/
DOWN), not a target index -- matches the arrow-button UI the roadmap doc
itself recommends for (c), and a relative one-step move is trivially safe
at the list boundaries (a no-op) without extra validation. UI: `+ Code
Cell`/`+ Markdown Cell` in `notebookToolbar`, Delete/Up/Down in
`cellToolbar` (and the equivalent toolbar `MarkdownCellView` gained) --
`NotebookEditorPanel`'s existing id-based sync from (e1) already reused
`CodeCellView`s on reorder without any extra work, verified by a dedicated
test rather than assumed. Cycle-stress test (30 iterations of
InsertCell x2 + MoveCell + DeleteCell x2 through a real
`NotebookController`) and a real on-disk save/reload round-trip with a
structurally-edited notebook, both using the same "return exactly to
baseline" criterion as (e1)'s.

**(e2) -- visual pass on the notebook editor**: platform tokens instead of
invented values -- theme colors via `JBColor`/`JBUI.CurrentTheme`
(`Editor.BORDER_COLOR` for the separator between cells,
`Component.FOCUSED_BORDER_COLOR` for the selected cell,
`RunWidget.RUNNING_ICON_COLOR` for the execution indicator, all verified
against this pinned build's decompiled bytecode before use), borders via
`JBUI.Borders`/`JBUI.scale`, fonts via `UIUtil`. Each cell now lives in a
"frame" (owned by `NotebookEditorPanel`, not the cell view classes) with a
border that reflects default/selected/running state (running takes visual
priority). `CodeCellView` shows a Jupyter-style `[n]`/`[ ]`/`[*]` execution
label -- static except for the live "running" flag already tracked;
applying a fresh `execution_count` onto the domain `Cell` after a Run is
the streaming reducer's job (plan PR 8, not built), not something added
here. **Scroll fix (the trickiest part)**: the native Editor's own nested
scrollbar was disabled (`EditorEx.setVerticalScrollbarVisible`/
`setHorizontalScrollbarVisible`), soft wrap turned on so a long line never
needs horizontal scrolling, and the component hosting the Editor reports
the Editor's actual wrap-aware visual content height as its preferred size
(`Editor.offsetToVisualPosition`, not `Document.lineCount`, which is
wrap-unaware) -- a single scrollbar for the whole notebook now, verified
manually with a 34-cell notebook including a 40-line cell. Per-cell
controls (Run/Delete/Up/Down) are hidden by default and revealed on hover
or when the cell is selected (`HoverReveal`, new class, 150ms debounce so
moving the mouse between a cell's own toolbar/editor/output sub-components
doesn't flicker them off and back on). Selection is wired for the first
time here too (debt (c) left annotated): clicking a cell, or Tab-focusing
into its editor, dispatches `NotebookIntent.SelectCell` -- Tab-focus is
also how a keyboard-only user reaches a cell's hidden controls at all
(selecting it pins the toolbar visible, and the next Tab reaches it).
`+ Code Cell`/`+ Markdown Cell` now insert after the selected cell instead
of always at the tail, now that selection is real (falls back to the tail
when nothing is selected).

Next planned step: PR 7 (JCEF rendering -- the plan's first surface with
untrusted content, notebook HTML/JS, its first explicit security
requirement). Deliberately deferred past these features too: the clickable
link covers these notebooks' real use case without needing to open that
surface.

Concurrency debts resolved so far, both the same shape (a thread
monopolized by a blocking loop starving another task on the same
dispatcher): the late-joiner SUB's `Thread.sleep(300)` (PR 3, see README
"Known fragile points" and `JupyterKernelGateway.awaitKernelInfoReply()`),
and `interrupt()` never being delivered during an infinite loop because
`control` shared `execute()`'s thread (PR 3, fixed by isolating `control`
on its own dedicated dispatcher/thread).
