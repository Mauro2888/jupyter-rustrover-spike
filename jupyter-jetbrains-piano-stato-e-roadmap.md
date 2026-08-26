# Stato reale e roadmap rivista

Documento affiancato a `jupyter-jetbrains-porting-plan.md`, non una riscrittura.

## Perché un documento affiancato invece di riscrivere il piano

`jupyter-jetbrains-porting-plan.md` è un target architetturale (moduli,
dependency rules, DDD, decisioni chiave) scritto prima di conoscere l'uso
reale del plugin. Le sue sezioni 1-3 e 5-9 (struttura moduli, regole di
dipendenza, decisioni architetturali, target finale) restano valide e non
necessitano modifica: nessun lavoro fatto finora le ha contraddette. Quello
che è invecchiato male è la sezione 4 (PR Roadmap): l'ordine e le priorità
lì dentro assumevano un caso d'uso generico ("porting completo di
vscode-jupyter"), non quello reale (vedi sotto). Riscrivere l'intero
documento da 1254 righe per aggiornare una sezione avrebbe perso la parte
ancora valida in mezzo al rumore. Un documento affiancato, in italiano
come il resto della documentazione del repo (README/AGENTS.md), tiene
separati "architettura target" (piano originale, stabile) e "stato reale +
priorità reali" (qui, aggiornato più spesso). Il piano originale ora
contiene solo una riga che rimanda qui.

## Uso reale accertato

Criterio di priorità per tutto questo documento:

- notebook Python che chiamano backend interni e API esterne
- output = testo con dentro URL (workflow Temporal, dashboard), NON
  grafici né HTML ricco
- switch tra ambienti staging/production/test, login con token
- lo stato passa tra celle (namespace persistente), esecuzione step-by-step
- target: RustRover, dove il plugin Python di JetBrains non è disponibile
- utente singolo per ora, non distribuzione pubblica

Implicazione diretta più importante: JCEF (rendering rich output, PR7 del
piano originale) non è la priorità che il piano originale assumeva. Vedi
sotto.

## Stato di fatto: cosa è stato fatto, in che ordine reale

Il piano numera PR 0-12. L'ordine reale eseguito è vicino a quello, con
deviazioni esplicite (sezione successiva). Cronologia:

| Fase | Commit chiave | Contenuto |
|---|---|---|
| Spike pre-piano | `040bd21` | Transport ZMQ verso kernel reale, ToolWindow -- prova che il transport funziona, non ancora ports/adapters |
| PR 1 | `0414604` | `jupyter-domain`: modello notebook, DTO nbformat, `NotebookRepository` (porta) |
| PR 2 | `32a14b2` | `jupyter-application`: `KernelGateway` (porta), use case, `ExecutionEvent` -- **deviazione**: `KernelId`/`KernelSpec` finiscono qui, non in `jupyter-domain` come da piano (vedi sotto) |
| PR 3 | `639050f`, `ac548c4`, `e91e079`, `e74907b` | `jupyter-infrastructure`: `JupyterKernelGateway` su ZMQ reale, handshake `kernel_info` per il late-joiner iopub, fix starvation del canale `control` durante `Interrupt` |
| PR 4 | `0366a84`, `543ad2d`, `4b0b8ff`, `66e6c03`, `bad6042` | `jupyter-platform`: `IntellijNotebookRepository`, `JupyterFileEditorProvider` -- debito `NotebookId`=path tracciato esplicitamente, fix parsing `source` come array di righe |
| PR 5 | `f4c1664`, `29aa8fc`, `c1de01d`, `776eb27` | `NotebookEditorPanel`/`CodeCellView`/`MarkdownCellView`, editor nativi IntelliJ per le CodeCell, test di dispose da EDT |
| PR 6 | `b23509d`, `b92254a`, `6260876` | `NotebookController` MVI (`state`/`events`), `NotebookUiState`, `NotebookIntent` |
| Wiring PR3+5+6 | `c73e7c2`, `b60a2f1`, `2c05788`, `0b5757d` | Non una PR numerata: collega editor nativi + controller + kernel gateway reale in `JupyterFileEditor`. Output MINIMALE ed ESPLICITAMENTE TEMPORANEO (testo grezzo) |
| Link cliccabili + Run All | `9142377`, `e576749` | Non una PR numerata -- **deviazione deliberata da PR7**: invece di JCEF, URL `http`/`https` cliccabili nell'output (motivato dall'uso reale: testo con URL, non HTML ricco) + esecuzione sequenziale con `stop_on_error` |
| Editing + salvataggio + reload esterno | `3c4df98`, `73a4ab4`, `683892b` | Non una PR numerata -- chiude il buco lasciato aperto da PR4 (salvataggio pianificato, mai fatto) e PR5 (editor nativi creati ma senza editing collegato) |

