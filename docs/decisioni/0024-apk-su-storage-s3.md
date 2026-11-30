# ADR 0024 — App Android e Windows nello storage S3, non nell'immagine web

- Stato: accettata (30/11/2026). Modifica il punto 7 di [ADR 0011](0011-app-android.md) e la sezione «distribuzione dal server» di [ADR 0004](0004-app-desktop.md).

## Contesto

L'APK e gli installer Windows venivano copiati nell'immagine web dal workflow *Release immagini* e serviti da nginx. Questo lega le build dell'app (Android ~9 minuti, Windows su un runner che costa il doppio) al rilascio del server, appesantisce ogni immagine e costringe a un'immagine nuova per distribuire un pacchetto nuovo.

## Decisione

1. **Dove stanno**: nel bucket dedicato `releases` dello stesso account S3 degli allegati ([ADR 0016](0016-archivio-allegati.md)), in `releases/<android|windows>/<commit>/` con nomi fissi (`civilbeefy.apk`, `civilbeefy-setup.exe`, `civilbeefy.msi`: è il nome che vede l'utente scaricando) e un `releases/<piattaforma>/latest.json` con versione, commit, data, dimensioni e SHA-256.
2. **Chi li carica**: due workflow separati da *Release immagini*, **Pubblica APK** e **Pubblica desktop**, ciascuno con il suo job di build (`android.yml`, `ci-desktop.yml`) e un job di caricamento nell'environment `production` (`.github/scripts/pubblica-rilascio-s3.sh`). Partono su `main` quando cambiano `apps/web` o `apps/desktop`, e a mano. Il file va su S3 per primo e il manifest per ultimo, così il manifest non punta mai a un file assente. La chiave di scrittura (`S3_RELEASES_ACCESS_KEY`/`S3_RELEASES_SECRET_KEY`) vale **solo per quel bucket**, mai per gli allegati: R2 non limita le chiavi a un prefisso, quindi l'isolamento passa da un bucket separato.
3. **Chi li serve**: `GET /api/releases/android` e `GET /api/releases/windows` (modulo `rilasci/`, pubblici come la pagina `/app-desktop`) leggono il manifest e restituiscono metadati e **URL firmati** a scadenza breve (10 minuti). I byte non passano mai dall'API, come per gli allegati. Il server usa le chiavi `S3_*` esistenti, estese al bucket `releases`, e la sola variabile nuova `S3_RELEASES_BUCKET`.
4. **Pagina**: i dati vengono dall'API; al clic su «Scarica» la pagina chiede un URL fresco, così un URL scaduto non rompe il download.
5. **Facoltativo e indipendente**: senza `S3_RELEASES_BUCKET`, senza rilasci o con S3 non raggiungibile l'endpoint risponde 404 e la pagina offre solo l'altra piattaforma. Una build dell'app fallita non ferma né le immagini né il deploy, e viceversa.
6. **Fuori dall'immagine**: `desktop.json`, `prepare-desktop-downloads.sh` e le regole nginx per `.apk`/`.exe`/`.msi` sono rimossi; `release-images.yml` costruisce solo le immagini e fa il deploy.

## Conseguenze

- Il rilascio del server non aspetta più le build dell'app, e un pacchetto nuovo si pubblica senza ricostruire le immagini.
- **L'app scaricabile è sempre l'ultima di `main`**, anche se il server è rimasto a un commit precedente (deploy in attesa di approvazione, ritorno indietro). Un'app più nuova del server può avere problemi di compatibilità con l'API: finché il contratto REST resta retrocompatibile (ADR 0023) non è un problema, ma va tenuto presente. Il ritorno indietro del server non riporta i pacchetti precedenti: le cartelle `<commit>/` restano nel bucket e si ripristinano a mano riscrivendo `latest.json`.
- Le cartelle dei commit si accumulano nel bucket: serve una regola di ciclo di vita (per esempio eliminare dopo 90 giorni gli oggetti con prefisso `releases/`).
- Nuova dipendenza operativa: il bucket `releases` e le sue due chiavi (CI in scrittura, server in lettura).
- I due endpoint pubblici non espongono dati di aziende: servono pacchetti senza segreti.
