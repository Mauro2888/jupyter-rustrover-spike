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
(porta `KernelGateway`, use case, PR 2), `jupyter-infrastructure`
(`JupyterKernelGateway` su ZMQ reale, PR 3), `jupyter-platform`
(`IntellijNotebookRepository` + `JupyterFileEditorProvider`, PR 4) più il
modulo plugin root, che ora bundla anche `jupyter-platform` oltre a
`JupyterToolWindowFactory` -- entrambi i soli moduli con dipendenza IntelliJ
Platform. Fa: avvio kernel, invio `execute_request`, streaming di
`ExecutionEvent` via `Flow` in una ToolWindow minimale, apertura di `.ipynb`
in un editor placeholder read-only (lista celle/source). Non fa ancora:
editor nativo per celle, rendering JCEF, editing/salvataggio da UI (PR 5+).

Prossimo passo pianificato: PR 5 (editor nativo per code cell). Il debito
storico sullo `Thread.sleep(300)` del late-joiner SUB è stato risolto in
PR 3 con un handshake `kernel_info_request`/reply reale (vedi README,
sezione "Punti fragili noti", e commento in
`JupyterKernelGateway.awaitKernelInfoReply()`). Un secondo bug di
concorrenza analogo (thread dell'ioDispatcher monopolizzato da un poll loop
bloccante) impediva a `interrupt()` di essere mai inviato durante un ciclo
infinito -- risolto isolando `control` su un dispatcher/thread dedicato.