PR 0 (Gradle multi-modulo + `ArchitectureTest` come step standalone) non è
mai stata fatta come fase a sé: il primo commit reale è già PR 1
(`jupyter-domain`), e l'`ArchitectureTest` grep-based è stato aggiunto
modulo per modulo, incrementalmente, non tutto insieme all'inizio. Nessun
impatto pratico -- il risultato finale (moduli con dependency rule
verificate) è lo stesso -- ma vale annotarlo per chi cerca un commit "PR 0"
che non esiste.

## Deviazioni dal piano originale

1. **`KernelId`/`KernelSpec`/`KernelGateway`/`KernelMessage`/
   `ExecuteRequest`/`ExecutionEvent` vivono in `jupyter-application`, non
   in `jupyter-domain`.** Il piano (§5 Domain Model Summary, §6 Ports)
   li elenca concettualmente nel dominio, insieme a `Notebook`
   (`KernelSession` come Kernel Aggregate). `KernelId.kt` porta un
   commento esplicito: "Lives here, not in jupyter-domain, because this PR
   is scoped to not touch jupyter-domain... Moving it there is future
   work, not a judgment call being made here." Mai spostato dopo PR2. Non
   blocca nulla di funzionale oggi; impatta solo la purezza
   dell'architettura rispetto al piano. Non incluso nella roadmap
   rivista sotto perché nessun lavoro reale ne dipende -- da fare solo se
   e quando serve davvero (es. un secondo consumer del dominio che non
   dovrebbe conoscere `jupyter-application`).
2. **PR7 (JCEF) deliberatamente rimandata oltre quanto già previsto**,
   sostituita da link cliccabili nell'output (vedi tabella sopra). L'uso
   reale accertato (output = testo con URL, non grafici/HTML) rende JCEF
   un investimento con ritorno basso rispetto al costo (prima superficie
   di contenuto non fidato del piano, CSP, resource handler, sandboxing).
   Non tolta dalla roadmap -- vedi PR 7 nel piano originale -- solo
   posposta.
