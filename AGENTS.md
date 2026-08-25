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
Kotlin/IntelliJ Platform, senza server Jupyter. Fa: avvio kernel, invio
`execute_request`, streaming di `ExecutionEvent` via `Flow`, in una
ToolWindow minimale. Non fa: parsing `.ipynb`, editor nativo per celle,
rendering JCEF, persistenza -- quello è il piano di porting completo
(`jupyter-jetbrains-porting-plan.md`), non questo spike.

Prossimo passo pianificato: sostituire lo `Thread.sleep(300)` euristico
dopo il connect di iopub (`KernelClient.start()`) con un handshake
`kernel_info_request`/reply sul canale shell -- non soggetto al problema
del late-joiner SUB, a differenza di un delay fisso. Vedi README e
commento in `KernelClient.kt` per l'evidenza empirica del problema attuale.
