# NotificatieManagementComponent (NMC)

## Geïmplementeerde functionaliteit

Deze implementatie ondersteunt de centraal-profiel happy-flow, inclusief de
asynchrone bezorgstatus:

1. Een Dienstverlener (rechtstreeks, of via een OMC) roept
   `POST /api/nmc/v1/centraal/notificaties` aan met een identificatie (BSN/KVK/RSIN),
   dienst, berichttype en optionele berichtgegevens. De dienstverlener volgt uit
   het FSC-toegangstoken.
2. De NMC slaat de notificatie (status `aangenomen`, versleutelde ontvanger en
   berichtgegevens) en een verzendtaak op in één transactie en antwoordt `202` met
   het `notificatieId`.
3. Een worker claimt de verzendtaak, haalt de contactgegevens op bij de
   **Profielservice** en verstuurt de e-mail via **NotifyNL**
   (`POST /v2/notifications/email`) met het id van de verzendpoging als
   `reference`. De notificatie gaat via `in-verzending` naar `verzonden`.
4. Is er geen partij of geen e-mailadres, of weigert NotifyNL het adres, dan eindigt
   de notificatie in `niet-bezorgbaar`. Een storing bij de Profielservice of NotifyNL, ook
   een geweigerde key of toegang (401, 403) of een 400 van de Profielservice, stelt de taak
   uit; na `nmc.notify.max-systeemfouten` systeemfouten op rij bij het verzenden pauzeert de
   NMC alle aanroepen van NotifyNL. Keurt NotifyNL de gegevens van de notificatie af, zoals een
   ontbrekende personalisation, dan eindigt ze direct in `technisch-mislukt`. Elke andere 4xx van
   NotifyNL op het versturen kan aan de configuratie van de NMC liggen (API-key, service of
   template) en stelt de taak uit met `nmc.notify.afwijzing-uitstel`. Een antwoord zonder
   bruikbaar id kost een poging, en na `nmc.taak.max-pogingen` eindigt de notificatie in
   `bezorgstatus-onbekend`, omdat de e-mail al bij NotifyNL kan liggen.
5. NotifyNL roept asynchroon `POST /api/nmc/v1/notifynl-callback` aan met de
   bezorgstatus (delivery receipt).
6. De NMC legt de uitkomst op de verzendpoging vast en voert de bijbehorende
   statusovergang uit; elke overgang is een event in het eventlog. De Dienstverlener
   leest die events als **CloudEvents NL GOV** uit de eventfeed, en heeft hij in het
   register een webhook, dan levert een terugkoppeltaak dezelfde events daarheen. Het
   slagen van die levering heeft geen invloed op wat de NMC vastlegt. Een wistaak
   wist de sleutel van de notificatie `nmc.wissen.termijn` na de eindstatus;
   de onderhoudstaak verwijdert de notificatie na `nmc.afleverbewijs.bewaartermijn`
   (zie `application.properties`).

Dit is het **centraal profiel**-scenario (zie "De twee assen" hieronder),
waarbij de NMC zelf de contactgegevens opzoekt.

### Decentraal profiel

Naast het centraal profiel ondersteunt de NMC het **decentraal profiel**: de
aanroeper (doorgaans een OMC) heeft de contactgegevens zelf al bepaald en levert
het e-mailadres rechtstreeks aan via `POST /api/nmc/v1/decentraal/notificaties`
(e-mailadres, berichttype en optionele berichtgegevens). De NMC slaat de
Profielservice-lookup over; de rest (opslaan, `notificatieId` retourneren, asynchrone
bezorgstatus via de NotifyNL-callback, feed en webhook) is identiek aan het centraal
profiel.

Wat nog niet gebouwd is, staat onder "Status & vervolgstappen".

## Wat is de NMC?

De NMC is de centrale component voor het versturen van officiële
overheidsnotificaties namens een Dienstverlener. Een Procesapplicatie (of een
OMC namens een Dienstverlener) levert bij de NMC aan **wat** er verstuurd moet
worden (welke ontvanger, welk bericht, welke dienst). In de doelarchitectuur zorgt
de NMC vervolgens voor:

- het ophalen van de juiste berichttekst bij de **Templating Service**,
- het versturen van het bericht via **NotifyNL** (e-mail, en via Printstraat
  ook fysieke post),
- het verwerken van de bezorgstatus die NotifyNL asynchroon terugmeldt,
- en, als digitale bezorging mislukt, het orkestreren van **contactherstel**:
  alsnog een fysieke brief versturen, of een ander kanaal proberen.

De NMC bevindt zich tussen een aantal andere systemen:

- **Dienstverlener / Procesapplicatie**: de partij die wil dat er een
  notificatie verstuurd wordt
- **OMC (Output Management Component)**: een per-Dienstverlener component die
  vaak vooraf gaat aan de NMC, maar niet verplicht is
- **Profielservice**: centrale service die BSN/KVK/RSIN kan omzetten naar
  contactvoorkeuren en -gegevens, en contactherstelopties beheert