3. **Editing strutturale delle celle non è mai stato affrontato.** PR5 lo
   escludeva esplicitamente dal proprio scope ("Cell insertion/
   deletion/reordering is explicitly OUT OF SCOPE"). Non è stato
   ripreso da nessun lavoro successivo. È il punto (c) della roadmap
   rivista sotto.
4. **Alcune porte elencate dal piano (§6) non esistono come porte
   esplicite**: `KernelProcessLauncher` esiste ma come classe concreta
   in `jupyter-infrastructure`, non come interfaccia; `Clock`,
   `IdGenerator`, `OutputRenderer`, `ResourceResolver`,
   `NotebookSerializer` non sono mai stati creati. Non è un debito --
   sono porte che servono solo quando arriva il lavoro che le userebbe
   (`OutputRenderer` è PR7/JCEF, `Clock`/`IdGenerator` servono per test
   deterministici che non sono ancora stati scritti). Annotato qui perché
   chi legge il piano e cerca quei file non li troverà, e deve sapere
   perché.

## Debito tecnico (registro unico)

Raccolto da commenti sparsi nel codice e da README "Punti fragili noti",
qui in un solo posto.

### Aperto

- **`NotebookId` = path assoluto del file** (`IntellijNotebookRepository.kt`).
  Rinominare/spostare il file, o aprire lo stesso notebook da un'altra
  macchina/progetto, rompe silenziosamente la risoluzione (`resolve()`
  lancia "no such notebook file"). Va bene per lo scope attuale
  (single-repository, single-project, utente singolo) -- servirà un id
  stabile vero (`VirtualFile.getUrl()` tracciato attraverso il rename/move
  eventing di IntelliJ, o un path relativo al progetto) se/quando emerge
  un caso multi-progetto.
- **Round-trip `source`: array→stringa, sempre.** nbformat permette
  `source` sia come stringa sia come array di righe (la maggior parte dei
  notebook salvati da Jupyter reale usa la forma array). Questo codebase
  normalizza in lettura e scrive SEMPRE in forma stringa al salvataggio,
  a prescindere dalla forma originale -- intenzionale (nbformat non
  richiede di preservare quale forma fosse), ma conseguenza pratica da
  tenere a mente: il primo salvataggio di un notebook originariamente in
  forma array riscrive la forma di `source` per ogni cella, producendo un
  diff git grande anche a zero modifiche di contenuto reale.
- **Starvation shell/iopub su esecuzione concorrente di celle nello stesso
  kernel** (`JupyterKernelGateway.kt`). Il canale `control` ha un thread
  dedicato apposta per risolvere "Interrupt non fa nulla" durante una
  cella in esecuzione. `shell` e `iopub` condividono ancora un thread --
  va bene oggi perché una sola cella esegue alla volta per sessione. Se/
  quando arriva esecuzione concorrente di più celle sullo stesso kernel,
  serve lo stesso trattamento (thread dedicato o coda non bloccante) per
  evitare che un `execute_request` in coda resti affamato dietro il poll
  loop di un'altra cella -- stessa forma dello starvation già risolto per
  `interrupt()`, su un socket diverso. Nessun lavoro nella roadmap rivista
  introduce esecuzione concorrente di celle, quindi non urgente, ma va
  ricordato se emerge quel bisogno.
- **Ctrl+S/Cmd+S nativo non raggiunge il salvataggio del notebook.**
  Verificato via bytecode decompilato: l'azione a cui la keymap di
  default lega quella scorciatoia in questa piattaforma pinnata è
  `SaveAll`, non `SaveDocument`, e chiama solo
  `FileDocumentManager.saveAllDocuments()`, che salva solo `Document`
  registrati su un `VirtualFile` -- quelli delle CodeCell non lo sono, di
  proposito. Bottone "Save Notebook" esplicito è il meccanismo garantito
  oggi; uno shortcut locale best-effort è già presente ma non copre tutti
  gli stati di focus. Punto (d) della roadmap rivista.
- **Editing strutturale assente** (vedi deviazione 3 sopra) -- punto (c)
  della roadmap rivista.
- **UI del notebook editor ancora un placeholder minimale** -- punto (e)
  della roadmap rivista.
- **Race sulle porte ZMQ**: porte chiuse prima che il kernel le riapra.
  Prassi standard (`jupyter_client` fa lo stesso) ma occasionalmente
  flaky. Non risolto.
- **Discoverability**: IntelliJ 2025.1 bundla un plugin Jupyter proprio
  (`intellij.jupyter`) che accetta anch'esso `.ipynb`; entrambi i
  provider usano `HIDE_DEFAULT_EDITOR` non `HIDE_OTHER_EDITORS`, quindi
  chi apre un `.ipynb` per la prima volta vede di default la tab del
  plugin bundled, non "Jupyter Notebook". Non risolto, solo annotato --
  prossimo tentativo se diventa un problema reale: `<fileEditorProvider
  order="first">`.

### Risolto (tracciato per memoria storica)

- Late-joiner SUB (PR3): `Thread.sleep(300)` sostituito da handshake reale
  `kernel_info_request`/iopub-idle. 0/15 fallimenti misurati contro 7/20
  senza attesa.
- Starvation del canale `control` durante `Interrupt` (PR3): risolto
  isolando `control` su un thread dedicato, separato da `shell`/`iopub`.
- Duplicato `dev.jupyterspike.kernel.ExecutionEvent` nel modulo plugin
  (pre-PR2): il ToolWindow ora importa il tipo reale da
  `dev.jupyterspike.application.kernel`, nessun duplicato residuo.

### Note operative (non debiti, promemoria build)

- `kotlinx-serialization-json` è `implementation` in `jupyter-infrastructure`
  -- se compare `NoSuchMethodError` a runtime, passare a `compileOnly`
  (la piattaforma ne bundla già una versione).
- `kotlinx-coroutines` non va mai dichiarato nel modulo plugin (lo fornisce
  la piattaforma).
- Versione piattaforma `2025.1.3` in `gradle.properties` è un segnaposto,
  verificarla prima di ogni build.

## Roadmap rivista: lavori rimanenti

Ordinata secondo l'uso reale (sezione ordine proposto in fondo), non
secondo la numerazione del piano originale.

### (a) Link cliccabili nell'output -- ✅ FATTO

Commit `9142377`. Riportato qui solo per completezza del formato
"scope/criteri/rischi" richiesto, non è più lavoro da pianificare.

**Scope realizzato**: `CodeCellView` usa `JEditorPane` HTML al posto di
`JTextArea`. Solo URL `http`/`https` diventano `<a href>`; qualunque altro
schema (`javascript:`, `file:`, `data:`...) resta testo semplice, sia al
rendering sia -- controllo indipendente, seconda barriera -- al click
(`isAllowedLinkScheme`).

**Criteri di accettazione (verificati)**: URL http/https riconosciuti e
cliccabili; URL con schema pericoloso mai cliccabili; testo senza URL
invariato. Test in `CodeCellViewTest`.

**Rischi incontrati**: nessuno bloccante. `BrowserUtil.browse()` verificato
via bytecode decompilato prima dell'uso.

### (b) Run All / esecuzione sequenziale con stop al primo errore -- ✅ FATTO

Commit `e576749`. Riportato per lo stesso motivo di (a).

**Scope realizzato**: `NotebookIntent.ExecuteAll` esegue ogni CodeCell in
ordine, una alla volta, fermandosi al primo `ExecutionEvent.Error`
(`stop_on_error`, comportamento di default di Jupyter reso esplicito).
`Interrupt` durante Run All cancella l'intera sequenza
(`NotebookController.runAllJob`), non solo la cella in corso.

**Criteri di accettazione (verificati)**: ordine di esecuzione rispettato;
stop al primo errore, celle successive mai eseguite; Interrupt ferma
tutto; `executingCells` mai con più di una cella durante Run All. Test in
`NotebookControllerTest` e `JupyterFileEditorControllerWiringTest`
(incluso un test con kernel Python reale, 3 celle di cui una fallisce).

**Rischi incontrati**: nessuno bloccante.

### (c) Editing strutturale: aggiungere, eliminare, riordinare celle

**Scope**:
- Nuovi `NotebookIntent` (nomi indicativi): `InsertCell`, `DeleteCell`,
  `MoveCell` -- mutazioni pure in memoria come `UpdateSource`, stesso
  pattern (no repository, `isDirty = true`).
- Nuovi use case in `jupyter-application` analoghi a `UpdateCellSource`
  per la mutazione della lista celle del `Notebook`.
- `NotebookEditorPanel` deve smettere di essere "costruito una volta,
  fisso" (debito esplicito, PR5) e diventare capace di
  aggiungere/rimuovere/riordinare i propri componenti Swing a runtime,
  con gestione Disposer corretta per ogni `CodeCellView`
  aggiunto/rimosso -- mai un leak di Editor nativo, mai un doppio
  dispose.
- UI: controlli per aggiungere cella (dove? probabilmente sotto ogni
  cella, o in coda al notebook), eliminare cella (per-cella), riordinare.
  Riordino: raccomando frecce su/giù come primo passo, non drag&drop
  (vedi rischi) -- decisione finale spetta a (e), vedi ordine proposto.
- `NotebookUiState.selectedCell` esiste già ma non risulta ancora
  collegato a un'azione UI reale -- verificare/completare come
  prerequisito, serve per sapere "dove" inserire/eliminare.
- Reload da modifica esterna (già implementato, punto fuori scope per
  cambiamenti strutturali) resta invariato: un cambiamento strutturale
  *esterno* al file resta non supportato (avviso, non reload) anche dopo
  questo lavoro -- è un caso diverso da un editing strutturale *locale*,
  che invece diventa supportato.

**Criteri di accettazione**:
- Aggiungere una cella (codice o markdown) in una posizione qualsiasi
  aggiorna stato e UI; la nuova cella è immediatamente editabile/eseguibile
  se di tipo codice.
- Eliminare una cella la rimuove da stato e UI; il suo Editor nativo (se
  CodeCell) viene disposed correttamente -- verificabile con lo stesso
  pattern `EditorFactory.getInstance().allEditors` già usato nei test
  esistenti (`JupyterFileEditorProviderTest`).
- Riordinare celle aggiorna l'ordine in memoria e visivamente; l'ordine
  persiste al salvataggio (array `cells` nell'ordine giusto nel `.ipynb`).
- **Test di ciclo, non solo di singola operazione**: aggiungere ed
  eliminare celle ripetutamente (es. 30 cicli add/delete) in una sessione
  e verificare che `EditorFactory.getInstance().allEditors` torni
  esattamente al conteggio di partenza dopo ogni ciclo. Il rischio reale
  qui non è la singola add/delete (quella la si nota subito se rotta) --
  è il leak che si accumula silenziosamente sessione lunga dopo sessione
  lunga, mai al primo colpo. Un test che verifica solo "elimino una
  cella, il suo Editor sparisce" non lo cattura.
- nbformat prodotto resta valido (riparsabile da `NotebookJsonCodec`).
- Undo/redo: il piano originale (PR5) lo cita come acceptance criterion
  mai implementato. Decisione esplicita richiesta qui: raccomando di
  **rimandarlo ancora**, annotato -- l'uso reale (utente singolo,
  esecuzione step-by-step, non refactoring di codice) non lo rende
  urgente, e aggiungerlo qui rischia di raddoppiare lo scope di questo
  lavoro.

**Rischi noti**:
- **Il rischio vero non è l'editing, è il lifecycle degli Editor nativi
  sotto uso ripetuto.** `CodeCellView.dispose()` chiama
  `EditorFactory.getInstance().releaseEditor(editor)` dentro
  `ApplicationManager.getApplication().invokeAndWait { ... }` --
  necessario perché `releaseEditor()` pretende EDT, ma
  `Disposer.dispose()` non garantisce di essere chiamato da EDT. Finora
  quel percorso viene esercitato una volta per file (chiusura del tab).
  Con editing strutturale, `DeleteCell` lo esercita ad ogni singola
  eliminazione -- lo stesso percorso, ma su un ordine di grandezza di
  chiamate in più nella stessa sessione. Un bug di threading o di doppio
  dispose che oggi non si manifesta mai (un solo dispose per file, quasi
  sempre già su EDT perché la chiusura di un tab lo è) può diventare
  visibile solo dopo N eliminazioni ravvicinate. Non c'è un pezzo di
  codice nuovo da scrivere per "risolverlo" prima di iniziare -- il punto
  è che il criterio di accettazione sopra (test di ciclo) è quello che
  lo cattura, non una review del codice esistente.
- Drag&drop per il riordino in Swing/IntelliJ Platform è complesso da
  fare bene (drop target, feedback visivo) -- rischio concreto di scope
  creep se non si fissa da subito l'alternativa più semplice (frecce
  su/giù) come primo passo, rimandando drag&drop a un lavoro separato se
  mai servirà.
