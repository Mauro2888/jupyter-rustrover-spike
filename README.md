# Jupyter Spike — kernel esecuzione in IDE JetBrains

Spike per validare la parte più rischiosa del porting: **parlare direttamente
con un kernel Jupyter da Kotlin, via ZMQ, senza server Jupyter**.

Non è il plugin. È la prova che il transport funziona.

## Cosa fa

Una ToolWindow con input Python e output streaming. Al primo Run:

1. trova un interprete Python (`.venv` → `venv` → `env` → `PATH`)
2. verifica che `ipykernel` sia installato
3. alloca 5 porte e scrive un connection file
4. lancia `python -m ipykernel_launcher -f <file>`
5. si collega ai canali shell / iopub / control
6. invia `execute_request` e trasforma iopub in `Flow<ExecutionEvent>`

Niente `jupyter lab`, niente token, niente `localhost:8888`.

## Requisiti

- JDK 21
- Gradle 9.0+ (usa il wrapper una volta generato)
- Un Python con `ipykernel`:

```bash
python3 -m pip install ipykernel
```

## Build

```bash
gradle wrapper --gradle-version 9.0
./gradlew runIde
```

Nella sandbox: **View → Tool Windows → Jupyter Spike**.

## Verifica su RustRover

Il `plugin.xml` dipende solo da `com.intellij.modules.platform`, quindi
l'artefatto è installabile ovunque. Per confermarlo:

```bash
./gradlew buildPlugin
```

poi in RustRover: *Settings → Plugins → ⚙ → Install Plugin from Disk* e
seleziona `build/distributions/jupyter-rustrover-spike-0.1.0.zip`.

Per eseguire la sandbox direttamente su RustRover, cambia in
`gradle.properties`:

```properties
platformType = RR
platformVersion = 2025.1.3
```

## Cosa NON fa (di proposito)

- nessun parsing `.ipynb`
- nessun `FileEditorProvider`
- nessun editor IntelliJ nativo per le celle
- nessun rendering JCEF (le immagini sono solo contate, non mostrate)
- nessuna persistenza

Tutto questo è PR 1–8 del piano.

## Moduli

Il piano di porting (`jupyter-jetbrains-porting-plan.md`) si sta costruendo
sopra questo spike, un modulo Gradle alla volta:

| Modulo | PR | Contenuto |
|---|---|---|
| `jupyter-domain` | PR 1 | Modello di dominio puro (`Notebook`, `Cell`, `CellOutput`), DTO nbformat, `NotebookRepository` (porta) |
| `jupyter-application` | PR 2 | `KernelGateway` (porta), use case, `ExecutionEvent` |
| `jupyter-infrastructure` | PR 3 | `JupyterKernelGateway` (ZMQ reale), `ConnectionInfo`, `MessageCodec`, `PythonInterpreterResolver` |
| (root, modulo plugin) | — | `JupyterToolWindowFactory`, `plugin.xml` -- l'unico modulo con dipendenza IntelliJ Platform |

`jupyter-domain`/`jupyter-application`/`jupyter-infrastructure` non dipendono
mai da IntelliJ Platform o Swing (verificato da un `ArchitectureTest`
grep-based in ciascuno) e buildano/testano standalone.

## Punti fragili noti

- **Race sulle porte**: le porte sono chiuse prima che il kernel le apra.
  Standard (lo fa anche `jupyter_client`) ma occasionalmente flaky. Non
  ancora risolto.
- **SUB late joiner -- RISOLTO (PR 3)**: c'era uno `Thread.sleep(300)` dopo
  il connect di iopub. Sostituito con un handshake reale in
  `JupyterKernelGateway.awaitKernelInfoReply()`: invia `kernel_info_request`
  sul canale shell e attende sia la reply su shell sia il corrispondente
  `status: idle` su iopub. Il solo shell non basta (prova solo che il
  processo è vivo, non che la sottoscrizione SUB sia propagata) -- misurato:
  si bloccava comunque circa 1 volta su 3. La conferma via iopub può a sua
  volta perdersi per lo stesso late-joiner, quindi l'handshake ri-manda
  `kernel_info_request` ogni 250ms finché non osserva un bracket busy/idle
  per il tentativo corrente. Verificato su 15 run consecutive della suite di
  integrazione: 0 fallimenti (era 7/20 senza attesa, 2/20 con lo sleep fisso).
- **`kotlinx-serialization-json`**: dichiarato come `implementation` in
  `jupyter-infrastructure`. Se in runtime arriva un `NoSuchMethodError`,
  passalo a `compileOnly` — la piattaforma ne bundla già una versione.
- **`kotlinx-coroutines` non va mai dichiarato nel modulo plugin**: lo
  fornisce la piattaforma. `jupyter-application`/`jupyter-infrastructure` lo
  dichiarano per davvero (devono buildare standalone); il modulo plugin
  esclude quella dipendenza transitiva nel proprio `build.gradle.kts` per
  evitare due copie a runtime.
- **Versione piattaforma**: `2025.1.3` è un segnaposto. Verificala prima del
  primo build.

## Git

```bash
git init
git add .
git commit -m "spike: Jupyter kernel transport over ZMQ"
git remote add origin git@github.com:<tuo-utente>/<repo>.git
git push -u origin main
```
