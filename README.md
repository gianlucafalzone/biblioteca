# Biblioteca

App Android per catalogare la biblioteca scolastica: si inquadra il codice a barre sul retro del libro, l'app legge
l'ISBN e cerca titolo, autori, editore, anno e copertina. Ogni copia ha il suo numero di inventario e la sua
collocazione.

## Cosa fa

- **Scansione** del codice a barre (ISBN-13) con la fotocamera, sul telefono e senza rete (ML Kit). Si può anche
  scrivere l'ISBN a mano, a 10 o 13 cifre.
- **Dati del libro** da Google Books, con Open Library come riserva. Se non si trova niente, si compila a mano.
- **Genere** in italiano (Narrativa, Giallo, Fantasy, Horror, Ragazzi…), tradotto dalle categorie di Google o scelto
  da un elenco, e **trama** breve, presa dalla descrizione dell'editore e accorciata a qualche frase.
- **Raffica**: per catalogare uno scaffale intero. Ogni libro nuovo si salva subito con il prossimo numero di
  inventario e la collocazione scritta in basso. Se manca la rete, il libro resta «da completare» e si completa poi
  dal menu dell'omino.
- **Già in catalogo**: se il libro c'è già, l'app propone di aggiungere un'altra copia.
- **Libri senza ISBN**: con la foto del frontespizio (la pagina interna col titolo) l'app legge il testo sul
  telefono e propone titolo, autore, editore e anno. Si correggono toccando le righe lette. Si apre da «Senza ISBN»
  nella scansione o da «Leggi il frontespizio» nella scheda. La foto è a qualità piena e prima dello scatto l'app mette a fuoco (anche
  dove si tocca). Poi cerca il libro per titolo e autore su Google Books e, con poche risposte o quota finita, su
  Open Library. Corregge le lettere che l'OCR confonde («delia» → «della») e, se non trova niente, riprova togliendo
  una parola alla volta. Mostra i libri trovati, i più simili per primi, con la copertina: toccando quello giusto arrivano genere, trama e copertina. Editore e anno restano
  quelli letti, perché Google può avere un'altra edizione.
