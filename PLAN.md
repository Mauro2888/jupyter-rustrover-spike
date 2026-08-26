# Real status and revised roadmap

Document alongside `jupyter-jetbrains-porting-plan.md`, not a rewrite of it.

## Why a companion document instead of rewriting the plan

`jupyter-jetbrains-porting-plan.md` is an architectural target (modules,
dependency rules, DDD, key decisions) written before the plugin's real
usage was known. Its sections 1-3 and 5-9 (module structure, dependency
rules, architectural decisions, final target) remain valid and need no
change: nothing done so far has contradicted them. What aged badly is
section 4 (PR Roadmap): the order and priorities in there assumed a
generic use case ("full port of vscode-jupyter"), not the real one (see
below). Rewriting the whole 1254-line document to update one section would
have lost the still-valid part in the noise. A companion document, in
English like the rest of the repo's docs (README/AGENTS.md), keeps
"target architecture" (the original plan, stable) separate from "real
status + real priorities" (here, updated more often). The original plan
now just has one line pointing here.

## Confirmed real usage

Priority criterion for this whole document:

- Python notebooks that call internal backends and external APIs
- output = text with URLs in it (Temporal workflows, dashboards), NOT
  charts or rich HTML
- switching between staging/production/test environments, token login
- state passes between cells (persistent namespace), step-by-step execution
- target: RustRover, where JetBrains' Python plugin isn't available
- single user for now, not public distribution

