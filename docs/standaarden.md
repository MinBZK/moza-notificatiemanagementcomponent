# Toets tegen de verplichte standaarden

Drie standaarden van de pas-toe-of-leg-uit-lijst van het Forum Standaardisatie gelden voor de API
van de NMC. Dit document legt vast wat de NMC daarvan doet, waar zij afwijkt en waarom, en wat
nog open staat. De werkregels die hieruit volgen staan in [`AGENTS.md`](../AGENTS.md) onder
"Standaarden" en in `.claude/rules/contract.md`.

| Standaard | Getoetste versie |
|-----------|------------------|
| OpenAPI Specification | 3.0.3 (het contract zelf) |
| [NL GOV REST API Design Rules](https://gitdocumentatie.logius.nl/publicatie/api/adr/2.2.2/) | 2.2.2 |
| [NL GOV profile for CloudEvents](https://gitdocumentatie.logius.nl/publicatie/notificatieservices/cloudevents-nl/1.1/) | 1.1 |

Getoetst op 9 december 2026, tegen `main` met contractversie 0.3.0. De toets is met de hand
gedaan: de tekst van elke regel naast het contract (`META-INF/openapi.yaml`,
`META-INF/contactherstel-openapi.json`), de code en de antwoorden van de draaiende applicatie in
de testsuite. De Spectral-linter van de API Design Rules is niet gedraaid; zie
[Open punten](#open-punten).

Betekenis van de uitkomst:

- **voldoet**: gecontroleerd, met de plek waar het staat of de test die het bewaakt;
- **afwijking**: de NMC doet niet wat de regel vraagt en dat is nog niet opgelost;
- **geaccepteerd**: de NMC wijkt bewust af, met de reden;
- **n.v.t.**: de regel raakt de NMC niet;
- **buiten de applicatie**: de regel wordt elders ingevuld of is een afspraak, geen code.

## OpenAPI Specification

Het gepubliceerde document is `/q/openapi`: `openapi.yaml` samengevoegd met het
contactherstelcontract. De eisen komen uit `/core/doc-openapi` en `/core/publish-openapi`.

| Eis | Uitkomst | Onderbouwing |
|-----|----------|--------------|
| Document volgens OpenAPI 3 of hoger | voldoet | `openapi: 3.0.3` in beide contracten |
| In JSON beschikbaar | voldoet | `/q/openapi?format=json`, `/q/openapi.json` en `/q/openapi` met `Accept: application/json` geven JSON; zonder voorkeur is het YAML. `GepubliceerdeSpecTest` |
| Zonder authenticatie op te halen | voldoet | `/q/openapi` is geen controller, dus `FscToegangFilter` geldt er niet. `FscToegangFilterTest.openapi_zonderToken_isBereikbaar` toetst het met de tokencontrole aan |
| `Access-Control-Allow-Origin: *` op het document | voldoet, in deze toets toegevoegd | `quarkus.http.header."Access-Control-Allow-Origin"` op `/q/openapi*`. De API zelf, Swagger UI en de healthcheck krijgen de header niet. `GepubliceerdeSpecTest` toetst beide kanten |
| Vaste locatie `openapi.json` onder het basispad (`/api/nmc/v1/openapi.json`) | afwijking | Het document staat op `/q/openapi`. Dit is een eigen story en valt buiten deze toets |
| Elke `$ref` is op te lossen | voldoet | `GepubliceerdeSpecTest.elkeSchemaverwijzing_inGepubliceerdeSpec_bestaat` |

Een preflight (`OPTIONS /q/openapi`) geeft 404. Dat hindert niet: een `GET` zonder eigen headers
is een eenvoudig verzoek waarvoor een browser geen preflight stuurt.

## API Design Rules

Elke regel uit versie 2.2.2, in de volgorde van de standaard.

### Resources en naamgeving

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/naming-resources` | voldoet, met een geaccepteerde kwalificatie | De resources zijn zelfstandige naamwoorden: `notificaties`, `events`, `bevestiging`, `contactherstellen`. De segmenten `centraal` en `decentraal` in `/centraal/notificaties` en `/decentraal/notificaties` zijn bijvoeglijke naamwoorden. Ze zijn geen resource: ze zeggen onder welke regie de notificatie wordt aangeboden, en de twee aanvragen hebben elk een eigen schema |
| `/core/naming-collections` | voldoet | Collecties in het meervoud. `bevestiging` is één resource per Dienstverlener, geschreven met `PUT` |
| `/core/interface-language` | voldoet | Paden, velden en statuswaarden zijn Nederlands. Engels zijn `events` en `cursor`, en de namen die een andere standaard voorschrijft: de attributen van het CloudEvent, de velden van de JWKS (RFC 7517) en die van het `Problem`-schema (RFC 9457), met daarin `violations`, `field`, `in` en `message` |
| `/core/no-trailing-slash` | afwijking | De paden in het contract hebben geen slash aan het eind, maar `GET /api/nmc/v1/notificaties/events/` geeft hetzelfde antwoord als zonder slash, waar de regel 404 eist. Quarkus REST haalt de slash weg en heeft daar geen instelling voor; het vraagt een eigen filter. Zie [Open punten](#open-punten) |
| `/core/path-segments-kebab-case` | geaccepteerd | Alle segmenten zijn kebab-case, behalve `/.well-known/jwks.json`: een punt vooraan en een extensie. Dat pad volgt RFC 8615 en de gangbare naam van een JWKS, waar een Dienstverlener en zijn bibliotheek naar zoeken |
| `/core/query-keys-camel-case` | voldoet | De enige query-parameters zijn `cursor` en `limiet` |
| `/core/hide-implementation` | afwijking (klein) | De paden van de API tonen geen implementatie. De teksten die Quarkus zelf maakt doen dat wel, en zijn Engels: elke `title` ("Bad Request", "Not Found"), de `detail` van een 404 en een 405 ("HTTP 404 Not Found"), van een 406 en een 415 ("... did not match the value in @Produces" en "@Consumes"), van een onleesbare body ("Malformed request body", met een extra lid `field`) en de melding per afgekeurd veld ("must be greater than or equal to 1") |

### Datum en tijd

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/date-time/format` | voldoet | Het enige tijdveld in `openapi.yaml` is `time` van het CloudEvent, `type: string` met `format: date-time`. `CloudEventContractTest` toetst dat het als tekst over de lijn gaat en niet als getal |
| `/core/date-time/timezone` | voldoet | Geen enkele aanvraag heeft een tijdveld. `Event` legt het tijdstip vast in UTC |
| `/core/date-time/date-omit-time-portion` | n.v.t. | Er is geen veld met alleen een datum |

### HTTP

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/http-methods` | voldoet | Alleen `GET`, `POST`, `PUT` en `PATCH`, elk met de betekenis uit RFC 9110 |
| `/core/http-safety` | voldoet | `GET` wijzigt niets. `PUT .../events/bevestiging` is idempotent: een oudere cursor verandert niets en krijgt toch 204 |
| `/core/http-response-code` | voldoet | 202 bij de aanname, 204 bij de bevestiging, 410 bij een vervallen cursor, 429 bij quotum en aanroeplimiet, 501 voor contactherstel zolang dat niet gebouwd is |
| `/core/stateless` | voldoet | Geen sessie. De cursor van de feed komt van de client; de bevestiging is opgeslagen toestand van de Dienstverlener, geen sessie |
| `/core/nested-child` | voldoet | `events` en `bevestiging` hangen onder `notificaties` |
| `/core/resource-operations` | voldoet | Bevestigen is een eigen resource; er is geen pad met een werkwoord |

### Foutafhandeling

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/error-handling/problem-details` | afwijking | Foutantwoorden zijn `application/problem+json` met `status`, `title` en `detail`, ook de 401, 404, 405, 406 en 415 die Quarkus zelf maakt. Drie punten wijken af: (1) de 413 heeft geen body, omdat de server de aanvraag weigert voordat de applicatie hem ziet; (2) bij een afgekeurd veld blijft `detail` volgens het contract leeg en staat de reden in `violations`; (3) het schema `Problem` in het contract noemt `status`, `title` en `detail` niet als verplicht |
| `/core/error-handling/invalid-input` | afwijking | Een ongeldige aanvraag, een ongeldige cursor en een `limiet` onder 1 geven 400; de body wordt tegen het contract gevalideerd. Een `limiet` die geen 32-bits geheel getal is (`abc`, `1.5`, `99999999999`) geeft 404, waar het contract en de regel 400 vragen: Quarkus REST beantwoordt een query-parameter die het niet kan omzetten als een pad dat niet bestaat. Zie [Open punten](#open-punten) |
| `/core/error-handling/all-errors` | voldoet | `violations` noemt elk afgekeurd veld |

### Documentatie

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/doc-openapi` | voldoet | Zie [OpenAPI Specification](#openapi-specification) |
| `/core/doc-openapi-contact` | voldoet | `info.contact` met `name`, `email` en `url`, in beide contracten; het adres is dat van het team |
| `/core/doc-language` | voldoet | Het contract is in het Nederlands geschreven |
| `/core/publish-openapi` | afwijking op de locatie | Zie [OpenAPI Specification](#openapi-specification) |

### Versiebeheer

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/uri-version` | geaccepteerd | Elk pad begint met `/api/nmc/v1`. De linter zoekt de versie in `servers`, en dat blok ontbreekt bewust, zodat Swagger UI op elke omgeving de eigen host gebruikt. De linter meldt dit dus als fout |
| `/core/semver` | afwijking | `info.version` is `0.3.0` en heeft de vorm van Semantic Versioning, maar de URI zegt `v1`. Zolang de versie onder 1.0.0 blijft, gaat een contractbreuk in een minor-versie mee |
| `/core/version-header` | voldoet, op de 413 na | `ApiVersionFilter` zet `API-Version` op elk antwoord van een controller en op de 401, 404, 405, 406 en 415. Het OpenAPI-document is geen controller en krijgt de header uit `quarkus.http.header` op `/q/openapi*`; `GepubliceerdeSpecTest` toetst dat hij gelijk is aan `info.version`. De 413 heeft hem niet, om dezelfde reden als hierboven. Swagger UI en de healthcheck horen niet bij de API en hebben hem niet. `ConfiguratiePariteitTest` houdt de header gelijk aan `info.version` |
| `/core/changelog` | afwijking | Er is geen gepubliceerd changelog van de API-versies |
| `/core/deprecation-schedule` | buiten de applicatie | Er is nog niets uitgefaseerd; er is ook nog geen afspraak hoe dat gaat |
| `/core/transition-period` | buiten de applicatie | Er is één major-versie |

### Transport security

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/transport/tls` | voldoet, buiten de applicatie | De applicatie spreekt zelf geen TLS. Via FSC loopt het verkeer over mTLS tussen de outway en de inway; FSC maakt dat verplicht, en de groepsregels bepalen de minimale TLS-versie. Op de directe route van ZAD (de NotifyNL-callback, het OpenAPI-document) handelt het platform TLS af |
| `/core/transport/no-sensitive-uris` | voldoet | BSN, KVK-nummer, RSIN en e-mailadres staan in de body. In een URI staan alleen de cursor en het id van een contactherstel |
| `/core/transport/security-headers` | voldoet, op de JWKS na | `Strict-Transport-Security`, `Cache-Control: no-store`, `Content-Security-Policy: frame-ancestors 'none'`, `X-Content-Type-Options: nosniff` en `X-Frame-Options: DENY` staan op elk antwoord van de app-poort; `SecurityHeadersTest` bewaakt het. Bewust anders is de JWKS: die draagt `Cache-Control: private, max-age=`, omdat een ontvanger de publieke sleutels hoort te bewaren en ze anders bij elke webhook opnieuw ophaalt; dezelfde test bewaakt ook dat. HSTS staat in de applicatie omdat de outway en de inway hem niet zetten; op de directe route van ZAD zet het platform een eigen HSTS-header |
| `/core/transport/cors` | voldoet | De API stuurt geen `Access-Control-Allow-Origin`, dus een browser op een ander domein kan haar niet lezen. Alleen het OpenAPI-document staat elke origin toe, wat de regel daarvoor toelaat |

### Modules

| Regel | Uitkomst | Onderbouwing |
|-------|----------|--------------|
| `/core/modules/geospatial` | n.v.t. | Geen geografische gegevens |
| `/core/modules/signing` | te beoordelen | De webhook-aanroep draagt een JWT (RS256) met `body_sha256`, de hash van de body. Dat is een vorm van ondertekenen van de payload, en niet die van de module (JAdES, `PS256`). Zie [Open punten](#open-punten) |
| `/core/modules/encryption` | n.v.t. | Geen versleutelde payloads over de lijn |

## NL GOV profile for CloudEvents

De NMC geeft één soort CloudEvent uit: de statusovergang van een notificatie
(`NotificatieStatusEvent`), gelijk in de eventfeed en op de webhook. Het schema staat in
`openapi.yaml`; `CloudEventContractTest` toetst de vorm die over de lijn gaat.

### Attributen

| Attribuut | Wat de NMC zet | Uitkomst | Onderbouwing |
|-----------|----------------|----------|--------------|
| `specversion` | `1.0` | voldoet | Verplicht en vast |
| `id` | De UUID van het event uit het eventlog | voldoet | Het profiel eist een blijvend id als dat er is. Dit id is opgeslagen en in de feed en op de webhook hetzelfde, zodat `source` + `id` een dubbel event herkenbaar maakt |
| `source` | `urn:nld:oin:<OIN>:systeem:<naam>`, uit `nmc.feed.source` | voldoet | De vorm die het profiel aanbeveelt. `FeedConfig` dwingt hem af met een patroon; zonder geldige waarde start de applicatie niet. De eerdere vorm, een pad naar de notificatie, is vervangen |
| `type` | `nl.mijnoverheidzakelijk.nmc.notificatie.status.<status>` | voldoet | Reverse domain name notation, met de naam van de bron en niet van een organisatie. Het contract beschrijft elke statuswaarde. Er staat geen versie in; dat mag de producent zelf bepalen |
| `subject` | Het id van de notificatie, zonder voorvoegsel | voldoet | Een niet-lege string. Het profiel stelt de precieze invulling uit; de kale identificerende waarde volgt het voorbeeld uit het profiel en ADR 0024. Het is een UUID, dus geen gevoelig gegeven in een contextattribuut |
| `time` | Het tijdstip waarop de NMC de overgang vastlegde, in UTC | voldoet | Het profiel vraagt het moment van vastleggen en niet dat van de gebeurtenis, en dat de betekenis beschreven is; die staat in het contract |
| `datacontenttype` | `application/json` | voldoet | Het aanbevolen formaat |
| `dataschema` | ontbreekt | geaccepteerd | Optioneel. Het schema van `data` staat in het contract (`NotificatieStatusData`); een eigen URI ervoor is er niet zolang het document geen vaste locatie heeft |
| `sequence` | De versie van de notificatie als negentien cijfers met voorloopnullen | geaccepteerd | Een niet-lege string die als tekst te ordenen is, maar per notificatie (`subject`) oplopend en aaneengesloten, waar de sequence-extensie de volgorde per `source` bedoelt. Twee notificaties van dezelfde `source` hebben dus allebei een event met hetzelfde volgnummer. De statusovergangen van één notificatie zijn wat een Dienstverlener moet ordenen; over notificaties heen geeft de cursor van de feed de volgorde. Het contract beschrijft dat `sequence` per `subject` geldt |
| `sequencetype` | ontbreekt | geaccepteerd | Optioneel. De waarde `Integer` uit het profiel past niet: die schrijft een 32-bits getal zonder voorloopnullen voor. Het contract beschrijft de betekenis van `sequence` |
| `dataref` | ontbreekt | n.v.t. | De payload is klein en staat in het event |
| `data` | Vorige en nieuwe status, reden en versie | voldoet | JSON; geen persoonsgegevens |

De namen van de attributen zijn kleine letters. Een event blijft ver onder de 64 kB die het
profiel als grens noemt.

### Formaat en transport

Bijlage A van het profiel beveelt het JSON-formaat, de HTTP-binding en de webhookspecificatie van
CloudEvents aan, en noemt de uitwerking daarvan een richtlijn en nog geen standaard.

| Onderdeel | Uitkomst | Onderbouwing |
|-----------|----------|--------------|
| JSON Event Format | voldoet | Elk event is een JSON-object in structured mode |
| Webhook: batch | voldoet | `POST` met `Content-Type: application/cloudevents-batch+json` en een array van events (`WebhookClient`) |
| Webhook: autorisatie | voldoet | Een bearer token in `Authorization` |
| Webhook: validatie van het adres vooraf (`OPTIONS` met `WebHook-Request-Origin`) | geaccepteerd | Niet gebouwd. De webhook-URL komt bij de onboarding in het register en niet uit een aanvraag, en gaat vóór elke levering door `WebhookUrlValidator` |
| Feed: mediatype | geaccepteerd | De feed antwoordt met `application/json`: een object met `events` en `cursor`, en geen kale CloudEvents-batch. De cursor hoort bij de pagina en past niet in een batch; het profiel beschrijft geen leesmodel |

## Open punten

Deze punten zijn niet in deze toets opgelost. Elk vraagt een besluit of een eigen wijziging.

1. **Slash aan het eind** (`/core/no-trailing-slash`): een filter dat een pad onder `/api/` met
   een slash aan het eind met 404 beantwoordt.
2. **Query-parameter die niet om te zetten is** (`/core/error-handling/invalid-input`): een
   `limiet` die geen geheel getal is met 400 beantwoorden in plaats van 404.
3. **Foutantwoorden** (`/core/error-handling/problem-details`, `/core/hide-implementation`):
   `detail` vullen bij een afgekeurd veld, `status`, `title` en `detail` verplicht maken in het
   schema `Problem`, en de Engelse teksten van Quarkus vervangen. De 413 zonder body blijft,
   tenzij de grens naar de applicatie verhuist.
4. **Versie** (`/core/semver`, `/core/changelog`): wanneer het contract 1.0.0 wordt, en waar het
   changelog komt.
5. **Ondertekening van de webhook** (`/core/modules/signing`): beoordelen of de JWT met
   `body_sha256` onder de module valt, en zo ja of de NMC overstapt of de afwijking uitlegt. Dit
   raakt het contract met de Dienstverlener.
6. **Locatie van het document** (`/core/publish-openapi`): de eigen story voor `/openapi.json`.
7. **Linter**: de Spectral-ruleset van de API Design Rules
   (`https://static.developer.overheid.nl/adr/ruleset.yaml`) is niet gedraaid. Uit de regels is
   te verwachten dat hij het ontbrekende `servers`-blok en het ontbreken van `/openapi.json`
   meldt. Hem in CI draaien dwingt het deel van de regels af dat uit het document te lezen is.

## Bijhouden

Deze toets is een momentopname. Wie het contract, een foutantwoord, een header of het CloudEvent
wijzigt, werkt de regel in dit document bij in dezelfde PR. Bij een nieuwe versie van een van de
drie standaarden hoort een nieuwe toets, met de versie en de datum bovenaan.