- Default per "che tipo di cella creare quando aggiungo" non deciso --
  probabilmente CodeCell (l'uso reale è script step-by-step), ma va
  deciso esplicitamente, non lasciato implicito nel codice.

### (d) Integrazione Cmd+S/Ctrl+S con il notebook editor

**Vincolo di partenza (accertato, non ipotesi)**: `SaveAllAction` (a cui
la keymap di default lega Ctrl+S/Cmd+S in questa piattaforma pinnata --
non `SaveDocument`, verificato in `keymaps/$default.xml`) chiama solo
`FileDocumentManager.saveAllDocuments()`, che salva esclusivamente
`Document` registrati su un `VirtualFile`. I `Document` dei `CodeCellView`
non lo sono, di proposito (il source vive nel modello di dominio, non su
disco, finché non c'è un Save esplicito) -- quindi Ctrl+S nativo non può
strutturalmente raggiungere il salvataggio del notebook senza un
cambiamento più profondo di quanto fatto finora.

**Scope (opzioni da valutare, non ancora una decisione)**:
1. Tenere lo stato attuale: bottone Save esplicito + shortcut locale
   best-effort legato dinamicamente a `SaveAll` (già fatto, scoped al
   focus tree dell'editor). Costo zero, ma inaffidabile quando il focus
   non è dentro l'Editor di una cella.
2. Shortcut locale più aggressivo: `registerCustomShortcutSet` con
   `WHEN_IN_FOCUSED_WINDOW` invece che scoped stretto al focus tree --
   copre più stati di focus (es. click su un bottone della toolbar) ma
   rischia di intercettare Ctrl+S anche quando l'utente si aspetta il
   comportamento di default altrove nella stessa finestra IDE.
3. Rendere i `Document` delle CodeCell davvero VFS-backed: cambiamento
   architetturale profondo, probabilmente sproporzionato rispetto al
   valore -- il bottone Save già copre bene l'uso reale (utente singolo,
   non un workflow "Ctrl+S ossessivo" da editing di codice tradizionale).
4. `FileDocumentManagerListener`/hook pre-salvataggio globale: da
   investigare se esiste un extension point che si attiva prima che
   l'IDE tenti `saveAllDocuments()`, per agganciarci il Save del
   notebook -- non verificato in questo lavoro.

Raccomandazione: opzione 2 come primo passo pragmatico; opzione 4 solo se
2 si dimostra insufficiente nell'uso reale; 3 solo se emerge un bisogno
concreto che 1/2/4 non coprono.

**Criteri di accettazione**:
- Con focus in un punto qualsiasi dell'editor notebook (non solo dentro
  una cella), Ctrl+S/Cmd+S salva.
- Nessuna interferenza con Ctrl+S in altri editor della stessa finestra
  IDE quando il focus è lì.
- Il bottone Save esplicito resta comunque garantito, a prescindere dal
  successo del tentativo di intercettazione -- non deve mai regredire.

**Rischi noti**:
- Comportamento della keymap/dispatch di IntelliJ Platform in quest'area
  non è completamente documentato pubblicamente -- richiede altra verifica
  via bytecode decompilato, stessa disciplina già usata, non assunzioni.
- Possibile conflitto quando l'utente ha aperte sia la tab "Jupyter
  Notebook" sia quella del plugin Jupyter bundled di IntelliJ per lo
  stesso file (problema di discoverability già annotato) -- comportamento
  di Ctrl+S in quello scenario non ovvio.
- **Valore/rischio basso**: dato che il bottone Save già copre il caso
  reale, questo lavoro rischia di essere rifinitura cosmetica -- vale la
  pena confermare con l'utente prima di investirci, non darlo per
  scontato come priorità.

### (e) Revisione UI del notebook editor

**Scope**: il pannello notebook oggi è un `BoxLayout` verticale minimale
(`CELL_SPACING = 8px` hardcoded, nessuna separazione visiva tra celle
oltre lo spazio vuoto), nato come placeholder durante PR5. Aree da
rivedere:

- **Spaziatura/separazione tra celle**: serve un confine visivo chiaro
  (bordo leggero coerente col tema, non solo spazio vuoto).
- **Indicatori di esecuzione**: oggi un bordo arancione hardcoded
  (`BorderFactory.createLineBorder(JBColor.ORANGE, 2)`) + label di testo
  "running...". Valutare componenti più idiomatici della piattaforma
  (`AnimatedIcon.Default` per uno spinner, `JBLoadingPanel`) invece di un
  bordo colorato statico.
- **Scroll con notebook lunghi**: c'è un `JBScrollPane` esterno attorno
  all'intero pannello, ma nessuna virtualizzazione -- con notebook lunghi
  (decine di celle, ognuna con un Editor nativo reale vivo) il costo non è
  mai stato misurato. Da capire se serve lazy-loading/virtualizzazione
  degli Editor fuori schermo o se, per l'uso reale (notebook di lavoro,
  non enormi), non serve.