- **Completa i dati da Google** (menu dell'omino): richiede a Google i libri letti senza rete e quelli che hanno preso i dati
  solo da Open Library perché quel giorno la quota era finita. Si ferma quando Google smette di rispondere e la volta
  dopo riparte da lì. I libri che Google non conosce sono segnati e non si richiedono.
- **Catalogo** con ricerca per titolo, autore, editore, ISBN, numero di inventario e collocazione. I titoli sono in
  ordine senza l'articolo («Il nome della rosa» va sotto la N).
- **Esportazione in CSV** per Excel, che serve anche come copia di sicurezza. **Importazione** da un CSV esportato
  dall'app o da un registro già fatto in Excel: le colonne si riconoscono dal nome.
- **Menu dell'omino** (in alto a destra, come negli Effemeridi): aggiungere un libro a mano, completare i dati da
  Google, numerazione dell'inventario, esportare e importare, versione, link per un altro telefono. Il pallino rosso
  sull'omino dice che c'è un aggiornamento.

## Catalogo comune (NAS)

Ogni telefono tiene il suo catalogo e funziona anche senza rete. Il **catalogo comune** è un piccolo server sul NAS
di casa (cartella [server/](server/), Flask e SQLite in Docker, come Casa e TaskPing) che lo condivide fra i
telefoni. Prima o poi arriverà Firebase; lo scambio dei dati resta lo stesso.

- **Sincronizzazione** (`Sync.kt` nell'app, `server/biblioteca_server/store.py`): il telefono manda le schede
  cambiate e non ancora mandate (libri e copie, anche cancellate) e riceve quelle cambiate dagli altri dopo l'ultima
  volta (il «cursore»). Fra due versioni della stessa scheda vince la più recente. Succede da sola aprendo il
  catalogo (al più ogni 20 secondi) e da omino › Catalogo comune › Sincronizza ora.
- **Stesso libro su due telefoni** (stesso ISBN, catalogato prima di collegarli): il server li unisce in uno solo,
  riempie i campi vuoti e sposta le copie. Non si doppia.
- **Numeri di inventario**: il prossimo numero è uno dopo il più alto che il telefono conosce, quindi anche quelli
  degli altri telefoni già sincronizzati. Se due telefoni senza rete danno lo stesso numero, il sito e il menu
  dell'app li segnalano come «numeri doppi». Per chi lavora spesso senza rete resta la numerazione per telefono
  (omino › Numerazione dell'inventario: 1, 5001, 10001…).
- **Il sito** (dal computer): il catalogo con la ricerca, «Scarica per Excel» (lo stesso CSV dell'app, che si
  importa anche sul telefono) e **Telefoni**, dove si aggiunge un telefono (nome → chiave, link e QR) e lo si toglie.
- **Collegare un telefono**: sul sito Telefoni › Aggiungi, poi nell'app omino › Collega al catalogo comune: si apre
  la fotocamera dell'app (`QrActivity`), si inquadra il QR del sito e il telefono prende indirizzo e chiave da solo.
  Se la fotocamera non va, «Scrivi a mano». Il link `biblioteca://collega` del QR apre l'app anche dalla fotocamera
  del telefono (chiede conferma). Alla prima
  sincronizzazione il catalogo del telefono va sul NAS e arrivano i libri degli altri.
- **Solo libri e copie**: nessun dato di persone. Se un giorno ci saranno i prestiti con i nomi degli studenti, il
  NAS di casa non è il posto giusto per quei dati.

Senza catalogo comune, se più telefoni catalogano insieme: numerazione diversa per ciascuno, scaffali divisi, e il
lavoro si unisce esportando da un telefono e importando sull'altro.

### Sul NAS

Porta **8087** (8085 TaskPing, 8086 Casa, 8080 QTS). Cartella `/share/Container/biblioteca`. Il repository è
pubblico: niente token.

**1. Scaricare e avviare**, via SSH:

```sh
cd /share/Container
docker run --rm -v /share/Container:/work -w /work alpine/git clone https://github.com/gianlucafalzone/biblioteca.git biblioteca
cd biblioteca/server && mkdir -p data && docker compose up -d --build
```

Poi da un browser in casa: http://IP-DEL-NAS:8087 → scegli la password del sito.

**2. Da fuori casa (Tailscale Funnel)**: Funnel accetta solo le porte 443, 8443 e 10000; 443 è di TaskPing e 8443 di
Casa, quindi la Biblioteca va sulla **10000**:

```sh
TS="$(getcfg Tailscale Install_Path -f /etc/config/qpkg.conf)/tailscale"
$TS funnel --bg --https=10000 8087
$TS funnel status
```

L'indirizzo pubblico (`https://NOME-DEL-NAS.ts.net:10000`) va in `server/.env`, fuori da git, così il link e il
QR dei telefoni lo usano anche se il sito è aperto dalla rete di casa:

```sh
echo 'BIBLIOTECA_SITE=https://NOME-DEL-NAS.ts.net:10000' > /share/Container/biblioteca/server/.env
cd /share/Container/biblioteca/server && docker compose up -d
```

L'app vuole l'indirizzo https (Android non manda dati in chiaro su http).

**3. Aggiornamento automatico**: il cron guarda GitHub ogni 10 minuti e, se c'è qualcosa di nuovo, scarica e
ricostruisce:

```sh
echo '*/10 * * * * sh /share/Container/biblioteca/server/aggiorna.sh auto >> /share/Container/biblioteca/server/data/aggiorna.log 2>&1' >> /etc/config/crontab
crontab /etc/config/crontab && /etc/init.d/crond.sh restart
```

A mano: `sh /share/Container/biblioteca/server/aggiorna.sh`.

**Copia di sicurezza**: il catalogo è tutto in `server/data/biblioteca.sqlite3`; basta includere la cartella nel
backup del NAS (Hybrid Backup Sync).

**Sul PC** (per provare): `cd server`, `python -m venv .venv`, `.venv/Scripts/python.exe -m pip install -r
requirements-dev.txt`, poi `.venv/Scripts/python.exe run_local.py` (http://127.0.0.1:5060) e
`.venv/Scripts/python.exe -m pytest -q`.

## Installazione

L'ultima versione si scarica da <https://github.com/gianlucafalzone/biblioteca/releases/latest>, file
`biblioteca.apk`. La prima volta Android chiede di permettere l'installazione dal browser. Poi gli aggiornamenti si
installano dall'app stessa: si scaricano con la barra che mostra i MB e la percentuale (e si può annullare), poi
Android chiede solo «Installa».

## Come si costruisce

GitHub Actions costruisce e prova l'app a ogni modifica ([.github/workflows/android.yml](.github/workflows/android.yml)).
Su `main` la pubblica come release. Le modifiche al solo catalogo comune (`server/`) non pubblicano l'app: hanno i
loro test ([.github/workflows/server.yml](.github/workflows/server.yml)). Segreti del repository (Settings › Secrets and variables › Actions):

| Segreto | Cosa |
|---|---|
| `ANDROID_KEYSTORE` | la chiave di firma della sola Biblioteca, `biblioteca.p12` in base64 |
| `ANDROID_KEYSTORE_PASSWORD` | la sua password |
| `GOOGLE_BOOKS_KEY` | facoltativa: la chiave API di Google Books |

Senza la chiave di firma l'app si costruisce lo stesso, con una firma di prova, ma non si pubblica. Gli aggiornamenti
si installano solo se firmati con la stessa chiave: non perderla.

Senza `GOOGLE_BOOKS_KEY` le richieste a Google Books sono anonime e finiscono spesso nel limite comune a tutti, quindi
l'app usa quasi solo Open Library, che ha meno dati sui libri italiani. La quota gratuita è di 1.000 ricerche al giorno e si
azzera alle 9:00 italiane. Un romanzo ne usa due: la ricerca per ISBN dà solo «Fiction», e il genere preciso è
nella scheda completa del volume. Per creare la chiave, nella Google Cloud
Console:

1. crea un progetto;
2. abilita «Books API»;
3. in Credenziali crea una «Chiave API» e limitala alla Books API e alle app Android, con pacchetto `app.biblioteca`
   e impronta SHA-1 `DA:0C:B1:8D:E1:60:EA:45:C2:E3:DD:1D:74:62:27:E1:F7:C9:19:38`.
