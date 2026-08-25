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

## Cosa fa ora (oltre alla ToolWindow)

Aprendo un `.ipynb` (tab in basso **"Jupyter Notebook"** -- IntelliJ 2025.1
bundla anche un suo plugin Jupyter che accetta `.ipynb`, quindi vedrai due
tab, vedi "Punti fragili noti"):

- editor nativo IntelliJ per ogni cella di codice (non testo semplice)
- bottone **Run** per cella, **Run All** ed **Interrupt** a livello di
  notebook
- kernel avviato lazy al primo Run/Run All/Interrupt, mai all'apertura del
  file
- indicatore minimale di "sta eseguendo" per cella
- un'area di output MINIMALE ed ESPLICITAMENTE TEMPORANEA sotto ogni cella
  (testo grezzo, sostituita dal renderer JCEF in PR 7, non
  incrementalmente) -- l'unica formattazione applicata è il riconoscimento
  di URL `http`/`https`, resi cliccabili; vedi "Link nell'output" sotto
- **Run All**: esegue tutte le CodeCell del notebook in ordine, una alla
  volta, fermandosi alla prima che produce un errore (`stop_on_error`,
  comportamento di default di Jupyter, non una scelta arbitraria di questo
  spike). Interrupt durante Run All ferma l'intera sequenza, non solo la
  cella in corso.
- **editing del source delle CodeCell**, collegato al notebook in memoria
  (debounce di 400ms, non un dispatch per ogni carattere)
- **Save Notebook** (bottone esplicito) persiste su disco; il notebook
  risulta "modificato" per l'IDE finché non si salva. Ctrl+S/Cmd+S nativo
  NON arriva al salvataggio (vedi "Salvataggio" sotto) -- uno shortcut
  locale allo stesso tasto della keymap è un tentativo best-effort, il
  bottone è l'unico meccanismo garantito
- se il `.ipynb` cambia fuori dall'IDE, viene ricaricato automaticamente
  quando non ci sono modifiche locali in sospeso; se ce ne sono, non viene
  sovrascritto -- compare un avviso invece

### Link nell'output

Gli output di questi notebook (dataset reali, log, risposte di API esterne)
sono spesso testo con URL, non grafici o HTML ricco -- da qui la scelta di
rendere cliccabili gli URL nell'area di output invece di anticipare JCEF
(rimandato, PR 7, vedi sotto). Solo `http`/`https` diventano link cliccabili;
qualunque altro schema (`javascript:`, `file:`, `data:`, ecc.) resta testo
semplice, sia in fase di rendering sia -- come controllo indipendente,
seconda barriera -- al momento del click, perché l'output arriva da un
kernel/API esterno che questo plugin non controlla.

### Salvataggio

Il Ctrl+S/Cmd+S di default dell'IDE non arriva al salvataggio del
notebook: l'azione a cui questa piattaforma pinnata lega davvero quella
scorciatoia (`SaveAll`, verificato decompilando il bytecode e la keymap
di default, non `SaveDocument` come si potrebbe assumere) chiama
`FileDocumentManager.saveAllDocuments()`, che salva solo `Document`
registrati su un `VirtualFile` -- quelli delle CodeCell non lo sono mai,
di proposito (il source vive nel modello di dominio, non su disco, finché
non si salva esplicitamente). Il bottone **Save Notebook** è quindi
l'unico meccanismo di salvataggio garantito; uno shortcut locale legato
dinamicamente allo stesso tasto della keymap attiva è un secondo
tentativo, best-effort, non una garanzia.

## Cosa NON fa (di proposito)

- editing strutturale delle celle (aggiungere/eliminare/riordinare) --
  serve prima una UI per farlo
- editing di celle markdown/raw (solo le CodeCell sono editabili)
- ricaricare un notebook modificato esternamente in modo strutturale
  (celle aggiunte/rimosse/riordinate fuori dall'IDE) -- mostra un avviso
  invece, `NotebookEditorPanel` costruisce le cell view una volta sola e
  non c'è dove mettere una cella nuova
- rendering JCEF (le immagini sono solo contate, non mostrate) -- rimandato
  di proposito anche oltre queste funzionalità: gli output di questi
  notebook sono testo con URL, non grafici o HTML ricco, quindi il link
  cliccabile copre il caso d'uso reale senza bisogno di aprire la prima
  superficie di contenuto non fidato (HTML/JS) del piano
- output applicato alla `Cell` nel dominio (lo stream esiste, ma non tocca
  ancora il modello -- è un reducer vero, PR 8)

Tutto questo è PR 7–8 del piano.

## Moduli

Il piano di porting (`jupyter-jetbrains-porting-plan.md`) si sta costruendo
sopra questo spike, un modulo Gradle alla volta:

| Modulo | PR | Contenuto |
|---|---|---|
| `jupyter-domain` | PR 1 | Modello di dominio puro (`Notebook`, `Cell`, `CellOutput`), DTO nbformat, `NotebookRepository` (porta) |
| `jupyter-application` | PR 2, PR 6 | `KernelGateway` (porta), use case, `ExecutionEvent`, `NotebookController` MVI (`state`/`events`) |
| `jupyter-infrastructure` | PR 3 | `JupyterKernelGateway` (ZMQ reale), `ConnectionInfo`, `MessageCodec`, `PythonInterpreterResolver` |
| `jupyter-platform` | PR 4, PR 5 | `IntellijNotebookRepository`, `JupyterFileEditorProvider`, `NotebookEditorPanel`/`CodeCellView` (editor nativi) |
| (root, modulo plugin) | — | `JupyterToolWindowFactory`, wiring PR3+5+6 in `JupyterFileEditor`, `plugin.xml` -- root e `jupyter-platform` sono gli unici moduli con dipendenza IntelliJ Platform |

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
- **Plugin Jupyter bundled in IntelliJ 2025.1**: id `intellij.jupyter`,
  registra `JupyterDSFileEditorProvider` per `.ipynb` (JCEF, read-only senza
  abbonamento). Scoperto durante una verifica manuale in sandbox, non dai
  test automatici -- accettano lo stesso file entrambi, ed entrambi usano
  `FileEditorPolicy.HIDE_DEFAULT_EDITOR` (non `HIDE_OTHER_EDITORS`), quindi
  coesistono come tab separate in basso. Aprendo un `.ipynb` per la prima
  volta si vede di default la tab del plugin bundled, non la nostra ("Jupyter
  Notebook") -- serve cliccare la tab giusta. Non risolto, solo annotato: se
  diventa un problema reale, un `<fileEditorProvider order="first">` (o
  verificare se il bundled supporta un modo di disabilitarlo in sandbox) è la
  prossima cosa da provare.

## Git

```bash
git init
git add .
git commit -m "spike: Jupyter kernel transport over ZMQ"
git remote add origin git@github.com:<tuo-utente>/<repo>.git
git push -u origin main
```