- **JBUI/JBColor ovunque**: verificare ogni `Dimension`/`Border`/`Color`
  nei file coinvolti (`CodeCellView`, `NotebookEditorPanel`,
  `MarkdownCellView`, `JupyterFileEditor`) e sostituire valori hardcoded
  con equivalenti `JBUI.scale()`/`JBColor` dove manca.
- **Posizione dei controlli**: oggi Run/Run All/Interrupt/Save sono tutti
  in un'unica riga `JPanel`/`FlowLayout` in cima all'editor, con `JButton`
  testuali (non icone) -- un placeholder. Con l'arrivo di (c) (editing
  strutturale) si aggiungeranno controlli per aggiungere/eliminare/
  riordinare celle: decidere ORA dove vanno (toolbar principale? per
  cella? entrambi?) prima che (c) li aggiunga senza un piano. Valutare
  una vera `ActionToolbar` di IntelliJ Platform (icone, non `JButton` con
  testo) al posto dell'attuale.

**Criteri di accettazione**:
- Nessuna regressione funzionale: Run/Run All/Interrupt/Save/link
  cliccabili/editing continuano a funzionare esattamente come oggi, solo
  con aspetto rivisto.
- Ogni colore/dimensione hardcoded rivisto usa JBUI/JBColor, o è
  esplicitamente giustificato perché non applicabile.