- **Templating Service**: levert berichttemplates op basis van een
  berichttype
- **NotifyNL**: het daadwerkelijke verzendkanaal voor e-mail en (via
  Printstraat) fysieke post
- **Printstraat / Postadres**: drukken en verzenden van fysieke post, via
  NotifyNL

## De twee assen

Het gedrag van de NMC wordt bepaald door twee onafhankelijke assen. Ze staan
los van elkaar, een keuze op de ene as zegt niets over de andere.

### As 1. Zit er een OMC voor de NMC?

- **Ja**: de OMC is de aanroeper van de NMC en ontvangt statusupdates terug,
  die het weer doorgeeft aan de Procesapplicatie. De OMC leest ze uit de eventfeed
  of ontvangt ze op de webhook die bij de onboarding in het register is gezet
  (CloudEvents NL GOV).
- **Nee**: een dienst/voorziening zonder eigen OMC roept de NMC rechtstreeks
  aan.

### As 2. Profieltype: centraal of decentraal

- **Centraal profiel (NMC "in the lead"**): de aanroeper geeft alleen een
  identificatie mee (BSN/KVK/RSIN + dienst + berichttype + berichtgegevens);
  de dienstverlener volgt uit het FSC-toegangstoken. De NMC:
  - haalt zelf de contactgegevens op bij de Profielservice,
  - regisseert bij een mislukte bezorging zelf het contactherstel (incl.
    eventueel terugvallen op KvK/BRP/NHR voor een adres),
  - ontzorgt de aanroeper dus volledig.
- **Decentraal profiel (NMC is een "doorgeefluik"**): de aanroeper heeft zelf
  al de contactgegevens bepaald (bijvoorbeeld via zijn eigen DCProfiel) en
  geeft deze compleet mee (e-mailadres of postadres, verzendkanaal, etc.). De
  NMC:
  - verstuurt het bericht zoals opgedragen,
  - meldt het resultaat terug aan de aanroeper, die bij een mislukte bezorging
    zelf het vervolg bepaalt; contactherstel doet de NMC hier niet.

Een OMC voor de NMC betekent dus niet automatisch een decentraal profiel: een
OMC kan ook gewoon een kale identificatie doorgeven en het centraal profiel
laten gebruiken.

## Belangrijkste flow

1. **Notificatie aanmaken**: de aanroeper dient een aanvraag in. Bij een
   centraal profiel volstaat een identificatie; bij een decentraal profiel
   worden ook het verzendkanaal en de ontvangergegevens meegegeven.
2. **Versturen**: de NMC haalt (in een latere stap) de juiste template op en
   stuurt het bericht via NotifyNL. De notificatie gaat van `aangenomen` via
   `in-verzending` naar `verzonden`.
3. **Bezorgstatus verwerken**: NotifyNL meldt asynchroon terug of de
   bezorging is gelukt of mislukt. De NMC werkt de status bij; de overgang staat in de
   eventfeed en gaat naar de webhook van de Dienstverlener, als die er een heeft.
4. **Contactherstel (indien nodig; nog niet gebouwd)**: bij een mislukte bezorging in het centraal
   profiel start de NMC zelf een nieuwe verzendpoging via een ander kanaal. Bij
   het decentraal profiel handelt de aanroeper een mislukte bezorging zelf af.

## Interne componenten (C4-componentmodel)

De NMC bestaat intern uit de volgende componenten (gebaseerd op het C4-componentdiagram).
Geïmplementeerde componenten zijn vetgedrukt; de rest is toekomstig ontwerp.

