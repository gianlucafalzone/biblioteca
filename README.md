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

Per ora il catalogo vive sul telefono. La sincronizzazione fra più telefoni (Firebase) arriverà dopo: ogni scheda
ha già un identificativo unico, la data dell'ultima modifica e il segno di cancellazione che serviranno a
sincronizzarla. Nel frattempo, se più telefoni catalogano insieme:

1. date a ciascuno un punto di partenza diverso per l'inventario (omino › Numerazione dell'inventario: 1, 5001, 10001…);
2. dividetevi gli scaffali;
3. unite il lavoro esportando da un telefono e importando sull'altro.

## Installazione

L'ultima versione si scarica da <https://github.com/gianlucafalzone/biblioteca/releases/latest>, file
`biblioteca.apk`. La prima volta Android chiede di permettere l'installazione dal browser. Poi gli aggiornamenti si
installano dall'app stessa: si scaricano con la barra che mostra i MB e la percentuale (e si può annullare), poi
Android chiede solo «Installa».

## Come si costruisce

GitHub Actions costruisce e prova l'app a ogni modifica ([.github/workflows/android.yml](.github/workflows/android.yml)).
Su `main` la pubblica come release. Segreti del repository (Settings › Secrets and variables › Actions):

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
