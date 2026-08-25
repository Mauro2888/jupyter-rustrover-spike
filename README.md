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

## Cosa si riusa dopo

`kernel/` migra quasi intatto in `jupyter-infrastructure`:

| File | Destinazione |
|---|---|
| `ConnectionInfo.kt` | `infrastructure/kernel/` |
| `MessageCodec.kt` | `infrastructure/kernel/` |
| `KernelClient.kt` | diventa `JupyterKernelGateway` |
| `PythonInterpreterResolver.kt` | porta + adapter |
| `ExecutionEvent.kt` | sale nell'application layer |

`ui/` è usa-e-getta.

## Punti fragili noti

- **Race sulle porte**: le porte sono chiuse prima che il kernel le apra.
  Standard (lo fa anche `jupyter_client`) ma occasionalmente flaky.
- **SUB late joiner**: c'è uno `Thread.sleep(300)` dopo il connect di iopub.
  Misurato su 20 run reali per condizione: senza sleep si perde il primo
  output 7/20 volte (35%), con sleep=300ms 2/20 (10%) -- aiuta molto ma non
  elimina la race, è un delay fisso contro un handshake a latenza variabile.
  Fix più robusto: `kernel_info_request`/reply sul canale shell (diretto
  DEALER-ROUTER, non soggetto al late-joiner) invece di aspettare
  `status: starting` su iopub, che soffre dello stesso problema.
- **`kotlinx-serialization-json`**: dichiarato come `implementation`. Se in
  runtime arriva un `NoSuchMethodError`, passalo a `compileOnly` — la
  piattaforma ne bundla già una versione.
- **`kotlinx-coroutines` non va mai dichiarato**: lo fornisce la piattaforma.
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