- Notebook leggibile e usabile sia in tema chiaro sia scuro dell'IDE
  (verifica manuale in entrambi).
- Controlli toolbar scopribili senza serve leggere il codice per capire
  cosa fanno (tooltip se diventano icone-only).

**Rischi noti**:
- Lavoro di design puro, senza criteri "corretto/sbagliato" oggettivi
  come per la logica -- rischio di iterare a lungo senza una definizione
  chiara di "fatto". Serve uno screenshot/mockup di riferimento PRIMA di
  scrivere Swing, non durante.
- Se non sequenziato bene rispetto a (c), rischio di ridisegnare gli
  stessi componenti due volte -- vedi ordine proposto sotto: la parte
  strutturale di questo lavoro (layout dinamico, posizione controlli) è
  un prerequisito di (c), non il contrario.
- Se si sceglie una vera `ActionToolbar` IntelliJ, altra API da
  verificare via bytecode decompilato prima dell'uso, come per tutto il
  resto di questo modulo.

## Ordine proposto per (c), (d), (e)

(a) e (b) sono già fatti, non entrano nella sequenza. Ordine raccomandato
per il resto:

**1. (e1) -- solo la parte strutturale di (e), tenuta stretta -- ✅ FATTO**:
due cose sole, non di più.
- `NotebookEditorPanel` diventa ricostruibile per singola cella (aggiungi/
  rimuovi un componente a runtime), non più costruito una volta e fisso.
  Realizzato con `NotebookEditorPanel.updateCells(Notebook)`: diffa contro
  `renderedCellIds`, crea/dispone solo i `CodeCellView` (con relativo
  `Editor` nativo) per celle effettivamente aggiunte/rimosse, riusa i
  componenti esistenti per le celle invariate (Swing `removeAll`/`add` per
  il riordino, che non tocca `Editor`/`Document`). No-op se la lista di
  `CellId` non cambia, per non pagare un pass ad ogni emissione dello
  StateFlow. `JupyterFileEditor.observeController` la chiama ad ogni
  emissione di `NotebookUiState` -- ancora nessuna UI che *provoca* un
  cambiamento della lista celle (quello è (c)), ma il pannello ora reagisce
  correttamente se succede.