| Component | Type | Omschrijving |
|---|---|---|
| **Centrale-regie-API** | REST (controller) | Inbound endpoint voor het centraal profiel: intake op identificerend nummer; NMC resolvet zelf de contactgegevens via de Profielservice. |
| **Afleverstatus-callback** | REST (controller) | Webhook waarop NotifyNL delivery receipts meldt. |
| **Aanname** | Service (`AannameService`) | Legt notificatie, eerste event en verzendtaak vast in één transactie en dwingt het quotum per Dienstverlener af. |
| **Verzendtaak** | Taakhandler (`VerzendTaakHandler`) | Haalt bij centrale regie het adres op, verstuurt via NotifyNL met het poging-id als `reference` en voert de overgangen uit. |
| **Receiptverwerking** | Taakhandler (`ReceiptTaakHandler`, `ReceiptVerwerker`) | Verwerkt een opgeslagen receipt tot een uitkomst op de poging en een overgang van de notificatie. |
| **Navraag** | Taakhandler (`NotifyNLNavraagTaakHandler`) | Vraagt de status op bij NotifyNL als de receipt uitblijft. |
| **Vaststellen** | Taakhandler (`BezorgingVaststellenTaakHandler`) | Maakt `bezorgd` na de vaststellingstermijn `definitief-bezorgd`. |
| **Controle** | Taakhandler (`ControleTaakHandler`) | Geeft een notificatie zonder taak de taak die bij haar status hoort en plant de terugkoppeltaak voor een nieuwe webhook. |
| **Profielservice-adapter** | Client | Haalt contactvoorkeur op bij de Profielservice. |
| **Verzendadapter** | Client (bearer-JWT) | Verstuurt berichten via NotifyNL (`template_id` + `personalisation`). |
| **Terugkoppeltaak** | Taakhandler (`TerugkoppelTaakHandler`, `WebhookDispatcher`) | Levert per dienstverlener de events vanaf de leverpositie als CloudEvents-batch aan de webhook uit het register, met een ondertekende bearer-JWT. |
| **Webhook-adapter** | Webhook-client (CloudEvents NL GOV) | Doet de POST naar de webhook: één poging, zonder herhaling. |
| **Verzendverwerker** | Worker (`TaakWorker`, `TaakClaimer`) | Claimt taken uit de takentabel met `SKIP LOCKED`, verdeeld over dienstverleners en binnen het verzendbudget, en geeft ze aan de handler per soort. |
| **Wistaak en onderhoudstaak** | Taakhandlers (`WisTaakHandler`, `OnderhoudTaakHandler`, `EventlogPartitiebeheer`) | Wissen de sleutel per notificatie na de wistermijn; maken en verwijderen eventpartities, herwrappen sleutels na een KEK-rotatie en verwijderen notificaties na de bewaartermijn van het afleverbewijs. |
| **notificatiedatabase** | PostgreSQL | Slaat notificaties met hun status, de verzendpogingen, het eventlog, de takentabel, het verzendbudget, de verzendpauze en het dienstverlenerregister op. |
| **Decentrale-regie-API** | REST (controller) | Inbound endpoint voor het decentraal profiel: intake op het meegegeven e-mailadres, zonder Profielservice-lookup. |
| **Eventfeed-API** | REST (controller) | `GET /notificaties/events`, de bevestiging en de JWKS. |
| Adres-adapter | Client | Haalt een postadres op bij KvK Handelsregister of BRP als fallback bij contactherstel. |
| Contactherstel-coordinator | Component | Coördineert de contactherstelstroom bij onbereikbaarheid; initieert een nieuwe verzendpoging via een ander kanaal en meldt dit aan de Contactherstel-dienst. |

De externe systemen die de NMC aanroept of van ontvangt:

- **Dienstverlener / OMC**: initieert notificaties (centraal of decentraal)
- **NotifyNL**: verzendt template-berichten en meldt afleverstatus terug
- **Profiel Service**: levert contactgegevens en -voorkeuren
- **Contactherstel**: voert de uiteindelijke contactherstelactie uit (fysieke post via Printstraat)
- **KvK Handelsregister / BRP**: adresgegevens als fallback bij contactherstel

## Domeinmodel

Het datamodel volgt ADR 0024 (georkestreerde state machine met eventlog):

- **`notificatie`** draagt de status in de levenscyclus (`aangenomen`,
  `in-verzending`, `verzonden`, `bezorgd` en de eindstatussen), een eventuele
  `reden` en een `versie` die per overgang met één oploopt. Daarnaast het berichttype
  en `geldig_tot`, waarna geen nieuwe poging meer start. De ontvanger (bij
  decentrale regie het e-mailadres, bij centrale regie het identificerend nummer) en
  de personalisation staan er versleuteld op, met een eigen sleutel per notificatie
  die met de KEK is gewrapt.
- **`poging`** is één verzending bij NotifyNL: nummer, status (de uitkomst uit de
  receipts), het NotifyNL-id en het tijdstip uit de laatst verwerkte receipt. Een
  receipt komt via `reference` (het poging-id) bij de poging terecht, en anders via
  het NotifyNL-id.
- **`event`** is het eventlog: één rij per overgang met van, naar, reden, het
  registratietijdstip en een volgnummer dat gelijk is aan de versie van de
  notificatie na de overgang. Elke rij draagt de transactie-id, zodat een latere
  feed het log op commitvolgorde kan lezen; het log is daarop gepartitioneerd,
  zodat het per partitie kan worden opgeruimd.
- **`dienstverlener`** is het register uit de onboarding: per dienstverlener een
  rij met OIN en naam. Het OIN uit het FSC-toegangstoken wijst de rij aan, en haar
  `id` staat als `dv_id` op elke notificatie en elk event. De optionele
  `webhook_url`, `webhook_max_mislukkingen`, `webhook_bundel` en `max_cursorleeftijd`
  zet beheer; een registratie-API is er nog niet.
- **`taak`** draagt de bijwerkingen (verzenden, receipts verwerken, navraag,
  vaststellen, terugkoppelen, ongeldig melden, wissen, controle, onderhoud) met
  `due` als timer, een lease, een claim-epoch en een pogingenteller; per soort
  gepartitioneerd. Een worker claimt met `FOR UPDATE SKIP LOCKED`; elke wijziging
  daarna toetst het claim-epoch, zodat een worker die zijn lease verloor niets meer
  kan afronden. Na het maximum aantal mislukkingen staat een taak op `MISLUKT` en
  telt hij in de metriek `nmc_taken_mislukt`.
