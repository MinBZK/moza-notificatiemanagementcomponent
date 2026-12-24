# Architectuur van de NMC

Hoe de NotificatieManagementComponent werkt en welke aannames er over de omliggende systemen
gelden. Het overzicht voor een eerste kennismaking (wat de NMC is, de flow, het domeinmodel,
de API) staat in de [`README`](../README.md); dit document gaat een laag dieper. De werkregels
voor wie er code in wijzigt staan in [`AGENTS.md`](../AGENTS.md) en `.claude/rules/`.

Het ontwerp van het statusmodel, het eventlog en de takentabel staat in
[ADR 0024: georkestreerde state machine met eventlog](https://github.com/MinBZK/MijnOverheidZakelijk/blob/main/Docs/structurizr/decisions/0024-georkestreerde-state-machine-met-eventlog.md)
in de MijnOverheidZakelijk-repo. Dit document beschrijft hoe de NMC dat ontwerp
uitvoert.

Dit document geeft het overzicht. Hoe een mechanisme in detail werkt (foutafhandeling,
wachttijden, cursorformaat, partitiegrenzen) staat in de javadoc van de klasse die hier
genoemd wordt. **Houd beide bij.** Verandert het gedrag van een mechanisme, werk dan de
javadoc bij en, als het overzicht hier niet meer klopt, de betreffende sectie.

## Wat de NMC is

Deze repo bevat **alleen de NMC**: de centrale hub die een notificatieverzoek van
een aanroeper aan Dienstverlener-zijde aanneemt, het bericht samenstelt (via een
aparte Templating Service), het via NotifyNL verstuurt, de afleverstatus verwerkt
en, als digitale bezorging mislukt, **contactherstel** regisseert (terugvallen op
een fysieke brief via Printstraat/Postadres).

Al het andere (OMC, Profielservice, Templating Service, NotifyNL, KvK/BRP/NHR,
DCProfiel) is een apart systeem met een eigen repo. De NMC standaardiseert logica
die Dienstverleners anders ieder zelf zouden moeten bouwen.

### Begrippen

Voor de soorten berichten volgt de NMC de
[begrippen rond berichten van MOZa](https://mijnoverheidzakelijk.nl/onderwerpen/berichten/begrippen/)
(als markdown: dezelfde URL met `index.md` erachter). Die hebben nog geen officiële status. In
die termen:

- de e-mail die de NMC verstuurt is een **kennisgeving (melding)** of een **attendering**;
- de statusupdate aan de Dienstverlener via de eventfeed en de webhook is een
  **gebeurtenisbericht**;
- het bericht langs een andere weg na een mislukte bezorging is een **contactherstelmelding**
  (Awb 2:11).

Begrippen van de NMC zelf:

- **Dienstverlener**: de overheidsorganisatie die de notificatie verstuurt.
- **Procesapplicatie**: de backend van de Dienstverlener die besluit dat er een
  notificatie nodig is.
- **OMC (Output Management Component)**: een component per
  Dienstverlener, vergelijkbaar met de NMC maar beperkt tot één Dienstverlener.
  Veel Dienstverleners draaien er al een; de NMC standaardiseert wat anders per
  OMC gedupliceerd wordt. De OMC is de gebruikelijke aanroeper van de NMC, maar een
  dienst of voorziening zonder OMC kan de NMC ook rechtstreeks aanroepen.
- **DCProfiel**: de eigen, decentrale contactvoorkeurenopslag van een
  Dienstverlener, gebruikt door de OMC.
- **Profielservice**: `../moza-profiel-service` (Quarkus). Centrale profiel- en
  voorkeurenservice: vertaalt BSN/KVK/RSIN naar contactvoorkeuren en
  contactgegevens, beheert opties voor contactherstel en kan een e-mailadres
  ongeldig laten verklaren.
- **Templating Service**: bestaat nog niet. Levert berichtsjablonen per berichttype.
- **NotifyNL**: de Nederlandse fork van GOV.UK Notify. Het feitelijke
  verzendkanaal voor e-mail en (via Printstraat) fysieke post.
- **Printstraat / Postadres**: printen en postbezorging, bereikt via NotifyNL.
- **KvK/BRP/NHR**: externe registraties (Kamer van Koophandel, Basisregistratie
  Personen, Nieuw Handelsregister), bron voor een terugvaladres bij contactherstel.
- **Contactherstel**: terugvallen op een ander contactkanaal (meestal een fysieke
  brief) wanneer digitale bezorging mislukt.
- **Herverzending**: hetzelfde kanaal opnieuw proberen na een fout.
- **wMEBV**: de *Wet modernisering elektronisch bestuurlijk verkeer*, de wet achter
  de bewijslast van bezorging en de plicht tot contactherstel.
- **BSN / KVK / RSIN**: identificatienummers van burger, onderneming en
  rechtspersoon.

### De twee onafhankelijke assen

Deze assen staan los van elkaar; haal ze niet door elkaar.

**As 1: zit er een OMC vóór de NMC?**

- Ja: de OMC roept aan; de NMC meldt de status terug aan de OMC, die hem
  doorgeeft aan de Procesapplicatie.
- Nee: een dienst of voorziening zonder eigen OMC roept de NMC rechtstreeks aan.

**As 2: profieltype centraal of decentraal.** Dit is de as die de logica van de
NMC werkelijk verandert.

- **Centraal profiel: de NMC heeft de regie.** De aanroeper levert alleen een
  identificatie (BSN/KVK/RSIN + dienst + berichttype + berichtspecifieke
  gegevens); de Dienstverlener volgt uit het FSC-toegangstoken. De NMC:
  - vraagt de contactvoorkeur en contactgegevens op bij de Profielservice;
  - laat bij een mislukte bezorging het e-mailadres ongeldig verklaren, vraagt
    de Profielservice om opties voor contactherstel en valt terug op KvK/BRP/NHR
    voor een adres als de Profielservice niets heeft;
  - voert het hele contactherstel zelf uit ("volledige ontlasting").
- **Decentraal profiel: de NMC is doorgeefluik.** De OMC heeft contactvoorkeur en
  contactgegevens al via zijn eigen DCProfiel bepaald en levert de NMC het
  volledige beeld (onder meer e-mailadres, verzendtype en berichttype). De NMC:
  - stelt samen en verstuurt zoals opgedragen;
  - meldt bij een mislukte bezorging de uitkomst terug aan de OMC, die zijn
    DCProfiel zelf bijwerkt;
  - voert contactherstel alleen uit als de OMC daartoe besluit
    ("gedeeltelijke ontzorging").

Een aanwezige OMC betekent **niet** automatisch decentraal profiel: een OMC kan
ook alleen een identificatie doorgeven en de NMC de regie laten.

### Fasen van de flow (vanuit de NMC gezien)

1. **Ontvangstvoorkeur en contactgegevens bepalen**: via de Profielservice
   (centraal) of kant-en-klaar van de aanroeper (decentraal).
2. **Samenstellen en versturen**: sjabloon ophalen bij de Templating Service,
   vullen en aanbieden bij NotifyNL.
3. **Antwoord vastleggen en verwerken**: de afleverstatus van NotifyNL verwerken,
   het e-mailadres ongeldig laten verklaren of de OMC informeren, besluiten over
   herverzending.
4. **Gegevens voor contactherstel bepalen**: centraal via de Profielservice met
   KvK/BRP/NHR als terugval; decentraal aangeleverd door de aanroeper.
5. **Contactherstel uitvoeren en opvolgen**: digitaal (dezelfde flow van sjabloon,
   verzending en antwoord) of fysiek (NotifyNL → Printstraat → Postadres), en de
   status terugmelden.

## Wat er nu staat

### Endpoints

- `POST /api/nmc/v1/centraal/notificaties`: neemt een notificatie aan op een
  identificerend nummer en antwoordt 202; de verzendtaak haalt het
  e-mailadres later op bij de Profielservice.
- `POST /api/nmc/v1/decentraal/notificaties`: idem met een e-mailadres van de
  aanroeper; geen Profielservice-lookup.
- `POST /api/nmc/v1/notifynl-callback`: ontvangt de afleverstatus van NotifyNL,
  beveiligd met een bearer token (`NotifyNLCallbackAuthFilter`). `ReceiptOpslag`
  slaat de receipt op als `RECEIPT_VERWERKEN`-taak (uniek op poging, status en
  tijdstip) en de controller antwoordt 204, ook bij een receipt die bij geen poging
  hoort (geteld in `nmc.receipts.afgewezen`). `ReceiptTaakHandler` verwerkt hem.
- `GET /api/nmc/v1/notificaties/events` en `PUT .../events/bevestiging`: de
  eventfeed, zie hieronder.
- `GET /api/nmc/v1/.well-known/jwks.json`: de publieke sleutel van de webhook-JWT, en tijdens
  een sleutelwissel een tweede.
- `POST /api/nmc/v1/contactherstellen`: `ContactherstelService` zet de aanvraag ongewijzigd door
  naar de Contactherstelservice (CHS), met het OIN en de naam van de dienstverlener als
  organisatie, en de controller antwoordt 202 met het antwoord van de CHS. Dat kan alleen voor een
  notificatie die de dienstverlener zelf aanbood: een onbekend `notificatieId` en dat van een
  andere dienstverlener geven dezelfde 400, zodat niet te zien is of het bestaat. Verder toetst en
  bewaart de NMC niets. Een 404 van de CHS met Content-Type `application/problem+json` (geen profiel)
  is een afwijzing (`ChsAfwijzingException`) en wordt 400, zonder de reden in het antwoord; elke
  andere fout, ook een 404 met een andere Content-Type en een antwoord zonder
  `contactherstelId` of `alLopend`, wordt 503 met "probeer het later opnieuw". Zonder
  `nmc.chs.url` antwoordt het 501. `GET` en `PATCH .../contactherstellen/{contactherstelId}` antwoorden 501
  (`Problems.notImplemented`), na de bodyvalidatie uit het contract. Alle drie hebben
  `@Logboek`: het starten met de gehashte ontvanger als betrokkene, de andere twee voorlopig met
  de dienstverlener.
- `POST /api/nmc/v1/chs-callback`: het endpoint voor de terugmelding van de CHS
  (`ChsCallbackController`). Het antwoordt 501, na de bodyvalidatie uit het contract. De CHS komt
  net als NotifyNL niet over FSC: het endpoint heeft `@BuitenFsc`, en `ChsCallbackAuthFilter` laat
  alleen een aanroep met het bearer token uit `nmc.chs.callback-bearer-token` door; zonder
  ingesteld token wordt elke aanroep geweigerd.

**Logboek Dataverwerkingen.** Elk endpoint behalve de JWKS heeft `@Logboek` met een
verwerkingsactiviteit uit `Verwerkingsactiviteiten`: een URN die in het register van
verwerkingsactiviteiten
([ADR 0036](https://github.com/MinBZK/MijnOverheidZakelijk/blob/main/Docs/structurizr/decisions/0036-verwerkingsactiviteiten-in-het-logboek-dataverwerkingen.md))
is omschreven. Die ADR is ook het register volgens AVG artikel 30, met per verwerkingsactiviteit de
persoonsgegevens, de ontvangers en de bewaartermijn. De JWKS bevat alleen publieke sleutels en
schrijft geen logregel. De callback van NotifyNL registreert met dezelfde betrokkene als de aanname: de gehashte ontvanger
van de notificatie (het identificerend nummer bij centrale regie, het e-mailadres bij decentrale
regie). Kent de pod de KEK-versie van de notificatie niet, dan antwoordt de callback 503 nadat de
receipt is opgeslagen, zodat de herhaling van NotifyNL de juiste betrokkene registreert. Staat het logboek uit, dan
ontsleutelt de callback de ontvanger niet en antwoordt hij geen 503. Hoort de
receipt bij geen poging, is de sleutel gewist of is de rij defect, dan is de betrokkene het gehashte
e-mailadres uit de receipt, en zonder dat adres `onbekend`. Het logboek is fail-closed: kan de
regel niet worden geschreven, dan faalt de aanroep, ook als het werk al vastligt. De eventfeed
registreert elke ontvanger van een notificatie op de pagina als betrokkene, elk één keer: de standaard vraagt
bij meerdere betrokkenen een logregel per betrokkene (LDV §3.3.1.1), en de wrapper schrijft die onder de
regel van de aanroep. Een ontvanger waarvan de sleutel gewist is of de rij defect is, telt als `onbekend`,
net als een lege pagina. Kent de pod de KEK-versie van een notificatie niet, dan antwoordt de feed 503,
zodat de herhaling de juiste betrokkenen registreert. Staat het logboek uit, dan zoekt de feed de ontvangers
niet op. De bevestiging registreert met `onbekend`: zij verwerkt alleen een cursor en geen persoonsgegevens. De callback van de CHS
registreert ook met `onbekend`: de NMC slaat het `contactherstelId` niet op en kan de ontvanger er niet mee opzoeken.

**Security headers.** Elk antwoord op de app-poort, ook een foutantwoord dat Quarkus zelf maakt
(zoals de 413), draagt de headers uit de API Design Rules (transport security): `Strict-Transport-Security`, `X-Content-Type-Options`,
`X-Frame-Options` en `Content-Security-Policy: frame-ancestors 'none'` via `quarkus.http.header`,
en `Cache-Control: no-store` via `CacheControlFilter`, alleen als het antwoord geen eigen
`Cache-Control` heeft. Zo houdt de JWKS zijn `max-age`. HSTS staat in de applicatie omdat via FSC
de outway en de inway TLS afhandelen en hem niet zetten; op de directe route van ZAD zet het
platform een eigen HSTS-header. De beheerpoort (`/q/metrics`) is niet publiek en krijgt deze
headers niet. Het OpenAPI-document op `/q/openapi` krijgt daarnaast
`Access-Control-Allow-Origin: *`, zodat een browser op een ander domein het kan lezen; de API
zelf niet. Hoe de NMC zich tot de API Design Rules en het CloudEvents-profiel verhoudt, staat in
[`standaarden.md`](standaarden.md).

### Aanname

Beide intakes gaan via `AannameService`: notificatie op `aangenomen` met event 0, de
versleutelde payload en een verzendtaak in één transactie, met een quotum per dienstverlener
per dag. De aanname roept de Profielservice en NotifyNL niet aan.

**Herhaalde aanvraag.** Met een `dvRef` in de aanvraag is de aanname idempotent op
dienstverlener, referentie en inhoud: een herhaling geeft 202 met het bestaande id, maakt niets
aan en telt niet voor het quotum. De referentie staat niet leesbaar op de rij:
`notificatie.dv_ref_hmac` is een HMAC over dienstverlener en referentie en `payload_hash` een
HMAC over de inhoud, elk met een eigen sleutel uit `hash.pepper` (`HashHelper.hmac`), met de
pepperversie erbij. Twee gelijktijdige aanvragen met dezelfde referentie gaan na elkaar door
een `pg_advisory_xact_lock`; de unieke index `notificatie_dv_ref_idx` is het vangnet. De
herkenning geldt zolang de rij bestaat. Dezelfde referentie met een andere inhoud is een nieuwe
notificatie. Een andere `hash.pepper` geeft andere HMAC's: een herhaling van een aanvraag van
vóór die wijziging wordt dan niet herkend. Hetzelfde geldt voor een aanvraag van vóór versie
0.3.0, waarin `dienstverlener` nog in de inhoud meetelde, en voor een aanvraag van vóór het
aanzetten van de FSC-controle, die op de rij uit de migratie staat: een herhaling daarna is een
nieuwe notificatie. `pepper_versie` staat op de rij voor een latere
rotatie; er is nu één versie.

**Grenzen op de aanvraag.** Het identificerend nummer is 8 of 9 cijfers; `dienst` bestaat niet
alleen uit witruimte en bevat geen regeleinde. De berichtgegevens zijn ten hoogste 50
variabelen, met namen tot 100 en waarden tot 2000 tekens (`BerichtgegevensConstraintValidator`).
Een body boven `quarkus.http.limits.max-body-size` (1 MB) krijgt 413 voordat hij is ingelezen;
die grens geldt voor elk endpoint.

**De dienstverlener komt uit het FSC-toegangstoken.** Een dienstverlener roept het NMC aan
over FSC; de inway geeft het toegangstoken door in de header `Fsc-Authorization`.
`FscToegangFilter` eist dat token op elke controller zonder `@BuitenFsc` (alleen de callbacks
van NotifyNL en de CHS hebben die annotatie). `FscTokenValidator` toetst
de handtekening aan de JWKS van de Manager (`nmc.fsc.jwks-url`), `exp` en `nbf`, en of `iss`,
`aud`, `gid` en `svc` de geconfigureerde uitgever, inway, groep en dienst zijn; een token voor
een gedelegeerde verbinding (`act` met een ingevulde `sub`; OpenFSC laat die anders leeg) wordt
geweigerd. De binding aan het certificaat (`cnf`) kan alleen de inway toetsen.
Wie een geldig token heeft en het NMC buiten de inway om bereikt, wordt
dus tot `exp` op het token alleen beoordeeld. Deze endpoints moeten daarom op netwerkniveau
alleen vanaf de inway bereikbaar zijn; alleen de NotifyNL-callback hoort publiek te zijn. Het
NMC regelt en controleert dat niet zelf: het is een eis aan de
omgeving (`docs/zad-deploy.md`). Het OIN in `sub` wijst de rij in `dienstverlener` aan;
`DvProvider` levert de `dv_id` daarvan, die op elke notificatie en elk event staat. De feed, het
quotum en de herkenning van een herhaalde aanvraag werken daarmee per dienstverlener.

| Situatie | Antwoord |
|----------|----------|
| geen token, of een token dat niet geldig is | 401 met `WWW-Authenticate: Bearer` |
| geldig token, OIN staat niet in het register | 403 |
| de JWKS is niet op te halen of geen JWKS, en er zijn geen sleutels bewaard of de storing duurt langer dan de storingstolerantie | 503 |

Het antwoord zegt niet waarom een token is afgekeurd; de reden staat in de log. De JWKS
wordt `nmc.fsc.jwks-bewaartijd` bewaard, en eerder opnieuw opgehaald bij een token met een
onbekende sleutel. De bewaartijd die de Manager in `Cache-Control` of `Expires` opgeeft, telt
niet: een sleutel die de Manager intrekt, zou anders zo lang geldig blijven als de Manager of een
proxy ervoor opgeeft. Tussen het einde
van een ophaling en de volgende zit ten minste tien seconden (per pod), ook als de ophaling
mislukte (`BegrensdeJwksGet`): zonder bewaarde sleutels krijgt een aanroep in die tijd direct
503. Een aanroep met een token dat op de bewaarde sleutels te controleren is, wacht niet op een
lopende ophaling. Een aanroep die de ophaling nodig heeft (er zijn geen sleutels bewaard, of het
token draagt een onbekende sleutel), wacht er wel op;
`nmc.fsc.jwks-timeout` begrenst het verbinden en elke leesactie, niet de duur van de hele
ophaling, en een mislukte poging wordt één keer herhaald: een ophaling die mislukt kan dus ruim
twee keer de time-out voor het verbinden plus die voor het lezen duren. Bewaarde sleutels
overbruggen een storing bij de Manager tot `nmc.fsc.jwks-storingstolerantie` na de eerste
mislukte ophaling; daarna krijgt elke aanroep 503 tot het ophalen weer lukt. Eén aanroep
tegelijk (per pod) probeert het dan opnieuw; de andere krijgen direct 503 en wachten niet op
die ophaling. Een ingetrokken sleutel geldt daarmee nog ten hoogste de bewaartijd plus de
storingstolerantie.

Een dienstverlener aansluiten is een rij in `dienstverlener` met zijn OIN en naam; daar is nog geen
beheerfunctie voor. De naam gaat bij centrale regie als scope naar de Profielservice en moet daarom
letterlijk de naam zijn waaronder de Profielservice de voorkeuren van deze dienstverlener kent. Wijkt
hij af, dan vindt de lookup geen voorkeur voor deze dienstverlener en valt hij terug op het standaardadres
of een adres zonder scope (`ProfielServiceAdapter`). Notificaties en events van vóór het aanzetten van de controle staan op de
rij uit de migratie en horen niet bij een rij die later is toegevoegd.

Met `nmc.fsc.ingeschakeld=false` (de waarde in dev en test) is er geen controle en telt elke
aanroep voor de dienstverlener uit `nmc.dienstverlener.id`, de rij uit de migratie. De naam van
die rij ("Geconfigureerde dienstverlener") is dan bij centrale regie de scope voor elke aanvraag:
een voorkeur voor een andere dienstverlener vindt de lookup niet, tot beheer de naam van die rij
bijwerkt.

**Ontvanger en personalisation staan versleuteld op de rij** (`Sleutelbeheer`, een
eigen sleutel per notificatie, gewrapt met de KEK): bij decentrale regie het
e-mailadres van de aanroeper, bij centrale regie het identificerend nummer, nooit het
adres uit de Profielservice. Bij het opstarten toetst `KekOpstartcontrole` de geconfigureerde
KEK's aan de sleutels die al in de database staan; een notificatie waarvan de sleutel daarna toch
niet opengaat, eindigt bij het verzenden in `technisch-mislukt`, of in `bezorgstatus-onbekend` als
er al een poging gepland is.

### Statusmodel en eventlog

`notificatie` draagt de status en een versie, `poging` de uitkomst per verzending,
`event` het eventlog met één rij per overgang en het volgnummer gelijk aan de versie. Het
eventlog is ook het audittrail.

`Overgangsfunctie` is de enige schrijver van de status. De deferred constraint trigger
`notificatie_overgang` (V5) bewaakt ook schrijvers buiten Hibernate, maar controleert minder:
een nieuwe rij begint op `AANGENOMEN`, de status verandert alleen met een nieuwe versie, die
precies één hoger is en in dezelfde transactie een event met die versie als volgnummer en
dezelfde status en reden heeft. Welke overgang toegestaan is en de vergrendeling dwingt hij
niet af.

`NotificatieStatus` (levenscyclus) en `PogingStatus` (uitkomst per verzending) staan als
`CHECK`-constraint in V4. In de API en het CloudEvent gaan statussen en redenen als
kebab-case (`toApiValue`).

### Takentabel en worker-lus

Elke bijwerking is een rij in `taak` (per soort gepartitioneerd) met `due` als timer.
`TaakWorker` draait per soort een ronde, `TaakClaimer` claimt de taken en verdeelt ze over de
dienstverleners en het verzendbudget, en de `TaakHandler` van die soort voert ze uit:

| Taaksoort | Handler | Wat hij doet |
|-----------|---------|--------------|
| `VERZENDEN` | `VerzendTaakHandler` | verzending en herverzending |
| `RECEIPT_VERWERKEN` | `ReceiptTaakHandler` | een opgeslagen afleverstatus verwerken |
| `RECONCILIEREN` | `NotifyNLNavraagTaakHandler` | de afleverstatus navragen als de receipt uitblijft |
| `BEZORGING_VASTSTELLEN` | `BezorgingVaststellenTaakHandler` | `bezorgd` na de vaststellingstermijn definitief maken |
| `TERUGKOPPELEN` | `TerugkoppelTaakHandler` | events aan de webhook leveren |
| `WISSEN` | `WisTaakHandler` | de sleutel wissen na een eindstatus |
| `CONTROLE` | `ControleTaakHandler` | vangnet voor notificaties en webhooks zonder taak |
| `ONDERHOUD` | `OnderhoudTaakHandler` | partities, KEK-rotatie en bewaartermijn |
| `ONGELDIG_MELDEN` | nog geen | zie hieronder |

### Time-outs en de lease

Een taak is van een worker zolang zijn lease (`nmc.taak.lease`, 2 minuten) loopt. De worker
verlengt de lease vóór elke taak en de handler vóór elke aanroep van NotifyNL of een webhook,
niet tijdens: een aanroep die langer duurt dan de lease laat een tweede worker dezelfde taak
oppakken. Daarom hebben die aanroepen een grens op hun hele duur die korter is dan de lease:

| Aanroep | Property | Grens |
|---------|----------|-------|
| NotifyNL | `quarkus.rest-client.notify.connect-timeout` plus `quarkus.rest-client.notify.read-timeout` | 2 s + 10 s = 12 s |
| Webhook | `nmc.webhook.timeout` | 10 s |

De read-time-out van de REST-client begrenst zelf niet de hele aanroep: hij geldt tussen twee
stukken antwoord, en ook voor het wachten op een verbinding. Een tegenpartij die haar antwoord
rekt, houdt een aanroep daarmee onbeperkt open. `NotifyNLVerzendAdapter` en `WebhookAdapter`
breken de aanroep daarom zelf af zodra de grens uit de tabel voorbij is.

`ConfigValidatie` weigert bij het opstarten een configuratie waarin de twee time-outs van
NotifyNL samen, of die van de webhook, niet korter zijn dan de lease. Wie de lease verkort of
een time-out verhoogt, ziet dat dus bij het starten. De client van de Profielservice heeft nog
geen eigen time-outs, geen grens op de hele aanroep en geen eigen verlenging van de lease, en
valt buiten die controle; daar gelden de Quarkus-standaarden van 15 s verbinden en 30 s lezen.
De CHS wordt niet vanuit een taak aangeroepen maar synchroon, terwijl de dienstverlener wacht, en
valt dus buiten de lease. Haar client heeft wel time-outs (2 s verbinden, 10 s lezen), maar geen
grens op de hele aanroep: een CHS die haar antwoord rekt, houdt de aanvraag langer open.

Een time-out bij NotifyNL geldt als storing: de verzendtaak en de navraagtaak stellen uit met
`nmc.taak.uitstel` zonder dat het een taakpoging kost.

### Verzenden en herverzenden

`VerzendTaakHandler` zet een notificatie in een eerste transactie op `in-verzending` met een
geplande poging, laat daarbuiten `Aflevering` de Profielservice (bij centrale regie, via
`Adresbepaling`) en NotifyNL aanroepen met het poging-id als `reference`, en zet haar in een
tweede transactie op `verzonden` met een navraagtaak. Een fout over het adres, de partij of de
gegevens van de notificatie geeft een eindstatus. Een storing, elke andere fout van de
Profielservice en elke andere 4xx van NotifyNL op het versturen stellen uit zonder dat het een
taakpoging kost; die laatste kan aan de configuratie van de NMC liggen (API-key, service of
template) en wacht `nmc.notify.afwijzing-uitstel`. Een antwoord zonder bruikbaar id kost een
poging. Een uitgeputte taak met een geplande poging geeft `bezorgstatus-onbekend`, omdat de
e-mail al bij NotifyNL kan liggen. Welke fout waar valt, staat in de javadoc van `Aflevering`;
welk adres uit de Profielservice gekozen wordt in die van `ProfielServiceAdapter`.

**Pauze bij een storing van NotifyNL.** Een systeemfout (geen antwoord, 401, 403, 429, 5xx, een
4xx van een gateway vóór NotifyNL of een onbruikbare API-key) gaat over de aansluiting, niet over
de notificatie. Na `nmc.notify.max-systeemfouten` op rij zet `Verzendpauze` een pauze op de rij in
`verzendpauze`, en claimt geen pod nog `VERZENDEN` of `RECONCILIEREN`; de andere taaksoorten, de
aanname en de feed lopen door. Na de pauze gaat één taak door als proef: slaagt de verzending, dan
is de pauze voorbij, en een systeemfout verdubbelt haar, tot ten hoogste een dag. Alleen
verzendtaken beginnen en beëindigen de pauze; een navraag wacht erop en heft haar niet op. Een
wachtende verzending gaat daarom voor als proef. Is een navraag de proef en eindigt die op een
systeemfout, dan verdubbelt de pauze net zo. `TaakClaimer` leest en vergrendelt de
rij in dezelfde transactie als het verzendbudget, zodat twee pods niet allebei een proef starten.
Fouten van de Profielservice tellen niet mee.

De verzendtaak schrijft nog geen LDV-registratie: de `@Logboek`-interceptor werkt alleen
binnen een REST-aanroep.

`@Logboek` staat op de controllermethode, de transactie op de servicemethode eronder. De
verwerking is dus al gecommit als de logregel wordt geschreven. Faalt dat schrijven, dan krijgt
de aanroeper onder `fail-closed` een fout voor een verwerking die wel is vastgelegd; een
herhaalde aanname zonder `dvRef` maakt dan een tweede notificatie.

Een notificatie krijgt `Verzendbeleid.maxHerverzendingen` herverzendingen: een tijdelijke of
technische fout plant zolang er nog een over is een nieuwe verzendtaak, en op de laatste
toegestane poging leidt een fout tot een eindstatus. `geldig_tot` (aanname plus
`Verzendbeleid.geldigheid` van het berichttype) begrenst het starten van een poging: daarna
eindigt de notificatie in `verlopen`; een poging die al bij NotifyNL ligt loopt door.

`ONGELDIG_MELDEN` is de taaksoort waarmee de NMC bij centrale regie een e-mailadres bij de
Profielservice ongeldig laat verklaren (fase 3). Dat volgt op een `permanent-failure`: het
adres bestaat niet of weigert definitief, dus het hoort niet opnieuw gekozen te worden. Een
tijdelijke fout op de laatste toegestane poging eindigt ook in `niet-bezorgbaar` met reden
`onbereikbaar`, maar zegt niets over het adres en meldt het niet ongeldig. Bij decentrale
regie werkt de OMC zijn eigen DCProfiel bij. De taak wordt nog niet gepland: het contract van
de Profielservice heeft daar nog geen operatie voor.

### Receipts, navraag en vaststellen

Afleverstatussen komen at-least-once en ongeordend binnen. NotifyNL biedt een callback
opnieuw aan bij elke niet-2xx; de NMC antwoordt 2xx zodra `ReceiptOpslag` de receipt als taak
heeft opgeslagen, en een fout in de verwerking laat de taak staan. `ReceiptVerwerker` legt de
uitkomst op de poging vast en ordent op het tijdstip in de receipt, zodat een herhaalde of
oudere receipt niets verandert.

**Receipttijd en registratietijd zijn gescheiden.** Het tijdstip uit de receipt staat op
`poging.receipt_tijdstip` en is het tijdstip voor het afleverbewijs; `event.geregistreerd`
en `notificatie.eindstatus_op` staan op de eigen klok.

**Navraag.** Blijft de receipt uit, dan vraagt `NotifyNLNavraagTaakHandler` de status op
volgens `NotifyNLNavraagmomenten`. Kent NotifyNL de verzending niet meer, dan wordt de
notificatie `bezorgstatus-onbekend`.

**Vaststellen.** Een `delivered` kan binnen de `Vaststellingstermijn` nog door een faalreceipt
herroepen worden; daarna maakt `BezorgingVaststellenTaakHandler` de notificatie
`definitief-bezorgd`.

### Eventfeed en webhook

De Dienstverlener hoort de uitkomst via twee wegen die allebei het eventlog lezen; er is geen
push per overgang.

- **Eventfeed** (`Eventfeed`): de Dienstverlener haalt de events op met een cursor en schrijft
  die terug als bevestiging. De feed leest onder een watermerk, zodat een cursor nooit een
  event overslaat dat later committet. De cursor is ondertekend en gebonden aan het OIN van de
  dienstverlener (`Cursorondertekening`): een aangepaste cursor of die van een ander geeft 400,
  een vervallen cursor 410. De aanroeplimiet
  (`Aanroeplimiet`) telt per pod.
- **Webhook** (`TerugkoppelTaakHandler`, `WebhookDispatcher`): heeft een dienstverlener een
  `webhook_url`, dan levert één terugkoppeltaak per dienstverlener de events na zijn
  leverpositie als CloudEvents-batch aan die URL, met een ondertekende JWT. Een `2xx` is geen
  bevestiging; die blijft de feedcursor. Een mislukte levering wacht steeds langer en pauzeert
  de webhook uiteindelijk.

**De JWKS en een sleutelwissel.** De JWKS staat uit beveiligingsoverweging achter FSC, net als
de andere endpoints voor dienstverleners: zo is alleen de NotifyNL-callback publiek bereikbaar.
Een ontvanger haalt de sleutels dus op over zijn outway. Het antwoord van de JWKS draagt
`Cache-Control: private, max-age=` met `nmc.webhook.jwt.jwks-max-age`, zodat een ontvanger weet
hoe lang hij het mag bewaren. Naast de eigen sleutel publiceert de JWKS de publieke sleutel uit
`nmc.webhook.jwt.extra-public-key` met de id uit `nmc.webhook.jwt.extra-key-id`; het NMC
ondertekent daar niet mee. Een wissel gaat daarmee in drie uitrollen:

1. zet de nieuwe publieke sleutel als extra sleutel en wacht, nadat de uitrol klaar is, minstens
   de `max-age`, zodat elke ontvanger hem kent. Het gaat om de `max-age` die tot dan toe gold: een
   lagere waarde in dezelfde uitrol verkort het wachten niet;
2. maak de nieuwe sleutel de eigen sleutel (`private-key` en `key-id`) en zet de oude publieke
   sleutel als extra sleutel, voor JWT's die nog onderweg zijn;
3. haal de extra sleutel weg, minstens `jwt.geldigheid` nadat de uitrol van stap 2 klaar is.

Alleen een sleutel of alleen een id, een id gelijk aan die van de eigen sleutel, of dezelfde
sleutel als de eigen sleutel laat de applicatie niet starten.

**Webhook en feed leveren hetzelfde CloudEvent.** `NotificatieStatusEvent` bouwt beide;
`id` is `event.cloudevent_id`, zodat een Dienstverlener een event uit de webhook in de feed herkent.
De identity-id is daar ongeschikt voor: die reeks loopt na een herstel uit back-up terug.

### Wissen, onderhoud en partities

Wissen is een wistaak, verwijderen een onderhoudstaak.

- Elke overgang naar een eindstatus plant via `Overgangsfunctie` een `WISSEN`-taak op
  `eindstatus_op` plus `nmc.wissen.termijn`. `WisTaakHandler` wist dan de gewrapte sleutel met
  native SQL, zonder versie en event; daarna is de rij pseudoniem.
- `OnderhoudTaakHandler` is een taak per systeem (eerste rij uit V15) die partities van het
  eventlog aanmaakt en opruimt, sleutels herwrapt na een KEK-rotatie en notificaties verwijdert
  na `nmc.afleverbewijs.bewaartermijn`.
- Het eventlog heeft bereikpartities op `transactie_id` (`EventlogPartitiebeheer`). Een
  partitie gaat pas weg als geen geldige bevestiging of leverpositie erin wijst; een nog niet
  bevestigde cursor kan daardoor vervallen.

### Nog niet gebouwd

- een endpoint om de status van één notificatie op te vragen;
- contactherstel zelf: alleen het doorzetten van een start naar de CHS staat er, niet de status,
  de verwerking van de terugmelding of de keuze tussen herverzending en contactherstel. Laat daar
  een uitbreidingspunt voor open en bouw het niet zonder afstemming;
- de handler voor `ONGELDIG_MELDEN` (wacht op een operatie in het Profielservice-contract);
- de Templating Service-koppeling: templates staan als vaste NotifyNL-template-IDs in
  `BerichtType`. Een eenvoudige mock met een vaste template volstaat, lage prioriteit;
- de OMC-koppeling en de orkestratie die de fasen aan elkaar knoopt;
- het observability-koppelvlak (verwerkings- en statusinformatie voor Dienstafnemers,
  waarschijnlijk voor de wMEBV-bewijslast). Het eventlog is daar al het audittrail voor.

## Technische stack

- **Runtime:** Quarkus 3.40.1, Java 25; één Maven-module met wrapper `./mvnw`
- **API:** contract-first uit `META-INF/openapi.yaml`, `META-INF/contactherstel-openapi.json`,
  `openapi-callback/notifynl-callback-openapi.yaml` en `openapi-callback/chs-callback-openapi.yaml`,
  Quarkus REST + Jackson
- **Uitgaande clients:** quarkus-openapi-generator voor Profielservice, NotifyNL en CHS; één
  REST-client voor de webhooks van de dienstverleners, met de URL per aanroep (`@Url`)
- **Persistentie:** PostgreSQL 18 + Hibernate ORM Panache + Flyway; in tests een embedded
  PostgreSQL (Zonky)
- **Test:** JUnit 5, REST-assured, Mockito, Jazzer (fuzzing)
- **Fouten:** RFC 9457 `application/problem+json` via quarkus-http-problem
- **Audit:** LDV-wrapper (`logboekdataverwerking`) met het logboek voorlopig in een eigen schema in de database van de NMC, `simple` en `fail-closed`; standaard uitgeschakeld, per omgeving aan te zetten
- **Image:** jib, `eclipse-temurin:25-jre`, draait als uid 1001
- **Health:** smallrye-health op `/q/health`; readiness bevat een datasource-check

## Integratie-aannames

- **Versturen bij NotifyNL is synchroon, de afleverstatus asynchroon.** Het
  verzoek is een synchrone POST (JWT gebouwd uit de API-key) die alleen bevestigt
  dat NotifyNL het bericht heeft aangenomen, niet dat het bezorgd is. De echte
  uitkomst komt later via de callback. Die callback-URL en het bijbehorende bearer
  token stel je eenmalig per service/API-key in NotifyNL's dashboard in ("API
  integration" → "Callbacks"); ze zijn geen veld op het verzendverzoek. Het token
  moet gelijk zijn aan `notify.callback.bearer-token`.
- **Het contract van de Profielservice wordt niet automatisch gesynchroniseerd.**
  `src/main/resources/openapi/profielservice_api.json` is een kopie; wijzigt het
  contract in `../moza-profiel-service`, werk de kopie dan bij.

## Verplichte configuratie

Deze waarden staan leeg in `application.properties` en zijn **verplicht**. Zonder `nmc.kek.*`,
`nmc.webhook.jwt.*`, `nmc.feed.cursor-sleutel`, `notify.callback.bearer-token` of (buiten dev en test) `nmc.fsc.*` start de
applicatie niet; `notify.api-key` en `hash.pepper` falen pas bij het eerste gebruik. Lokaal horen
ze in een niet-ingecheckte `src/main/resources/application-dev.properties`; onder `%test` staan
dummywaarden.

| Property | Gebruikt door |
|----------|---------------|
| `notify.api-key` | `NotifyNLVerzendAdapter`: JWT voor NotifyNL |
| `notify.callback.bearer-token` | `NotifyNLCallbackAuthFilter`: controle op de NotifyNL-callback |
| `hash.pepper` | `HashHelper`: HMAC-SHA-256 om BSN/KVK/RSIN en e-mailadressen te pseudonimiseren voor het logboek, en voor de HMAC's van `dvRef` en de inhoud waaraan de aanname een herhaalde aanvraag herkent |
| `nmc.kek.huidige-versie` | `ConfigKekProvider`: KEK-versie waarmee `Sleutelbeheer` nieuwe sleutels wrapt |
| `nmc.kek.versie.<n>` | `ConfigKekProvider`: KEK per versie, base64 van 32 bytes; oudere versies zolang er rijen mee bestaan. `KekOpstartcontrole` laat de applicatie niet starten als een versie ontbreekt of de bestaande sleutels niet opent (tot drie geprobeerd, van notificaties zonder eindstatus). Heeft een versie maar één zo'n sleutel, dan houdt die alleen bij de huidige versie het opstarten tegen |
| `nmc.feed.cursor-sleutel` | `Cursorondertekening`: HMAC-SHA-256 over de cursor van de feed en de webhook, met het OIN van de dienstverlener erin; base64 van 32 bytes, op alle pods gelijk |
| `nmc.webhook.jwt.private-key` | `WebhookSleutel`: RSA-sleutel (PKCS#8-PEM, minstens 2048 bits) voor de webhook-JWT |
| `nmc.webhook.jwt.key-id` | `WebhookSleutel`: `kid` in de JWT-header en de JWKS |
| `nmc.fsc.jwks-url` | `FscTokenValidator`: de JWKS van de Manager die de FSC-toegangstokens uitgeeft |
| `nmc.fsc.uitgever`, `nmc.fsc.inway-adres`, `nmc.fsc.groep`, `nmc.fsc.dienst` | `FscTokenValidator`: de verwachte `iss`, `aud`, `gid` en `svc` van het token |

Ook `quarkus.rest-client.profielservice.url` en `quarkus.rest-client.notify.url` hebben buiten
`%test` geen default. Prod-config loopt via env-vars: zie [`zad-deploy.md`](zad-deploy.md).

`nmc.chs.url` is optioneel: zonder url start de NMC geen contactherstel. Met een url zijn
`nmc.chs.bearer-token` (het token naar de CHS) en `nmc.chs.link` (de `organisatie.link` bij elke
start) verplicht, anders start de applicatie niet (`ConfigValidatie`). De url moet https zijn,
behalve op `localhost` en `127.0.0.1`, en de link een volledig adres. Url en token gaan via
`quarkus.rest-client.chs.url` en `quarkus.openapi-generator.chs_api_yaml.auth.bearer.bearer-token`
naar de gegenereerde client. `nmc.chs.callback-bearer-token`, het token van de CHS op de
callback, is optioneel: zonder wordt elke terugmelding geweigerd.

## Configuratie met een default

Deze waarden hebben een default in `application.properties` en worden alleen per
omgeving overschreven als dat nodig is. De verplichte waarden en secrets staan
hierboven; de volledige lijst env-vars voor ZAD in [`zad-deploy.md`](zad-deploy.md).

| Prefix | Waarvoor |
|--------|----------|
| `nmc.dienstverlener.id` | de rij uit V8; alleen in gebruik als `nmc.fsc.ingeschakeld` uit staat |
| `nmc.fsc.klokmarge`, `nmc.fsc.jwks-timeout`, `nmc.fsc.jwks-bewaartijd`, `nmc.fsc.jwks-storingstolerantie` | klokverschil bij `exp` en `nbf`, time-out voor het verbinden met en elke leesactie op de JWKS, hoe lang een opgehaalde JWKS wordt bewaard, en hoe lang bewaarde sleutels na de eerste mislukte ophaling een storing bij de Manager overbruggen |
| `nmc.taak.*` | interval, batch, lease en max-pogingen van de worker-lus, en het uitstel na een storing |
| `nmc.notify.*` | max-systeemfouten op rij voordat de aanroepen van NotifyNL pauzeren, de wachttijd van de eerste pauze, en het uitstel na een weigering die niet aan de notificatie hoeft te liggen |
| `quarkus.rest-client.notify.connect-timeout`, `quarkus.rest-client.notify.read-timeout` | time-out voor het verbinden met en het lezen van NotifyNL, in milliseconden (2000 en 10000); samen de grens op een hele aanroep; zie "Time-outs en de lease" |
| `quarkus.rest-client.chs.connect-timeout`, `quarkus.rest-client.chs.read-timeout` | time-out voor het verbinden met en het lezen van de CHS, in milliseconden (2000 en 10000); geen grens op een hele aanroep, zie "Time-outs en de lease" |
| `nmc.navraag.*` | momenten en bewaartermijn van NotifyNL |
| `nmc.vaststelling.*` | termijn en callback-venster |
| `nmc.receipt.klokmarge` | hoe ver het tijdstip van een receipt na de eigen klok of vóór het verzenden van de poging mag liggen |
| `nmc.beleid.*` | geldigheid, herverzend-wachttijd en max-herverzendingen; per berichttype te overschrijven als `nmc.beleid.<berichttype>.<sleutel>` |
| `nmc.controle.*` | interval en maximum per ronde van de controletaak |
| `nmc.aanname.quotum-per-dag` | quotum voor een dienstverlener zonder eigen quotum in het register; leeg is onbeperkt |
| `nmc.verzendbudget.*` | tokens per minuut, de reservering van het verzenden en van de navraag |
| `nmc.feed.*` | grootste pagina, aanroepen per minuut, cluster-epoch, max-cursorleeftijd |
| `nmc.webhook.*` | interval, bundel, max-mislukkingen, herpoging- en pauzewachttijd, time-out, `jwt.issuer`, `jwt.geldigheid`, `jwt.jwks-max-age`; `jwt.extra-public-key` en `jwt.extra-key-id` zijn leeg buiten een sleutelwissel |
| `nmc.wissen.termijn` | termijn tot het wissen van de sleutel na een eindstatus |
| `nmc.afleverbewijs.bewaartermijn` | wettelijk nog niet vastgesteld, dus per omgeving |
| `nmc.onderhoud.*` | interval, batch, max-batches, partitie-omvang, partitie-marge, lock-timeout |

Onder `%test` staat de lus uit, is het budget klein zodat tests het uitputten, zijn batch
en partities klein, en is KEK-versie 2 de huidige, zodat de onderhoudstaak sleutels onder
versie 1 kan herwrappen.

## Deploy

ZAD (project `nd-j7s`, component `nmcapi`) is de **PR-preview- en
ontwikkelomgeving**. Elke PR krijgt een `pr-<nummer>`-deployment die zijn
configuratie via `clone-from` erft van de `latest`-deployment; push naar `main`
gaat naar de persistente `latest`-deployment. Dezelfde push deployt ook `latest` in
het tst-project `nt-8bl` (NMC - tst); de `pentest`-deployment daar wordt nooit
automatisch bijgewerkt, alleen met de hand via `deploy-pentest.yml`. Echte
releases draaien op een ander cluster.

De workflow bepaalt alleen wélk container-image draait, en deployt op digest.
Applicatieconfiguratie (datasource, NotifyNL-keys, pepper) staat in de deployment
zelf, in de ZAD Operations Manager, niet in de workflow en niet in deze repo.
Details en debugroutes: [`zad-deploy.md`](zad-deploy.md).
