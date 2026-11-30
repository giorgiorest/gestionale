# ADR 0024 — L'APK Android sta nello storage S3, non nell'immagine web

- Stato: accettata (30/11/2026). Modifica il punto 7 di [ADR 0011](0011-app-android.md) per l'APK; gli installer Windows restano nell'immagine web ([ADR 0004](0004-app-desktop.md)).

## Contesto

L'APK veniva copiato nell'immagine web dal workflow *Release immagini* e servito da nginx. Questo lega la build Android al rilascio del server (il rilascio aspetta la build di ~9 minuti), appesantisce ogni immagine e costringe un'immagine nuova per distribuire un APK nuovo.

## Decisione

1. **Dove sta**: nel bucket dedicato `releases` dello stesso account S3 degli allegati ([ADR 0016](0016-archivio-allegati.md)), sotto `releases/android/`: `civilbeefy-<commit>.apk` e `latest.json` (versione, commit, data, dimensione, SHA-256, nome del file).
2. **Chi lo carica**: il job `apk-s3` di `release-images.yml`, solo da `main` e nell'environment `production`, con `.github/scripts/pubblica-apk-s3.sh`. Carica prima l'APK e poi il manifest, così il manifest non punta mai a un file assente. Usa una chiave **solo per quel bucket** (`S3_RELEASES_ACCESS_KEY`/`S3_RELEASES_SECRET_KEY`), mai le chiavi del server: R2 non limita le chiavi a un prefisso, quindi l'isolamento passa da un bucket separato.
3. **Chi lo serve**: `GET /api/releases/android` (modulo `rilasci/`, pubblico come la pagina `/app-desktop`) legge il manifest e restituisce metadati e un **URL firmato** a scadenza breve (10 minuti). I byte dell'APK non passano mai dall'API, come per gli allegati. Il server usa le chiavi `S3_*` esistenti, estese al bucket `releases`, e la sola variabile nuova `S3_RELEASES_BUCKET`.
4. **Pagina**: i dati dell'APK vengono dall'API; al clic su «Scarica» la pagina chiede un URL fresco, così un URL scaduto non rompe il download.
5. **Facoltativo**: senza `S3_RELEASES_BUCKET`, senza rilasci o con S3 non raggiungibile l'endpoint risponde 404 e la pagina offre solo Windows. Una build Android fallita non ferma né le immagini né il deploy.
6. **Fuori da `desktop.json`**: il file descrive solo gli installer Windows. nginx non serve più `.apk`.

## Conseguenze

- Il rilascio del server non aspetta più la build Android; l'APK arriva nel bucket quando è pronto.
- Un APK nuovo si pubblica senza ricostruire le immagini, e tutti i server che usano quel bucket vedono subito l'ultimo APK (un solo APK per tutti i clienti, già così per il pacchetto unico).
- Il ritorno indietro del server (Deploy a un commit precedente) **non** riporta più l'APK precedente: `latest.json` punta sempre all'ultimo rilascio. Le versioni vecchie restano nel bucket (`civilbeefy-<commit>.apk`) e si ripristinano a mano riscrivendo il manifest.
- Nuova dipendenza operativa: il bucket `releases` e le sue due chiavi (CI in scrittura, server in lettura).
- Il pubblico dell'endpoint non espone dati di aziende: serve solo un APK senza segreti.