- **`verzendbudget`** is een rij per minuut met de resterende
  tokens; het verzenden en de navraag claimen ertegen. Elk heeft een reservering
  (`verzend_tokens`, `navraag_tokens`) die de ander laat staan; de rest is voor wie
  het eerst claimt.
- **`verzendpauze`** is een rij per Notify-service met het aantal systeemfouten op rij en
  tot wanneer de aanroepen van NotifyNL gepauzeerd zijn. Elke pod leest hem bij het claimen.
- **`bevestiging`** is per dienstverlener de feedcursor die hij zelf terugschrijft;
  hij gaat alleen vooruit.
- **`webhookpositie`** is per dienstverlener het laatst aan de webhook geleverde
  event (epoch, transactie-id, event-id), bij registratie de kop van het log, met het aantal
  mislukte leveringen op rij en
  een eventuele pauze. Het is een leverpositie, geen bevestiging.

`Overgangsfunctie` is de enige schrijver van de status. Hij vergrendelt de
notificatierij (`SELECT ... FOR UPDATE`), toetst de overgang aan
`Overgangsregels` en schrijft in dezelfde transactie het event. Een deferred
databasetrigger dwingt dat af voor elke schrijver, ook buiten Hibernate om: een
nieuwe rij begint op `aangenomen`, de status verandert alleen met een nieuwe versie,
en een nieuwe versie heeft in dezelfde transactie een event met die versie als
volgnummer. Welke overgangen toegestaan zijn, staat alleen in `Overgangsregels`.

Twee tijdstippen blijven uit elkaar: het tijdstip uit de receipt
(`completed_at`, met `sent_at` en `created_at` als terugval) staat op de poging
en bepaalt de volgorde van receipts; het tijdstip op het event is de
registratietijd op de eigen klok. `eindstatus_op` op `notificatie` is het tijdstip
van de laatste overgang naar een eindstatus (leeg zolang de notificatie geen
eindstatus heeft); wissen en verwijderen varen erop.

### Wissen en bewaren

- **Wistaak.** Elke overgang naar een eindstatus plant via `Overgangsfunctie`
  een `WISSEN`-taak op `eindstatus_op` plus `nmc.wissen.termijn` (7 dagen), of verzet
  de open wistaak daarheen; een correctie van `bezorgstatus-onbekend` naar `bezorgd`
  verwijdert hem. `WisTaakHandler` bepaalt de termijn opnieuw onder de
  rijvergrendeling en zet dan `sleutel_gewrapt` en `kek_versie` op leeg, zonder
  overgang en zonder de versie te verhogen. Daarna zijn ontvanger en personalisation
  niet meer te ontsleutelen en is de rij pseudoniem. Uit back-ups verdwijnt de
  sleutel pas met het verlopen van die back-ups.
- **Onderhoudstaak.** `OnderhoudTaakHandler` draait elk `nmc.onderhoud.interval` als
  taak per systeem (de eerste rij komt uit migratie V15) en werkt in batches van
  `nmc.onderhoud.batch` met elk een eigen transactie:
  - maakt de volgende partitie van `event` aan zodra de lopende voor 80% is gevuld
    (`nmc.onderhoud.partitie-omvang` transactie-ids per partitie, met `nmc.onderhoud.partitie-marge`
    als afstand als het onderhoud achterliep);
  - herwrapt sleutels onder een oudere `kek_versie` met de huidige KEK, zonder de
    gegevens opnieuw te versleutelen;
  - verwijdert notificaties (met pogingen en taken) waarvan `eindstatus_op` ouder is
    dan `nmc.afleverbewijs.bewaartermijn`;
  - verwijdert eventpartities waarvan het jongste event ouder is dan die termijn en
    waar geen bevestiging of leverpositie meer in of onder wijst. Een cursor ouder
    dan de maximale cursorleeftijd (`dienstverlener.max_cursorleeftijd`, anders
    `nmc.feed.max-cursorleeftijd`) telt niet mee; de dienstverlener krijgt daarna 410
    en begint opnieuw bij het oudste event.

De wettelijke bewaartermijn van het afleverbewijs is nog niet vastgesteld; tot die
tijd is `nmc.afleverbewijs.bewaartermijn` een configuratiewaarde per omgeving, met
365 dagen als default. De databaserol heeft sinds V15 een `statement_timeout`,
`transaction_timeout` en `idle_in_transaction_session_timeout`, omdat elke lopende
schrijftransactie het watermerk van de feed vasthoudt.

## API