- Un posto DEFINITO per i controlli (toolbar principale vs per-cella) --
  "definito" vuol dire: la decisione è presa e basta, non un'esplorazione
  di alternative. Se emergono dubbi su look&feel, icone, tooltip, quello è
  (e2), non (e1). Realizzato: `JupyterFileEditor.notebookToolbar` (Run
  All/Save/Interrupt oggi, "aggiungi cella" di (c) domani) e
  `CodeCellView.cellToolbar` (Run oggi, elimina/sposta di (c) domani) --
  entrambi già esistevano come JPanel anonimi, ora sono campi nominati con
  commento esplicito sul loro ruolo futuro, nessun cambiamento di layout o
  aspetto.

**Criterio di accettazione verificato**: test di ciclo (30 iterazioni
insert/remove via `updateCells`, non singola operazione) in
`NotebookEditorPanelLifecycleTest` -- `EditorFactory.getInstance().allEditors`
torna al conteggio di partenza dopo ogni ciclo, e la dimensione dell'albero
Disposer (letta via reflection su `Disposer.getTree()`, non c'è API pubblica
per questo conteggio) non cresce.

Esplicitamente FUORI da (e1): colori, indicatori di esecuzione, JBUI/
JBColor, spaziatura, `ActionToolbar` vs `JButton` -- tutto quello che è
"come deve apparire" invece di "dove va e come si ricostruisce" resta in
(e2). Il rischio concreto qui è che "decidere dove vanno i controlli"
scivoli in un giro di design aperto (icone? testo? quale toolbar?) --
(e1) deve chiudersi con una struttura funzionante e basta, non con
un'estetica rifinita.