Most important direct implication: JCEF (rich output rendering, the
original plan's PR7) isn't the priority the original plan assumed. See
below.

## Status of the work: what was done, in what order

The plan numbers PR 0-12. The real order executed is close to that, with
explicit deviations (next section). Timeline:

| Phase | Key commit | Contents |
|---|---|---|
| Pre-plan spike | `040bd21` | ZMQ transport to a real kernel, ToolWindow -- proof the transport works, not yet ports/adapters |
| PR 1 | `0414604` | `jupyter-domain`: notebook model, nbformat DTOs, `NotebookRepository` (port) |
| PR 2 | `32a14b2` | `jupyter-application`: `KernelGateway` (port), use cases, `ExecutionEvent` -- **deviation**: `KernelId`/`KernelSpec` end up here, not in `jupyter-domain` per the plan (see below) |
| PR 3 | `639050f`, `ac548c4`, `e91e079`, `e74907b` | `jupyter-infrastructure`: `JupyterKernelGateway` over real ZMQ, `kernel_info` handshake for the iopub late-joiner, fix for `control` channel starvation during `Interrupt` |
| PR 4 | `0366a84`, `543ad2d`, `4b0b8ff`, `66e6c03`, `bad6042` | `jupyter-platform`: `IntellijNotebookRepository`, `JupyterFileEditorProvider` -- `NotebookId`=path debt tracked explicitly, fix for parsing `source` as a line array |
| PR 5 | `f4c1664`, `29aa8fc`, `c1de01d`, `776eb27` | `NotebookEditorPanel`/`CodeCellView`/`MarkdownCellView`, native IntelliJ editors for CodeCells, EDT dispose tests |
| PR 6 | `b23509d`, `b92254a`, `6260876` | `NotebookController` MVI (`state`/`events`), `NotebookUiState`, `NotebookIntent` |
| PR3+5+6 wiring | `c73e7c2`, `b60a2f1`, `2c05788`, `0b5757d` | Not a numbered PR: connects native editors + controller + real kernel gateway in `JupyterFileEditor`. Output MINIMAL and EXPLICITLY TEMPORARY (raw text) |
| Clickable links + Run All | `9142377`, `e576749` | Not a numbered PR -- **deliberate deviation from PR7**: `http`/`https` URLs clickable in output instead of JCEF (motivated by real usage: text with URLs, not rich HTML) + sequential execution with `stop_on_error` |
| Editing + saving + external reload | `3c4df98`, `73a4ab4`, `683892b` | Not a numbered PR -- closes the gap left open by PR4 (saving planned, never done) and PR5 (native editors created but with no editing wired up) |
| (e1) -- reconstructable panel + control placement | `e767a38`, `9b86e48` | Not a numbered PR -- `NotebookEditorPanel.updateCells` re-syncs the panel against a new `Notebook` snapshot instead of building once and staying fixed; `notebookToolbar`/`cellToolbar` named as the defined home for future controls |
| (c) -- structural cell editing | `62aff8f`, `d9c67ce`, `67ed702` | `NotebookIntent.InsertCell`/`DeleteCell`/`MoveCell`, UI controls (`+ Code Cell`/`+ Markdown Cell`, Delete/Up/Down), cycle-stress + on-disk round-trip tests |
| (e2) -- visual pass | `ec4a499`, `fbfc7b1` | Platform color/border/font tokens, per-cell frame with selected/running border, Jupyter-style execution label, scroll fix (single scrollbar, wrap-aware auto-height), cell selection wired to click/Tab-focus, hover-based control discoverability |

PR 0 (multi-module Gradle + `ArchitectureTest` as a standalone step) was
never done as a phase on its own: the first real commit is already PR 1
(`jupyter-domain`), and the grep-based `ArchitectureTest` was added module
by module, incrementally, not all at once at the start. No practical
impact -- the end result (modules with verified dependency rules) is the
same -- but worth noting for anyone looking for a "PR 0" commit that
doesn't exist.

## Deviations from the original plan

1. **`KernelId`/`KernelSpec`/`KernelGateway`/`KernelMessage`/
   `ExecuteRequest`/`ExecutionEvent` live in `jupyter-application`, not
   `jupyter-domain`.** The plan (§5 Domain Model Summary, §6 Ports) lists
   them conceptually in the domain, alongside `Notebook`
   (`KernelSession` as the Kernel Aggregate). `KernelId.kt` carries an
   explicit comment: "Lives here, not in jupyter-domain, because this PR
   is scoped to not touch jupyter-domain... Moving it there is future
   work, not a judgment call being made here." Never moved since PR2.
   Doesn't block anything functional today; only affects architectural
   purity relative to the plan. Not included in the revised roadmap below
   because no real work depends on it -- to be done only if and when it's
   actually needed (e.g. a second domain consumer that shouldn't know
   about `jupyter-application`).
2. **PR7 (JCEF) deliberately deferred further than originally planned**,
   replaced by clickable links in output (see table above). Confirmed real
   usage (output = text with URLs, not charts/HTML) makes JCEF a low-return
   investment relative to its cost (the plan's first surface of untrusted
   content, CSP, resource handler, sandboxing). Not removed from the
   roadmap -- see PR 7 in the original plan -- just postponed.
3. **Structural cell editing was never addressed until (c) below.** PR5
   explicitly excluded it from its own scope ("Cell insertion/
   deletion/reordering is explicitly OUT OF SCOPE"). Not picked up by any
   subsequent work until (c).
4. **Some ports listed in the plan (§6) don't exist as explicit ports**:
   `KernelProcessLauncher` exists but as a concrete class in
   `jupyter-infrastructure`, not an interface; `Clock`,
   `IdGenerator`, `OutputRenderer`, `ResourceResolver`,
   `NotebookSerializer` were never created. Not a debt -- these are ports
   that are only needed once the work that would use them arrives
   (`OutputRenderer` is PR7/JCEF, `Clock`/`IdGenerator` are for
   deterministic tests that haven't been written yet). Noted here because
   whoever reads the plan and looks for those files won't find them, and
   should know why.

## Technical debt (single registry)

Collected from scattered code comments and the README's "Known fragile
points", here in one place.

### Open

- **`NotebookId` = the file's absolute path** (`IntellijNotebookRepository.kt`).
  Renaming/moving the file, or opening the same notebook from a different
  machine/project, silently breaks resolution (`resolve()` throws "no such
  notebook file"). Fine for the current scope (single-repository,
  single-project, single user) -- will need a real stable id
  (`VirtualFile.getUrl()` tracked through IntelliJ's own rename/move
  eventing, or a project-relative path) if/when a multi-project case shows
  up.
- **`source` round-trip: array→string, always.** nbformat allows `source`
  as either a string or an array of per-line strings (most notebooks saved
  by real Jupyter use the array form). This codebase normalizes on read and
  ALWAYS writes the string form on save, regardless of the original form --
  intentional (nbformat doesn't require preserving which form it was), but
  a practical consequence worth remembering: the first save of a notebook
  originally in array form rewrites `source`'s form for every cell,
  producing a large git diff even with zero real content changes.
- **shell/iopub starvation under concurrent cell execution on the same
  kernel** (`JupyterKernelGateway.kt`). The `control` channel has its own
  dedicated thread specifically to fix "Interrupt does nothing" during a
  running cell. `shell` and `iopub` still share one thread -- fine today
  because only one cell executes at a time per session. If/when concurrent
  execution of multiple cells on the same kernel arrives, it needs the same
  treatment (a dedicated thread or a non-blocking queue) to prevent a
  queued `execute_request` from starving behind another cell's poll loop --
  the same shape of starvation already fixed for `interrupt()`, on a
  different socket. Nothing in the revised roadmap introduces concurrent
  cell execution, so not urgent, but worth remembering if that need
  emerges.
- **Native Ctrl+S/Cmd+S doesn't reach saving the notebook.** Verified via
  decompiled bytecode: the action this pinned platform's default keymap
  binds that shortcut to is `SaveAll`, not `SaveDocument`, and it only
  calls `FileDocumentManager.saveAllDocuments()`, which saves only
  `Document`s registered against a `VirtualFile` -- CodeCells' aren't, on
  purpose. An explicit "Save Notebook" button is the guaranteed mechanism
  today; a best-effort local shortcut already exists but doesn't cover
  every focus state. Point (d) of the revised roadmap.
- **UI polish gaps remain** -- (e2) covered platform tokens, cell
  structure, scroll, selection, and control discoverability. Icon-only
  controls are now (f)'s scope (see the roadmap entry), not open anymore.
  Still deliberately left out: real `ActionToolbar` in place of a plain
  `JButton` with an icon (see (f)'s own note on that trade-off),
  execution-indicator components more idiomatic than a colored border
  (`AnimatedIcon`/`JBLoadingPanel`), and scroll virtualization for very
  long notebooks (not measured to be a real problem yet -- see (e2)'s own
  entry below). Not urgent, no roadmap letter assigned; revisit only if
  real usage shows a need.
- **ZMQ port race**: ports closed before the kernel reopens them. Standard
  practice (`jupyter_client` does the same) but occasionally flaky. Not
  fixed.
- **Discoverability**: IntelliJ 2025.1 bundles its own Jupyter plugin
  (`intellij.jupyter`) which also accepts `.ipynb`; both providers use
  `HIDE_DEFAULT_EDITOR` not `HIDE_OTHER_EDITORS`, so whoever opens an
  `.ipynb` for the first time sees the bundled plugin's tab by default, not
  "Jupyter Notebook". Not fixed, only annotated -- next thing to try if it
  becomes a real problem: `<fileEditorProvider order="first">`.

### Resolved (tracked for historical memory)

- Late-joiner SUB (PR3): `Thread.sleep(300)` replaced with a real
  `kernel_info_request`/iopub-idle handshake. 0/15 failures measured
  against 7/20 with no wait.
- `control` channel starvation during `Interrupt` (PR3): fixed by isolating
  `control` on a dedicated thread, separate from `shell`/`iopub`.
  Duplicate `dev.jupyterspike.kernel.ExecutionEvent` in the plugin module
  (pre-PR2): the ToolWindow now imports the real type from
  `dev.jupyterspike.application.kernel`, no duplicate left.
- **`NotebookEditorPanel` built once and stayed fixed** (PR5 debt): fixed
  by (e1)'s `updateCells`, which re-syncs the panel against any new
  `Notebook` snapshot incrementally.
- **Structural cell editing absent**: fixed by (c) -- see the roadmap
  entry below.
- **Notebook editor UI a minimal placeholder**: fixed by (e2) -- see the
  roadmap entry below (scroll virtualization for very long notebooks
  intentionally left open, moved to the open debt list above).

### Operational notes (not debts, build reminders)

- `kotlinx-serialization-json` is `implementation` in
  `jupyter-infrastructure` -- if a `NoSuchMethodError` shows up at runtime,
  switch it to `compileOnly` (the platform already bundles a version).
- `kotlinx-coroutines` must never be declared in the plugin module (the
  platform provides it).
- Platform version in `gradle.properties` -- verify it before every build,
  same discipline that caught this document being stale after the 2026.2
  bump below.

## Platform compatibility: (g) the 2026.2/build 262 bump

**Trigger**: the plugin declared `pluginUntilBuild = 252.*` (compiled/tested
against `ideaIC-2025.1.3`, build 251.x) and refused to install on RustRover
2026.2 (build 262) -- the user's actual, single real target (see "Confirmed
real usage" above). Fixing this meant recompiling against the real platform
build, not widening the declared range blind.

**Platform choice -- RR over IC**: switched `platformType` from `IC` to
`RR` (RustRover). The original comment argued for compiling against IC
because "the resulting plugin depends only on `com.intellij.modules.
platform`, so it also installs into RustRover" -- true for the plugin
descriptor, but compiling against IC can silently pass a class IC bundles
that RustRover's own, leaner distribution doesn't, undetectable by
`verifyPlugin`'s binary-compatibility scan alone at compile time (only at
verify time, after the fact). RustRover is the plugin's only real target
(confirmed real usage: "target: RustRover, where JetBrains' Python plugin
isn't available") -- compiling directly against it is the more honest
verification. Trade-off found the hard way, not theoretical: RustRover's
own distribution has no `lib/testFramework.jar` at all (confirmed by
scanning its jars and diffing against `ideaIC-2025.1.3`, which has it) --
every `@TestApplication`/`TestFixture`-based test in `jupyter-platform`
needs `com.intellij.project.TestProjectManager` from that jar at runtime
and can't get it. See the debt entry below -- accepted, not silently
absorbed.

**Versions, verified against JetBrains' own release data
(`data.services.jetbrains.com/products`), not guessed**:
- `platformVersion = 2026.2.1` -- the latest actual stable RustRover
  release (build `262.9437.161`, 2026-08-06), not the bare "2026.2" the
  bug report named.
- `pluginSinceBuild`/`pluginUntilBuild` tightened to `262`/`262.*` --
  narrowed, not widened, from `251`/`252.*`: this jump changed real
  platform APIs (Kotlin metadata version among them, see below), so
  claiming 251-262 compatibility without testing the builds in between
  would be exactly the "unverified range" this whole fix exists to avoid.
  IntelliJ IDEA Community itself has no `262.x` release yet as of this
  writing (latest stable is `252.28539.97`, 2025.2.6.3) -- RustRover's own
  release cadence is ahead of IC's here, one more reason IC couldn't have
  stood in for real verification this time.

**What actually broke, in the order found (each verified against the new
build's real bytecode/metadata, not assumed)**:
1. **Kotlin compiler version**: RustRover 2026.2.1's own platform jars
   (`util-8.jar` etc., found in `app-client.jar` -- see below) are compiled
   with Kotlin metadata version 2.4.0; the project's 2.1.20 compiler can
   only read up to 2.2.0. Bumped `kotlin("jvm")` (and `kotlin("plugin.
   serialization")`, which must match) to `2.4.0` in every module -- dated
   against JetBrains' own Kotlin blog (2.4.0 released 2026-06).
2. **`com.intellij.icons.AllIcons` moved jars**: for RustRover 2026.2.1 it
   lives in `lib/intellij.platform.util.ui.jar` (confirmed by scanning
   every jar in the distribution for the class directly, not assumed from
   where it was for 2025.1.3) -- re-verified rather than assuming the old
   location, same discipline as (e2)/(f)'s original icon work. This
   didn't actually require a code change: `import com.intellij.icons.
   AllIcons` resolves by fully-qualified name regardless of which jar
   backs it at runtime, so compilation succeeded unchanged -- only the
   verification (decompile, confirm the constants still exist under the
   same names) needed redoing, and every `AllIcons.*` constant (f) uses
   (`Actions.Execute/Suspend/MoveUp/MoveDown/RunAll/MenuSaveall`,
   `General.Remove`) is confirmed present and unchanged by name.
3. **`kotlin.stdlib.default.dependency = false`** (`gradle.properties`, set
   for root/`jupyter-platform` so they don't bundle a second stdlib
   alongside the IDE's own) applies repo-wide, so `jupyter-domain`/
   `jupyter-application`/`jupyter-infrastructure` (standalone, no IntelliJ
   Platform) had no explicit stdlib at all -- their only stdlib came
   transitively via `kotlinx-coroutines-core:1.9.0`, a much older one
   missing `kotlin.coroutines.jvm.internal.SpillingKt`, a runtime helper
   the 2.4.0 compiler's suspend-function bytecode calls into.
   `NoClassDefFoundError` at every suspend call in those three modules'
   test suites. Fixed by adding `implementation(kotlin("stdlib"))`
   explicitly to each of the three.
4. **JUnit Jupiter API version**: RustRover 2026.2.1's bundled
   `com.intellij.testFramework.junit5.fixture.TestFixtureExtension` calls
   `ExtensionContext.getEnclosingTestClasses()`, absent from the
   `junit-bom:5.10.3` this project pinned. Bumped to `5.14.4` (latest JUnit
   5.x per JUnit's own release notes -- JUnit 6 exists but is a bigger jump
   than this fix needs) in all four modules.
5. **`writeAction`** (`IntellijNotebookRepository`, flagged as a suspect
   going in -- `edtWriteAction` isn't actually used anywhere in this
   codebase, only `writeAction`): compiled clean against the new build, no
   signature change found. Runtime behavior not re-verified this round --
   `IntellijNotebookRepositoryTest` is one of the five test classes in the
   new debt below, currently unable to run against RustRover at all.
6. **Gradle daemon-local staleness, not a real incompatibility**: partway
   through, `:test`'s dependency resolution threw `IllegalArgumentException:
   Cannot resolve 'product-info.json'` against a transformed-RustRover
   directory that kept coming back empty no matter how many times its
   Gradle cache entry was deleted -- traced to
   `IdeLayoutIndexService` (intellij-platform-gradle-plugin), an
   in-daemon-memory cache that `./gradlew --stop` cleared outright. Not a
   platform or code issue -- noted here only so a future "product-info.json
   cannot be resolved" doesn't get mistaken for one; try `--stop` before
   anything more invasive.

**Two auto-wired tasks disabled, both because they don't apply to the
module they got attached to (not a hidden functional regression)**:
- Root's `:test`: `src/test/kotlin` has always been empty there (all real
  coverage lives in the four dependent modules) -- removed `testFramework
  (JUnit5)` from root's dependencies entirely (it was unused dead
  configuration) since, against RustRover 2026.2.1, even having it
  declared made `:test`'s dependency graph construction throw before
  `enabled` is ever consulted.
- `jupyter-platform`'s `:verifyPlugin`: that module has no `plugin.xml` of
  its own (it's a library composed into root's distributable plugin, see
  this file's PLATFORM adapter comment) -- the intellij-platform-gradle-
  plugin auto-registers `verifyPlugin` there anyway, and it fails outright
  ("plugin descriptor 'plugin.xml' is not found") against an artifact that
  was never meant to be a standalone plugin. Disabled with `enabled =
  false`; the real verification is root's own `:verifyPlugin`, confirmed
  **Compatible** against RustRover 262.9437.161 (5 deprecated-API usages,
  6 experimental-API usages, both pre-existing in `JupyterToolWindowFactory`
  and `CodeCellView`, neither new to this bump).

**New debt (open)**:
- **`jupyter-platform`'s automated test suite (35 tests, all 5 test
  classes) cannot run against RustRover directly** -- RustRover's own
  distribution has no `lib/testFramework.jar`
  (`com.intellij.project.TestProjectManager` and friends), which every
  `@TestApplication`/`TestFixture`-based test in this module needs at
  runtime. Confirmed structural (diffed against `ideaIC-2025.1.3`, which
  has the jar), not a dependency-version fix away. `tasks.test { enabled =
  false }` in `jupyter-platform/build.gradle.kts`, with the same reasoning
  recorded there. The clean fix -- compile against RustRover, run this
  module's tests against a full IDE (IC) that still has test-framework
  support -- needs the intellij-platform-gradle-plugin to support two
  different platform targets in one module (compile vs. test), which
  isn't set up here. Until then: `compileTestKotlin` still runs (a real
  compile break in test code is still caught), only execution is skipped.
  Revisit if this gap ever blocks something real, or if a future plugin
  version adds that support.

## Revised roadmap: remaining work

Ordered by real usage (proposed order section at the bottom), not by the
original plan's numbering.

### (a) Clickable links in output -- ✅ DONE

Commit `9142377`. Reported here only for completeness of the required
"scope/criteria/risks" format, no longer work to plan.

**Scope delivered**: `CodeCellView` uses an HTML `JEditorPane` instead of
`JTextArea`. Only `http`/`https` URLs become `<a href>`; any other scheme
(`javascript:`, `file:`, `data:`...) stays plain text, both at rendering
and -- an independent, second barrier -- at click time
(`isAllowedLinkScheme`).

**Acceptance criteria (verified)**: http/https URLs recognized and
clickable; URLs with a dangerous scheme never clickable; text without URLs
unchanged. Tests in `CodeCellViewTest`.

**Risks encountered**: none blocking. `BrowserUtil.browse()` verified via
decompiled bytecode before use.

### (b) Run All / sequential execution stopping at the first error -- ✅ DONE

Commit `e576749`. Reported for the same reason as (a).

**Scope delivered**: `NotebookIntent.ExecuteAll` runs every CodeCell in
order, one at a time, stopping at the first `ExecutionEvent.Error`
(`stop_on_error`, Jupyter's own default behavior made explicit).
`Interrupt` during Run All cancels the whole sequence
(`NotebookController.runAllJob`), not just the cell in flight.

**Acceptance criteria (verified)**: execution order respected; stop at
first error, subsequent cells never run; Interrupt stops everything;
`executingCells` never has more than one cell during Run All. Tests in
`NotebookControllerTest` and `JupyterFileEditorControllerWiringTest`
(including a test with a real Python kernel, 3 cells one of which fails).

**Risks encountered**: none blocking.

### (c) Structural editing: insert, delete, reorder cells -- ✅ DONE

Commits `62aff8f`, `d9c67ce`, `67ed702`.

**Scope delivered**: `NotebookIntent.InsertCell`/`DeleteCell`/`MoveCell` --
pure in-memory mutations like `UpdateSource`, same pattern (no repository,
`isDirty = true`). `NotebookController` translates each into a `Notebook`
mutation. New cell ids are a fresh `UUID`, same precedent
`NotebookMapper` already uses for nbformat cells missing an id -- no
dedicated `IdGenerator` port was added, matching the plan's own §6 note
that such a port is only needed once something uses it.
`InsertCell.afterCellId == null` inserts at the head; an id no longer
present appends at the tail instead of throwing. Deleting the selected
cell moves selection to the cell that slides into its place (or the new
last cell, or `null` if the notebook is now empty) -- never a dangling
`CellId`. `DeleteCell`/`MoveCell` on a currently-executing cell are an
explicit no-op -- decided, not left undefined: rejecting avoids a race
with output still arriving on `events` for a cell the UI would have
already stopped rendering, and there's no synchronous cancellation
available inline. `MoveCell` takes a direction (UP/DOWN) rather than a
target index, matching the arrow-button UI recommended below, and is
trivially safe at the list boundaries (a no-op). `NotebookEditorPanel`'s
(e1) sync already reused `CodeCellView`s on reorder via id-based matching,
no extra work needed -- verified with a dedicated test instead of assumed.
UI: `+ Code Cell`/`+ Markdown Cell` in the notebook toolbar (originally
always appending at the tail, since selection wasn't wired to any UI
action yet -- see (e2), which later changed this to "after the selected
cell" once it was); Delete/Up/Down per cell, on both `CodeCellView` and
`MarkdownCellView`. Reordering uses arrow buttons, not drag&drop, as
planned below. Undo/redo deliberately deferred again, as recommended
below -- real usage (single user, step-by-step execution, not code
refactoring) doesn't make it urgent.

**Acceptance criteria (verified)**: inserting a cell at the head, middle,
or tail produces the right order; deleting a cell removes it from state
and UI with a sane `selectedCell`, its native Editor (if a CodeCell)
disposed correctly; reordering updates order in memory, visually, and on
save (`.ipynb` `cells` array in the right order) -- and reuses the
existing `CodeCellView`, verified by asserting the same instance survives
a reorder, not just "no crash". **Cycle test, not just a single
operation**: `NotebookEditorPanelLifecycleTest` runs 30 iterations of
InsertCell x2 + MoveCell + DeleteCell x2 through a real
`NotebookController`, verifying `EditorFactory.getInstance().allEditors`
and the Disposer tree return exactly to baseline after every cycle -- the
real risk here was never the single add/delete (obvious immediately if
broken), it's the leak that accumulates silently session after session,
which only a cycle test catches. `IntellijNotebookRepositoryTest` verifies
a structurally-edited notebook round-trips through a real save + reload
with a fresh repository instance, and stays nbformat-valid
(re-parseable).

**Risks encountered**: none blocking. The real risk this section flagged
in advance -- native Editor lifecycle under repeated
`DeleteCell`/`MoveCell` use, an order of magnitude more dispose calls per
session than PR5 ever exercised -- is exactly what the cycle test above
was built to catch, and it passed clean.

### (d) Cmd+S/Ctrl+S integration with the notebook editor

**Starting constraint (confirmed, not a hypothesis)**: `SaveAllAction`
(what the default keymap binds Ctrl+S/Cmd+S to on this pinned platform --
not `SaveDocument`, verified in `keymaps/$default.xml`) only calls
`FileDocumentManager.saveAllDocuments()`, which saves exclusively
`Document`s registered against a `VirtualFile`. CodeCell `Document`s
aren't, on purpose (the source lives in the domain model, not on disk,
until an explicit Save runs) -- so native Ctrl+S/Cmd+S structurally cannot
reach this editor's save path without a deeper change than anything done
so far.

**Scope (options to evaluate, not a decision yet)**:
1. Keep the current state: explicit Save button + best-effort local
   shortcut dynamically bound to `SaveAll` (already done, scoped to the
   editor's own focus tree). Zero cost, but unreliable when focus isn't
   inside a cell's Editor.
2. A more aggressive local shortcut: `registerCustomShortcutSet` with
   `WHEN_IN_FOCUSED_WINDOW` instead of scoped tightly to the focus tree --
   covers more focus states (e.g. clicking a toolbar button) but risks
   intercepting Ctrl+S even when the user expects default behavior
   elsewhere in the same IDE window.
3. Make CodeCell `Document`s genuinely VFS-backed: a deep architectural
   change, probably disproportionate to the value -- the Save button
   already covers real usage well (single user, not an "obsessive Ctrl+S"
   traditional code-editing workflow).
4. A global `FileDocumentManagerListener`/pre-save hook: worth
   investigating whether an extension point fires before the IDE attempts
   `saveAllDocuments()`, to hook the notebook's Save there -- not verified
   in this work.

Recommendation: option 2 as a pragmatic first step; option 4 only if 2
proves insufficient in real usage; 3 only if a concrete need emerges that
1/2/4 don't cover.

**Acceptance criteria**:
- With focus anywhere in the notebook editor (not just inside a cell),
  Ctrl+S/Cmd+S saves.
- No interference with Ctrl+S in other editors in the same IDE window when
  focus is there.
- The explicit Save button remains guaranteed regardless of whether the
  interception attempt succeeds -- must never regress.

**Known risks**:
- IntelliJ Platform's keymap/dispatch behavior in this area isn't fully
  documented publicly -- needs further verification via decompiled
  bytecode, same discipline already used, not assumptions.
- Possible conflict when the user has both the "Jupyter Notebook" tab and
  IntelliJ's bundled Jupyter plugin tab open for the same file (already
  annotated discoverability issue) -- Ctrl+S behavior in that scenario is
  not obvious.
- **Low value/risk**: since the Save button already covers real usage,
  this work risks being cosmetic polish -- worth confirming with the user
  before investing, not assumed as a priority.

### (e) Notebook editor UI review

Split into (e1) (structural prerequisite) and (e2) (the rest) -- see
"Proposed order" below for why.

#### (e1) -- structural part only -- ✅ DONE

See the roadmap table above and `AGENTS.md`'s own entry: `NotebookEditorPanel`
became reconstructable (`updateCells`), and `notebookToolbar`/`cellToolbar`
became the defined, named home for controls.

#### (e2) -- the rest of (e) -- ✅ DONE

Commits `ec4a499`, `fbfc7b1`.

**Scope delivered**:
- **Platform tokens instead of invented values**: colors via
  `JBColor`/`JBUI.CurrentTheme` (`Editor.BORDER_COLOR`,
  `Component.FOCUSED_BORDER_COLOR`, `RunWidget.RUNNING_ICON_COLOR`, all
  verified against this pinned build's decompiled bytecode before use),
  borders via `JBUI.Borders`/`JBUI.scale`, fonts via `UIUtil`. The code
  font stays the native Editor's own (user-configured), unchanged --
  nothing to do there.
- **Cell visual structure**: each cell lives in a "frame"
  (`NotebookEditorPanel`-owned) with a border reflecting
  default/selected/running state (running takes visual priority over
  selected). Jupyter-style `[n]`/`[ ]`/`[*]` execution label next to each
  CodeCell -- static except the live "running" flag already tracked;
  applying a fresh `execution_count` after a Run is PR 8's streaming
  reducer, explicitly not built here.
- **Scroll (the trickiest part)**: the native Editor's own nested
  scrollbar disabled (`EditorEx.setVerticalScrollbarVisible`/
  `setHorizontalScrollbarVisible`), soft wrap turned on so a long line
  never needs horizontal scroll, and the component hosting the Editor
  reports the Editor's real wrap-aware visual content height as its
  preferred size (`Editor.offsetToVisualPosition`, not
  `Document.lineCount`, which is wrap-unaware). A single scrollbar for the
  whole notebook. Verified manually with a 34-cell notebook including a
  40-line cell; height updates live while typing. Performance with 30+
  live native Editors was not found to be a problem in that manual check,
  but wasn't specifically stress-measured either -- scroll virtualization
  stays an open, unassigned item in the debt registry above if it turns
  out to matter for real, much larger notebooks.
- **Selection wired** (debt (c) left annotated): clicking a cell, or
  Tab-focusing into its editor, dispatches `NotebookIntent.SelectCell`.
  `+ Code Cell`/`+ Markdown Cell` now insert after the selected cell
  instead of always at the tail, falling back to the tail when nothing is
  selected.
- **Control discoverability**: per-cell Run/Delete/Up/Down hidden by
  default, shown on hover or when the cell is selected (`HoverReveal`, new
  class, 150ms debounce so moving the mouse between a cell's own
  toolbar/editor/output sub-components doesn't flicker controls off and
  back on). Keyboard reachability: Tab-focusing into a cell's editor
  selects it, which pins its controls visible, and the next Tab reaches
  them -- verified manually, not just reasoned about.

**Acceptance criteria (verified)**: no functional regression (Run/Run
All/Interrupt/Save/clickable links/editing/(c)'s structural editing all
still work); every reviewed color/dimension uses JBUI/JBColor or is
explicitly justified where not applicable; readable and usable in both the
IDE's light and dark themes (checked manually in both); toolbar controls
discoverable without reading code (hover/selection reveal, not
icon-only-with-no-label). All existing automated tests continued to pass
unchanged -- this was a visual/structural pass with no intended behavior
change.

**Risks encountered**: none blocking. The scroll fix (this section's own
flagged high-risk item) needed the Editor's visual-line-aware
`offsetToVisualPosition` rather than the wrap-unaware `Document.lineCount`
to get height right under soft wrap -- caught during implementation, not
after.

### (f) Native icons and keyboard shortcuts

Not in the original (a)-(e) sequence -- added when this work was requested,
per this document's own rule that new work gets a roadmap section before
any code changes.

**Scope**:
1. **Native icons instead of text buttons**: `CodeCellView.cellToolbar`
   (Run/Delete/Up/Down), `MarkdownCellView.cellToolbar` (Delete/Up/Down),
   and `JupyterFileEditor.notebookToolbar` (Run All/Save/Interrupt) switch
   from `JButton("Run")`-style text buttons to icon-only `JButton`s using
   real `AllIcons` constants for this pinned platform build
   (`2025.1.3`), verified by decompiling `app-client.jar` (where
   `com.intellij.icons.AllIcons` actually lives in this build -- not
   `util-8.jar`/`app.jar`, both checked and empty for that package; see
   commit for the verification method) rather than assumed from memory,
   same discipline as (e2)'s color tokens. `+ Code Cell`/`+ Markdown Cell`
   stay text buttons -- not mentioned in this section's scope, no reason to
   touch them.
2. **Standard Jupyter keyboard gestures** inside a `CodeCellView`'s native
   Editor: Shift+Enter (run, select next cell or append one if last),
   Ctrl+Enter/Cmd+Enter (run, stay), and a third gesture for "run + insert
   a new cell below" using a combo that isn't Alt+Enter (already
   `ShowIntentionActions` globally, explicitly excluded by this section's
   own brief) -- see the commit for the specific combo chosen and the
   decompiled `$default.xml` evidence for why it was free enough to take.

**Acceptance criteria**:
- Every icon-only control keeps a tooltip naming its action -- an icon
  with no tooltip is a guessing game, not affordance.
- Icon-only controls stay keyboard-reachable (Tab focus, Enter/Space
  activation) -- no regression of (e2)'s hover/selection-based
  discoverability work.
- Keyboard shortcuts dispatch the exact same `NotebookIntent`s the
  corresponding buttons do -- no separate logic path for keyboard vs
  mouse.
- Shift+Enter on the last cell behaves as declared in the commit (append
  vs. stay -- pick one, document it, don't leave it ambiguous).
- The Editor's own native shortcuts (undo, find, etc.) inside a cell are
  not regressed -- checked manually at minimum, a test if the shortcut
  mechanism used makes one practical.
- `./gradlew build` passes on all modules; existing tests unchanged.

**Approach questions to resolve in the implementation, not left open
here**: whether to use `ActionButton`/`InplaceButton` (platform icon-button
components) vs plain `JButton` with an icon and no text, and whether
keyboard shortcuts go through the global keymap system (reassignable in
Settings -> Keymap) or a local `registerCustomShortcutSet` scoped to the
cell's own focus tree (the pattern this codebase already uses for the
Save shortcut, `JupyterFileEditor.saveShortcutAction`) -- whichever is
chosen must be motivated in a code comment, same standard as every other
platform-API decision in this codebase.

### Roadmap status recap (as of this section)

(a), (b), (c), (e1), (e2), (f) -- done, see their own entries above. (d) --
still open, not picked up by this section, see its own entry. (g) --
platform compatibility bump to RustRover 2026.2/build 262, done, see its
own section below (new debt: jupyter-platform's test suite can't run
against RustRover directly, tracked in the debt registry).

## Proposed order for (c), (d), (e) -- historical, all but (d) now done

(a) and (b) were already done, not part of the sequence. This section is
kept for the reasoning behind the order actually followed; (c), (e1), (e2)
are done -- see their entries above. Only (d) remains open.

**1. (e1) -- only the structural part of (e), kept tight**: exactly two
things, no more.
- `NotebookEditorPanel` becomes reconstructable per-cell (add/remove a
  component at runtime), no longer built once and fixed.
- A DEFINED place for controls (main toolbar vs per-cell) -- "defined"
  means: the decision is made, full stop, not an exploration of
  alternatives. Any doubts about look&feel, icons, tooltips belong to
  (e2), not (e1).

Explicitly OUT of (e1): colors, execution indicators, JBUI/JBColor,
spacing, `ActionToolbar` vs `JButton` -- anything that's "how it should
look" instead of "where it lives and how it rebuilds" stays in (e2). The
concrete risk here was "deciding where controls go" sliding into an open
design exploration (icons? text? which toolbar?) -- (e1) needed to close
with a working structure and nothing more, not polished aesthetics.

**2. (c)**: structural cell editing, built on a panel already designed to
be dynamic (from 1) and with controls already placed (from 1) instead of
inventing both on the fly while implementing editing.

**3. (e2) -- the rest of (e)**: aesthetic polish (JBUI/JBColor, execution
indicators, spacing, possible scroll virtualization). No dependency on (c)
or (e1) beyond what was already done in 1 -- could have slipped, been done
in parallel, or postponed without blocking anything else.

**4. (d)**: at any point, independent of everything else, or explicitly
postponed indefinitely. Lower value/risk than (c) and (e) relative to
confirmed real usage -- the explicit Save button already covers real usage
(single user, step-by-step workflow, not traditional "Ctrl+S every 10
seconds" code editing). Doesn't deserve to block or be sequenced against
anything.

**Why not the (a)-(e) order as listed**: the user's explicit question --
"does the UI review make sense before or after structural editing?" --
only has a clean answer once (e) is split in two. Doing all of (e) before
(c) would have risked designing aesthetic polish (indicators, colors) that
(c) might then want to change anyway by adding new controls; doing (c)
before any of (e) risked building structural editing on a static layout
that would then need to be redone. Separating "structure" (a real
prerequisite of (c)) from "aesthetics" (independent) resolved both risks
without needlessly blocking the highest-value work for real usage (c).