De huidige endpoints zitten onder `/api/nmc/v1`. Een Dienstverlener roept ze aan over FSC, met
het FSC-toegangstoken in de header `Fsc-Authorization`; het OIN in dat token bepaalt van welke
Dienstverlener de notificaties en events zijn. Zonder geldig token is het antwoord `401`, met
een OIN dat niet is aangesloten `403`. Lokaal en in de tests staat die controle uit
(`nmc.fsc.ingeschakeld=false`).

- **`POST /centraal/notificaties`**: neemt de notificatie aan op een identificerend
  nummer; de verzendtaak haalt later het adres op bij de Profielservice.
  Retourneert `202` met `notificatieId`, `400` bij een onbekend
  berichttype, en `429` als het quotum van de Dienstverlener voor vandaag bereikt is.
- **`POST /decentraal/notificaties`**: idem voor een meegegeven e-mailadres (geen
  Profielservice-lookup). Retourneert `202`, `400` bij een onbekend berichttype of
  een ongeldig e-mailadres, en `429` bij het quotum.
  Beide aannames accepteren een optionele `dvRef`, de eigen referentie van de
  Dienstverlener: een herhaalde aanvraag met dezelfde referentie en inhoud geeft `202`
  met het bestaande `notificatieId` en maakt geen tweede notificatie.
- **`GET /notificaties/events?cursor=&limiet=`**: de events van de eigen
  notificaties als CloudEvents, in commitvolgorde, met de cursor voor de volgende
  pagina. Zonder cursor vanaf het oudste beschikbare event. De cursor is ondertekend en
  geldt alleen voor de eigen Dienstverlener: `400` bij een aangepaste of andermans
  cursor, `410` bij een vervallen cursor (begin dan zonder cursor), `429` met `Retry-After`
  bij de aanroeplimiet. Verwerk per `subject` op `sequence`: de feed garandeert geen
  volgorde binnen één notificatie. Het onderhoud spaart alleen oude events waar een
  bevestiging naar wijst; een cursor die nog niet bevestigd is kan daardoor vervallen en
  geeft bij de volgende aanroep `410`.
- **`PUT /notificaties/events/bevestiging`**: legt de cursor vast tot waar de
  Dienstverlener heeft verwerkt; een oudere cursor verandert niets. `204`, `400` of `410`.
- **Webhook** (in het contract als callback bij de feed): heeft de Dienstverlener een
  `webhook_url` in het register, dan levert één terugkoppeltaak per Dienstverlener
  de events van na de registratie, in dezelfde vorm als de feed, gebundeld per aanroep (`webhook_bundel` in het register,
  anders `nmc.webhook.bundel`; ten hoogste `nmc.feed.max-pagina`), als
  `application/cloudevents-batch+json`. Elke aanroep draagt de header `Nmc-Cursor`
  met de cursor van het laatste event in de bundel en een bearer-JWT (RS256, `iss` het
  NMC, `aud` de webhook-URL, `body_sha256` de SHA-256 van de body als base64url, `cursor`
  gelijk aan de header, een eigen `jti` per aanroep, 5 minuten
  geldig). Een `2xx` zet de leverpositie vooruit
  maar is geen bevestiging. Een mislukte levering komt later opnieuw vanaf dezelfde
  positie, met een oplopende wachttijd; na `webhook_max_mislukkingen` (default
  `nmc.webhook.max-mislukkingen`) mislukkingen op rij pauzeert de webhook met een
  wachttijd die verdubbelt tot ten hoogste een dag. Een geslaagde levering zet de
  teller terug. De URL gaat vóór elke levering door `WebhookUrlValidator`; een
  ongeldige URL pauzeert de webhook zonder aanroep en geeft een ERROR in het log.
  Een gewijzigde URL heft de pauze niet op; dat doet beheer met
  `UPDATE webhookpositie SET gepauzeerd_tot = NULL, mislukkingen = 0 WHERE dv_id = '…';`.

  Registreren gaat nu rechtstreeks in de database:
  1. Zet `webhook_url` op de rij in `dienstverlener`; optioneel `webhook_max_mislukkingen` en
     `webhook_bundel`, leeg is de default uit de configuratie.
  2. Binnen `nmc.controle.interval` plant de controletaak de terugkoppeltaak. De eerste ronde
     legt de kop van het log vast als leverpositie: alleen events van ná dat moment gaan naar de
     webhook.
  3. De URL wordt pas bij de eerste levering gecontroleerd. Een typfout zie je als ERROR in het
     log en als pauze in `webhookpositie`, niet bij het invoeren.
  4. Uitzetten: `webhook_url` op NULL. De taak vervalt en de leverpositie wordt gewist, zodat
     opnieuw aanzetten weer vanaf dat moment begint.
- **`GET /.well-known/jwks.json`**: de publieke sleutel waarmee de Dienstverlener de
  JWT op de webhook controleert, gekozen op `kid`. Het antwoord zegt met `Cache-Control` hoe
  lang het bewaard mag worden; rond een sleutelwissel staan er twee sleutels in.
