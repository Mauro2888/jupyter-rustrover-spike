# AGENTS.md

Regole per chiunque (umano o agente) lavori su questo repo.

## Commit

- Oggetto in una riga, imperativo, sotto i 72 caratteri.
  Esempio: "Aggiungi handshake kernel_info per il late-joiner iopub".
- Corpo solo se serve spiegare il *perché*, non il *cosa* -- il cosa si
  vede dal diff.
- Mai "Co-Authored-By: Claude" o firme simili.
- Mai menzionare Claude, Anthropic, o strumenti AI nei messaggi di commit.
- Un commit = un cambiamento logico. Non accorpare cambiamenti
  concettualmente separati (es. fix del codec + aggiunta test) nello
  stesso commit.
- Prima di ogni commit: `./gradlew build` deve passare. Mai committare
  codice rotto, nemmeno temporaneamente.

## Debiti tecnici

I debiti tecnici noti vanno annotati come commento nel codice, vicino al
punto rilevante -- non solo nel README. Chi legge il file deve poterli
vedere senza dover cercare nella doc.

## Stato del progetto

Spike per validare il transport ZMQ verso un kernel Jupyter reale da
Kotlin/IntelliJ Platform, senza server Jupyter, che si sta trasformando nel
porting completo un modulo alla volta (`jupyter-jetbrains-porting-plan.md`).
Ad oggi: `jupyter-domain` (modello notebook, PR 1), `jupyter-application`
(porta `KernelGateway`, use case, `NotebookController` MVI con `state`/
`events`, PR 2 + PR 6), `jupyter-infrastructure` (`JupyterKernelGateway` su
ZMQ reale, PR 3), `jupyter-platform` (`IntellijNotebookRepository`,
`JupyterFileEditorProvider`, editor nativi per code cell via
`NotebookEditorPanel`/`CodeCellView`, PR 4 + PR 5) più il modulo plugin
root, che bundla anche `jupyter-platform` oltre a
`JupyterToolWindowFactory` -- entrambi i soli moduli con dipendenza
IntelliJ Platform.

**Collegamento PR 3+5+6 (non una PR numerata del piano, precede/abilita
PR 7/8)**: `JupyterFileEditor` ora possiede un `NotebookController` vero,
con `JupyterKernelGateway` reale come `KernelGateway` -- kernel avviato
lazy al primo Run/Interrupt (mai all'apertura del file), bottone Run per
cella, Interrupt a livello di notebook, indicatore di esecuzione e
un'area di output MINIMALE ed ESPLICITAMENTE TEMPORANEA (testo grezzo da
`controller.events`, sostituita di netto dal renderer JCEF in PR 7).
Verificato manualmente in sandbox (non solo test automatici): apertura,
Run con output reale, Interrupt che taglia davvero un `time.sleep()` in
corso, chiudi/riapri -- tutti passati. Non fa ancora: editing di celle
collegato a `UpdateCellSource`, salvataggio, rendering JCEF, output
applicato alla `Cell` nel dominio (PR 7/8).

**Scoperta dalla verifica manuale**: IntelliJ IDEA 2025.1 bundla un plugin
Jupyter reale (id `intellij.jupyter`, `JupyterDSFileEditorProvider`, JCEF,
read-only senza abbonamento) che accetta `.ipynb` anch'esso. Entrambi i
provider usano `FileEditorPolicy.HIDE_DEFAULT_EDITOR` (nessuno dei due usa
`HIDE_OTHER_EDITORS`), quindi coesistono come tab separate in basso
nell'area editor -- il nostro è quello chiamato "Jupyter Notebook". Non è
un bug, ma un problema di discoverability da tenere presente: chi apre un
`.ipynb` per la prima volta vede di default la tab del plugin bundled, non
la nostra. Non risolto, solo annotato.

**Link cliccabili nell'output + Run All (non una PR numerata del piano)**:
due funzionalità mirate al caso d'uso reale di questi notebook (dataset,
log, risposte di API esterne -- testo con URL, non grafici o HTML ricco),
scelte apposta al posto di anticipare PR 7. `CodeCellView` ora usa un
`JEditorPane` HTML al posto della `JTextArea` per rendere cliccabili gli
URL `http`/`https` nell'output; qualunque altro schema (`javascript:`,
`file:`, `data:`...) resta testo semplice sia al rendering sia -- seconda
barriera indipendente -- al click, perché l'output viene da un kernel/API
esterno non fidato. `NotebookIntent.ExecuteAll` (nuovo) esegue tutte le
CodeCell in ordine, una alla volta, fermandosi alla prima che produce un
errore (`stop_on_error`, comportamento di default di Jupyter, esplicitato
nel codice invece che lasciato implicito); Interrupt durante Run All
cancella l'intera sequenza (`NotebookController.runAllJob`), non solo la
cella in corso.

**Editing e salvataggio delle celle (non una PR numerata del piano; chiude
il buco lasciato aperto da PR 4/PR 5)**: PR 4 pianificava il salvataggio
("save behavior is deterministic", "no VFS writes on every keystroke") ma
non l'ha mai implementato; PR 5 ha creato gli Editor nativi per le
CodeCell ma li ha lasciati senza editing collegato. Tre pezzi, tre commit:

1. Editing: `CodeCellView` ha un `DocumentListener` con debounce (400ms di
   inattività, non su perdita di focus -- Run/Run All/Interrupt sono
   bottoni della toolbar raggiungibili senza mai lasciare il focus
   dell'Editor) che dispatcha `NotebookIntent.UpdateSource`.
   `NotebookController.handleUpdateSource` è mutazione pura in memoria
   (mai `UpdateCellSource`, che farebbe load+save sul repository a ogni
   chiamata) con un guard esplicito no-op se il source non cambia --
   il guard anti-ricorsione su cui si basa il punto 3.
2. Dirty flag + Save: `NotebookUiState.isDirty` (true dopo `UpdateSource`,
   false dopo `NotebookIntent.Save`, nuovo) e `saveVersion` (contatore, per
   distinguere "niente da salvare" da "salvataggio appena completato").
   `JupyterFileEditor.isModified()` ora legge `isDirty` davvero e
   spinge `PROP_MODIFIED` sulle transizioni. **Non collegato a Ctrl+S/Cmd+S
   nativo**: decompilato il bytecode dell'azione a cui questa piattaforma
   lega davvero quella scorciatoia di default (`SaveAll`, non
   `SaveDocument` -- verificato in `keymaps/$default.xml`) e chiama solo
   `FileDocumentManager.saveAllDocuments()`, che tocca solo `Document`
   registrati su un `VirtualFile`: quelli delle CodeCell non lo sono mai,
   di proposito. Bottone "Save Notebook" esplicito come meccanismo
   garantito; uno shortcut locale legato dinamicamente allo stesso tasto
   risolto dalla keymap attiva è un secondo tentativo best-effort.
3. Modifiche esterne: un `BulkFileListener` su `VirtualFileManager.VFS_CHANGES`
   ricarica il notebook se il `.ipynb` cambia fuori dall'IDE e non ci sono
   modifiche locali pendenti (altrimenti avvisa, non sovrascrive mai in
   silenzio); un cambiamento strutturale del file (celle
   aggiunte/rimosse/riordinate) resta esplicitamente fuori scope, avvisato
   anziché ignorato -- `NotebookEditorPanel` costruisce le cell view una
   volta sola (PR 5) e non c'è dove mettere una cella nuova.

Fuori scope, dichiarato: editing strutturale delle celle (serve prima una
UI per farlo) ed editing di celle markdown/raw.

**(e1) -- NotebookEditorPanel ricostruibile + posto per i controlli (roadmap
rivista, sezione (e1), prerequisito strutturale di (c))**: `NotebookEditorPanel`
non è più "costruito una volta e fisso" (debito PR5) -- `updateCells(Notebook)`
diffa contro la lista di celle già renderizzata e crea/dispone solo i
`CodeCellView` (Editor nativo incluso) per celle aggiunte/rimosse, riusando i
componenti delle celle invariate invece di ricostruire tutto (no-op se la
lista di `CellId` non cambia). `JupyterFileEditor` la chiama ad ogni
emissione dello StateFlow del `NotebookController` -- nessuna UI ancora
*provoca* un cambio della lista celle (quello è (c)), ma il pannello reagisce
correttamente se succede. Criterio di accettazione concordato -- test di
CICLO, non di singola operazione (`NotebookEditorPanelLifecycleTest`, 30
iterazioni insert/remove): `EditorFactory.getInstance().allEditors` torna
esatto al conteggio di partenza dopo ogni ciclo, e la dimensione dell'albero
Disposer (letta via reflection, nessuna API pubblica per contarla) non
cresce. Posto per i controlli reso esplicito senza toccarne l'aspetto:
`JupyterFileEditor.notebookToolbar` (notebook-level) e
`CodeCellView.cellToolbar` (per-cella) sono ora campi nominati con commento
sul loro ruolo futuro -- erano già JPanel separati, solo non nominati.
Esplicitamente FUORI scope qui (rimandato a (e2)): colori, indicatori di
esecuzione, JBUI/JBColor, `ActionToolbar` vs `JButton`.

Prossimo passo pianificato: PR 7 (rendering JCEF -- prima superficie con
contenuto non fidato, HTML/JS del notebook, primo requisito di sicurezza
esplicito del piano). Rimandata di proposito anche dopo queste
funzionalità: il link cliccabile copre il caso d'uso reale di questi
notebook senza bisogno di aprire quella superficie.

Debiti di concorrenza risolti finora, entrambi dello stesso tipo (un
thread monopolizzato da un loop bloccante che affama un altro task sullo
stesso dispatcher): lo `Thread.sleep(300)` del late-joiner SUB (PR 3, vedi
README "Punti fragili noti" e `JupyterKernelGateway.awaitKernelInfoReply()`),
e `interrupt()` mai inviato durante un ciclo infinito perché `control`
condivideva il thread di `execute()` (PR 3, risolto isolando `control` su
un dispatcher/thread dedicato).