**2. (c)**: editing strutturale delle celle, costruito su un pannello già
pensato per essere dinamico (da 1) e con i controlli già posizionati (da
1) invece di inventare entrambi al volo mentre si implementa l'editing.

**3. (e2) -- il resto di (e)**: rifinitura estetica (JBUI/JBColor,
indicatori di esecuzione, spaziatura, eventuale virtualizzazione dello
scroll). Nessuna dipendenza da (c) o (e1) al di là di quanto già fatto in
1 -- può slittare, essere fatta in parallelo, o rimandata senza bloccare
nient'altro.

**4. (d)**: in qualsiasi momento, indipendente da tutto il resto, o
esplicitamente posposto a data da destinarsi. Valore/rischio più basso di
(c) ed (e) rispetto all'uso reale accertato -- il bottone Save esplicito
già copre il caso d'uso reale (utente singolo, workflow step-by-step, non
editing di codice tradizionale "Ctrl+S ogni 10 secondi"). Non merita di
bloccare o essere sequenziato rispetto a niente.

**Perché non l'ordine (a)-(e) come elencato**: la domanda esplicita
dell'utente -- "la revisione UI ha senso prima o dopo l'editing
strutturale?" -- ha una risposta netta solo se si scorpora (e) in due
parti. Fare (e) intera prima di (c) rischierebbe di progettare
rifiniture estetiche (indicatori, colori) che poi (c) potrebbe voler
modificare comunque aggiungendo nuovi controlli; fare (c) prima di (e)
del tutto rischia di costruire l'editing strutturale su un layout
statico che va poi rifatto. Separare "struttura" (prerequisito reale di
c) da "estetica" (indipendente) risolve entrambi i rischi senza bloccare
inutilmente il lavoro a più alto valore per l'uso reale (c).