- **`POST /notifynl-callback`**: webhook waarop NotifyNL de bezorgstatus
  (delivery receipt) van een verzending terugmeldt. Beveiligd met een bearer
  token dat geconfigureerd wordt in NotifyNL's dashboard en via
  `notify.callback.bearer-token` in de NMC. De controller slaat de receipt op als
  taak (`RECEIPT_VERWERKEN`, zonder e-mailadres) en antwoordt meteen; een herhaalde
  receipt levert geen tweede taak. De verwerking volgt in de worker. `ReceiptVerwerker` zoekt de poging
  op `reference` en anders op het NotifyNL-id, vergrendelt de notificatie en leest de poging daarna
  opnieuw, zodat twee gelijktijdige receipts elkaars uitkomst zien. Receipts komen
  at-least-once en ongeordend binnen; de volgorde komt uit het tijdstip in de
  receipt, begrensd op de eigen klok, en een herhaalde of oudere receipt verandert
  niets. De uitkomst gaat op de poging; daarna volgt de overgang van de
  notificatie als die vanuit de huidige status is toegestaan (een eindstatus is
  absorberend, behalve `bezorgstatus-onbekend`; `bezorgd` is geen eindstatus). Tussenstatussen van NotifyNL worden genegeerd en
  een onbekende status komt op `laatste_notify_status` van de poging en wordt op ERROR
  gelogd, zonder overgang. Een
  uitgevoerde overgang staat als event in het log, en komt zo in de feed en op de
  webhook, met `sequence` het volgnummer waarop de Dienstverlener ordent. Retourneert `204`
  op succes, ook bij een herhaling of een receipt die bij geen poging hoort (die wordt
  niet opgeslagen en geteld in `nmc.receipts.afgewezen`), `400` bij een ongeldige
  aanvraag en `401` bij een ontbrekend of ongeldig bearer token. Dit endpoint heeft een
  eigen OpenAPI-specificatie (zie hieronder), omdat NotifyNL hier de aanroeper is in
  plaats van een Dienstverlener.

De `openapi.yaml`-specificatie (intake, eventfeed, bevestiging, webhook en JWKS)
is beschikbaar via `/q/swagger-ui` wanneer de applicatie draait (`./mvnw quarkus:dev`);
zie de toelichting bij
"OpenAPI-specificatie & codegen" hieronder voor waarom `/notifynl-callback`
daar niet in staat.

## OpenAPI-specificatie & codegen

Het contract van `/api/nmc/v1` is **spec-first** en bestaat uit vier losse
specificaties:

- `src/main/resources/META-INF/openapi.yaml`: `POST /centraal/notificaties`,
  `POST /decentraal/notificaties`, de eventfeed met de bevestiging en de webhook als
  callback, en `GET /.well-known/jwks.json`.
- `src/main/resources/openapi-callback/notifynl-callback-openapi.yaml`: `POST
  /notifynl-callback`, in een eigen bestand omdat NotifyNL hier de aanroeper is in
  plaats van een Dienstverlener.
- `src/main/resources/openapi-callback/chs-callback-openapi.yaml`: `POST /chs-callback`, waarop
  de Contactherstelservice (CHS) een statuswijziging terugmeldt; om dezelfde reden een eigen
  bestand. Het endpoint is net als dat van NotifyNL met een eigen bearer token beveiligd en
  antwoordt nog 501.
- `src/main/resources/META-INF/contactherstel-openapi.json`: `POST /contactherstellen` en
  `GET` en `PATCH /contactherstellen/{contactherstelId}`. Een conceptcontract; starten zet de
  aanvraag door naar de CHS, opvragen en bijwerken antwoorden nog 501.

- Quarkus serveert `openapi.yaml` via `/q/openapi` en
  `/q/swagger-ui` (SmallRye OpenAPI pikt automatisch een bestand met die naam
  op uit `META-INF`; `mp.openapi.scan.disable=true` staat aan, dus er wordt
  niet ook nog automatisch op annotaties gescand).
  Elk ander contract in `META-INF/` voegt SmallRye daarmee samen
  (`quarkus.smallrye-openapi.additional-docs-directory`), zodat ook contactherstel in
  swagger-ui staat; bij een botsing wint `openapi.yaml`. JSON staat op `/q/openapi?format=json`.
  Het document is zonder token en vanaf elk domein te lezen (`Access-Control-Allow-Origin: *`);
  hoe de NMC zich tot de API Design Rules en het CloudEvents-profiel verhoudt, staat in
  [`docs/standaarden.md`](docs/standaarden.md).
  De contracten in `openapi-callback/` staan bewust buiten `META-INF/` en worden dus **niet**
  via swagger-ui getoond; ze zijn alleen input voor de codegen hieronder.
