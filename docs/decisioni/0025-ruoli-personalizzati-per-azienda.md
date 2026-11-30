# ADR 0025 — Ruoli personalizzati per azienda, gestiti dalla console

- Stato: proposta
- Data: 2026-11-30

## Contesto

I ruoli (`Ruolo`) e la loro mappatura sui permessi (`Permesso`) sono costanti nel codice: cambiare
cosa può fare un ruolo per **una** azienda richiede una modifica al codice e un deploy per tutti.
Serve che l'amministratore della piattaforma, dopo aver creato un'azienda, possa definire per
quell'azienda ruoli propri (combinazioni di permessi esistenti) e poi assegnarli ai suoi utenti.

Flusso voluto: crea azienda → crea ruoli dell'azienda → crea utenti → assegna i ruoli.

## Decisione

**Dove stanno i ruoli: solo in Keycloak** (nessuna tabella nuova, nessuna migrazione).
- Ogni `Permesso` è anche un ruolo del realm delle aziende, con lo stesso codice (es. `customers:read`).
  Sono versionati in `infra/keycloak/realm`; un test verifica che coincidano con l'enum.
- Un ruolo personalizzato è un ruolo del realm **composito** il cui nome inizia con la sigla
  dell'azienda: `<slug>.<nome>` (es. `acme.contabile`). Il suo contenuto sono i ruoli-permesso scelti.
  La sigla (`SLUG`) non può contenere il punto e non cambia mai (`AggiornamentoTenant` non la tocca),
  quindi `acme.` e `acme-2.` non collidono.
- Nome breve: `[a-z0-9-]{2,40}`; il prefisso lo aggiunge il backend, la console mostra solo il nome breve.

**Come arrivano i permessi all'API**
- Il mapper `roles` del client (`oidc-usermodel-realm-role-mapper`) espande già i ruoli compositi:
  nel token compaiono i ruoli-permesso dell'utente. `RuoloAutoritaConverter` concede, oltre a quanto
  fa oggi, il permesso corrispondente a ogni codice del claim che sia un `Permesso` valido.
  Il claim resta `roles`: il codice dipende solo da claim OIDC neutri.
- Nessuna interrogazione del provider a ogni richiesta e nessuna cache da invalidare: un cambio di
  ruoli si applica al rinnovo del token. Quando si modifica o si cancella un ruolo, o si tolgono
  permessi, si chiudono le sessioni degli utenti che lo hanno (come per il reset password).
- I ruoli personalizzati non danno `ROLE_*`: servono solo i permessi.

**Console** (`/api/platform/tenants/{id}/roles`, solo `platform-admin`, come ADR 0010)
- `GET` elenco, `PUT /{nome}` crea o sostituisce (insieme di permessi), `DELETE /{nome}`: rifiutato
  (409) se il ruolo è ancora assegnato a qualcuno.
- `AmministrazioneIdentita` guadagna le operazioni sui ruoli; è l'unico punto che parla con Keycloak.
  L'adattatore rifiuta ogni nome che non inizi con `<slug>.` dell'azienda indicata e ogni assegnazione
  di un ruolo di un'altra azienda: stesso isolamento che oggi vale per gli utenti (`belongsTo`).
- Gli utenti dell'azienda possono avere, oltre al ruolo base, uno o più ruoli personalizzati
  (dipende dalla voce 5.12, ruoli multipli).
- Ogni modifica scrive in `platform_audit` (nome del ruolo e permessi, mai dati degli utenti).
- Il catalogo (`GET /api/platform/catalog`) espone anche l'elenco dei permessi con le etichette.

## Rischio da chiudere prima di costruire

Creare ruoli e ruoli compositi dalle Admin REST API richiede al service account
`gestionale-platform-admin` un potere maggiore di `manage-users` (oggi ha solo gestione utenti,
ADR 0010): in Keycloak 26 serve `manage-realm`, che permette anche di cambiare impostazioni del
realm. La prima PR deve verificare su Keycloak 26 se i *fine-grained admin permissions* (v2) bastano
a limitare il service account ai ruoli con quel prefisso. Se non bastano, l'alternativa è tenere
la **definizione** del ruolo (insieme di permessi) in una tabella con RLS e in Keycloak solo il nome
del ruolo, con la risoluzione dei permessi nel backend: lo si decide in un ADR di sostituzione, non
a metà implementazione.

## Alternative scartate

- **Tabella `tenant_roles` + assegnazione in `app_users`**: nessun potere in più su Keycloak, ma un
  secondo posto dove vivono i ruoli e una lettura per richiesta. Resta la via di ripiego sopra.
- **Attributi sul ruolo Keycloak con i permessi**: il token non li contiene, quindi servirebbe una
  chiamata al provider a ogni richiesta.
- **Permessi nuovi per azienda**: i permessi sono un insieme chiuso legato a `@PreAuthorize` nel codice.

## Conseguenze

- Il piano del tenant (`AbilitazioniService`) continua a prevalere: un ruolo non concede ciò che il
  piano esclude.
- Un amministratore dell'azienda non gestisce i ruoli (resta la console); la gestione lato azienda
  rientra nella voce 5.4.
- Tre punti da tenere allineati a mano: enum `Permesso`, ruoli-permesso nel realm, etichette del
  frontend. Il test sul realm copre il primo con il secondo.
- Test: isolamento tra aziende (ruolo di A non assegnabile a un utente di B), cancellazione bloccata,
  permessi del token coerenti con il ruolo.