- Bij elke build genereert de `openapi-generator-maven-plugin` (vier losse
  `<execution>`s, één per spec) hieruit de JAX-RS-interfaces
  (`nl.rijksoverheid.moz.nmc.api.CentraleNotificatiesApi`, `DecentraleNotificatiesApi`,
  `EventsApi` en `SleutelsApi`,
  `nl.rijksoverheid.moz.nmc.notifynlcallback.api.NotifyNlCallbackApi`,
  `nl.rijksoverheid.moz.nmc.chscallback.api.ChsCallbackApi`,
  `nl.rijksoverheid.moz.nmc.api.contactherstel.ContactherstelApi`) en de
  request/response-modellen (`nl.rijksoverheid.moz.nmc.api.model.*`,
  `nl.rijksoverheid.moz.nmc.notifynlcallback.api.model.*`,
  `nl.rijksoverheid.moz.nmc.chscallback.api.model.*`,
  `nl.rijksoverheid.moz.nmc.api.contactherstel.model.*`) in
  `target/generated-sources/openapi` (niet ingecheckt).
  `CentraleNotificatieController`, `DecentraleNotificatieController`,
  `EventfeedController`, `SleutelsController` en `ContactherstelController` (package `controller`),
  `NotifyNLCallbackController` (package `notifynlcallback.controller`) en `ChsCallbackController`
  (package `chscallback.controller`) implementeren de gegenereerde interfaces.

Om een contract aan te passen: wijzig `META-INF/openapi.yaml`,
`META-INF/contactherstel-openapi.json` of een contract in `openapi-callback/` en draai een
build (`./mvnw compile`,
`test` of `quarkus:dev`); de gegenereerde interfaces/modellen worden
automatisch bijgewerkt (en, voor `openapi.yaml` en het contactherstelcontract, ook de swagger-ui).

## Lokaal draaien

De applicatie gebruikt een **PostgreSQL**-database, met het schema beheerd via
**Flyway**-migraties (`src/main/resources/db/migration`). Start een lokale
instantie met:

```shell
podman compose up -d
```

Dit start één Postgres-container met de `nmc`-database/-user (via de
standaard `POSTGRES_DB`/`POSTGRES_USER`/`POSTGRES_PASSWORD`-omgevingsvariabelen).
In test mode (`%test`) start de testsuite zelf een embedded PostgreSQL. Voor productie moeten
`QUARKUS_DATASOURCE_USERNAME` en `QUARKUS_DATASOURCE_PASSWORD` als
omgevingsvariabelen worden meegegeven, en
draait de migratie niet automatisch bij opstarten
(`%prod.quarkus.flyway.migrate-at-start=false`) maar als los init-proces/job.

> Let op: dit `docker-compose.yml` bootstrapt alleen de database van dit
> component. Draai je lokaal ook Profielservice met zijn eigen
> `docker-compose.yml`, dan claimen beide standaard hostpoort 5432; start ze niet
> gelijktijdig op dezelfde poort.

De applicatie roept de Profielservice, NotifyNL en de CHS aan via gegenereerde REST
clients (zie "OpenAPI-specificatie & codegen" hierboven), geconfigureerd in
`src/main/resources/application.properties`:

- `quarkus.rest-client.profielservice.url`: in `%dev` standaard
  `http://localhost:8080`; er moet dus een (lokale of gestubde) Profielservice
  op die poort draaien. In `%test` staat dit op `http://localhost:8081`, maar
  daar wordt de client toch gemockt.
- `quarkus.rest-client.notify.url` en `notify.api-key`: adres en API-key van NotifyNL.
  De API-key staat leeg in de repository; zonder waarde start de applicatie wel, maar faalt
  het eerste gebruik van `NotifyNLVerzendAdapter`. Lokaal in te vullen via
  `application-dev.properties` (niet ingecheckt).
- `quarkus.rest-client.notify.connect-timeout` en `read-timeout`: de time-outs op een aanroep
  van NotifyNL, in milliseconden. Een aanroep duurt in totaal ten hoogste de som van beide.
  Die som moet korter zijn dan `nmc.taak.lease`, anders start de applicatie niet; zie
  "Time-outs en de lease" in
  [`docs/architectuur.md`](docs/architectuur.md).
- `nmc.chs.url`, `nmc.chs.bearer-token` en `nmc.chs.link`: adres van en token voor de
  Contactherstelservice, en de `organisatie.link` die bij elke start meegaat. Zonder url start
  de NMC geen contactherstel; met een url zijn token en link verplicht. De url moet https zijn,
  behalve op `localhost` en `127.0.0.1`, en de link een volledig adres. Lokaal kan de url naar de
  CHS-mock in `../moza-mock` wijzen (`mappings/chs.json`), die een token eist maar niet
  controleert welk.
- `nmc.chs.callback-bearer-token`: het bearer token waarmee de CHS zich
  authenticeert op het `/chs-callback`-endpoint. Zonder waarde wordt elke
  terugmelding geweigerd.
- `notify.callback.bearer-token`: het bearer token waarmee NotifyNL zich
  authenticeert op het `/notifynl-callback`-endpoint. Staat leeg in de
  repository; zonder waarde start de applicatie niet op. Lokaal in te vullen
  via `application-dev.properties`. In productie/ZAD als secret instellen en
  hetzelfde token configureren in NotifyNL's dashboard onder "API integration
  → Callbacks".
- `hash.pepper`: geheime pepper voor de keyed HMAC-SHA-256 in `HashHelper`
  (gebruikt om BSN/KVK/RSIN en e-mailadressen te pseudonimiseren voor de
  logboek-context). Staat
  ook leeg in de repository; zonder waarde (en zonder `%dev`/`%test`-override)
  start de applicatie wel, maar faalt het eerste gebruik van `HashHelper`. Lokaal in te vullen via
  `application-dev.properties`.
- `nmc.kek.huidige-versie` en `nmc.kek.versie.<n>`: de sleutel (KEK) waarmee de NMC de
  sleutel per notificatie versleutelt, als base64 van 32 bytes per versie. Leeg in de
  repository; zonder waarde start de applicatie niet op. Lokaal een sleutel maken met
  `openssl rand -base64 32`. De sleutel hoort bij de lokale database: staan daar al notificaties
  in, dan start de applicatie met een nieuwe sleutel niet. Zet de oude waarde terug of begin met een
  lege database (`podman compose down -v`).
- `nmc.webhook.jwt.private-key` en `nmc.webhook.jwt.key-id`: de RSA-sleutel
  (PKCS#8-PEM, minstens 2048 bits) waarmee de NMC de JWT op de webhook ondertekent,
  en de sleutel-id in de JWKS. Leeg in de repository; zonder waarde start de
  applicatie niet op. Lokaal een sleutel maken met
  `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048`.
- `nmc.feed.cursor-sleutel`: de sleutel waarmee de NMC de cursor van de feed en de webhook
  ondertekent, als base64 van 32 bytes. Leeg in de repository; zonder waarde start de
  applicatie niet op. Lokaal een sleutel maken met `openssl rand -base64 32`. Een andere sleutel
  maakt de uitgegeven cursors ongeldig.

Start de applicatie in dev mode:

```shell
./mvnw quarkus:dev
```

Voor `./mvnw test` worden de Profielservice-, NotifyNL- en CHS-clients gemockt, praat
`ChsClientIntegratieTest` met een nep-CHS die de test zelf start, en levert de webhook aan
een testendpoint in de applicatie zelf; hiervoor is geen draaiende externe service nodig.

Bovenstaande draait de app in **dev-mode** (`%dev`-profiel: Postgres uit
`podman compose`, Flyway migreert automatisch). Wil je in plaats daarvan de
**container-image** lokaal bouwen en draaien (prod-profiel, zoals op ZAD), zie
[`docs/lokaal-testen.md`](docs/lokaal-testen.md).

De Helm-chart en de instellingen voor Kubernetes (**Fundament**) staan in een eigen repo:
[`moza-nmc-fundament`](https://code.digitaledienst.overheid.nl/moza/moza-nmc-fundament).

## Status & vervolgstappen

De NMC implementeert de centraal- en decentraal-profiel happy-flows inclusief de
asynchrone bezorgstatus, de eventfeed en de webhook, zoals beschreven onder
"Geïmplementeerde functionaliteit". De aanname is asynchroon (202) met een
verzendtaak. Blijft de receipt uit, dan vraagt de navraag de status op bij NotifyNL
(na 1, 6 en 24 uur, daarna dagelijks tot de bewaartermijn van NotifyNL; een 404 van NotifyNL zelf of het
einde van die termijn geeft `bezorgstatus-onbekend`). Een `bezorgd` wordt na de
vaststellingstermijn (7 dagen plus het callback-venster) `definitief-bezorgd`. Een
tijdelijke of technische fout geeft een herverzending na `nmc.beleid.herverzend-wachttijd`
(standaard 1 uur). Het aantal herverzendingen (`nmc.beleid.max-herverzendingen`,
standaard 1) en `geldig_tot` (`nmc.beleid.geldigheid`, standaard 7 dagen na de aanname)
zijn per berichttype te overschrijven met `nmc.beleid.<berichttype>.<sleutel>`. Op de
laatste toegestane poging eindigt een tijdelijke fout in `niet-bezorgbaar` en een
technische fout in `technisch-mislukt`; een permanente fout eindigt altijd in
`niet-bezorgbaar`. Na `geldig_tot` start geen nieuwe poging meer en eindigt de
notificatie in `verlopen`; een poging die al bij NotifyNL ligt loopt door. Nog **niet**
aanwezig:

- **Contactherstel** (voor beide profielen), met
  `POST /centraal/notificaties/{id}/contactherstel`
- Een koppeling met de **Templating Service**; de template-ID's staan voorlopig in de
  enum `BerichtType`
- **`GET /centraal/notificaties/{id}`** voor de status van één notificatie
- Een **registratie-API** voor de webhook
- Een uitgewerkt **observability-koppelvlak**

