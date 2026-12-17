# Toets tegen de verplichte standaarden

Drie standaarden van de pas-toe-of-leg-uit-lijst van het Forum Standaardisatie gelden voor de API
van de NMC. Dit document legt vast wanneer de NMC daaraan is getoetst, waar zij bewust afwijkt en
waarom, en waar de open punten staan. De werkregels die hieruit volgen staan in
[`AGENTS.md`](../AGENTS.md) onder "Standaarden".

## Laatste toets

| Standaard | Getoetste versie |
|-----------|------------------|
| OpenAPI Specification | 3.0.3 (het contract zelf) |
| [NL GOV REST API Design Rules](https://gitdocumentatie.logius.nl/publicatie/api/adr/2.2.2/) | 2.2.2 |
| [NL GOV profile for CloudEvents](https://gitdocumentatie.logius.nl/publicatie/notificatieservices/cloudevents-nl/1.1/) | 1.1 |

Getoetst op 9 december 2026, tegen `main` met contractversie 0.3.0; bijgewerkt op 17 december 2026
voor HSTS en TLS. De toets is met de hand gedaan, regel voor regel naast het contract, de code en
de antwoorden van de applicatie in de testsuite. De Spectral-linter van de API Design Rules is niet
gedraaid. De volledige toets per regel staat bij de story,
[MinBZK/MijnOverheidZakelijk#1206](https://github.com/MinBZK/MijnOverheidZakelijk/issues/1206).

## Geaccepteerde afwijkingen

| Regel | Afwijking | Reden |
|-------|-----------|-------|
| `/core/naming-resources` | De segmenten `centraal` en `decentraal` zijn geen zelfstandige naamwoorden | Ze zijn geen resource: ze zeggen onder welke regie de notificatie wordt aangeboden, en de twee aanvragen hebben elk een eigen schema |
| `/core/path-segments-kebab-case` | `/.well-known/jwks.json` | Het pad volgt RFC 8615 en de gangbare naam van een JWKS, waar een Dienstverlener en zijn bibliotheek naar zoeken |
| `/core/uri-version` | Geen `servers`-blok in `openapi.yaml`; de versie staat in het pad (`/api/nmc/v1`) | Zonder `servers` wijst Swagger UI op elke omgeving naar de eigen host. De linter meldt dit als fout |
| `/core/transport/security-headers` | De JWKS draagt `Cache-Control: private, max-age=` in plaats van `no-store` | Een ontvanger hoort de publieke sleutels te bewaren, en haalt ze anders bij elke webhook opnieuw op |
| `/core/error-handling/problem-details`, `/core/version-header` | De 413 heeft geen body en geen `API-Version` | De server weigert de aanvraag voordat de applicatie hem ziet. De security headers heeft hij wel |
| CloudEvents: `dataschema` | Ontbreekt | Optioneel. Het schema van `data` staat in het contract (`NotificatieStatusData`) |
| CloudEvents: `sequence` | Oplopend per notificatie (`subject`), niet per `source` | De statusovergangen van één notificatie zijn wat een Dienstverlener moet ordenen; over notificaties heen geeft de cursor van de feed de volgorde. Het contract beschrijft dit |
| CloudEvents: `sequencetype` | Ontbreekt | De waarde `Integer` uit het profiel schrijft een 32-bits getal zonder voorloopnullen voor, en `sequence` heeft negentien cijfers met voorloopnullen |
| CloudEvents: webhook | Geen validatie van het adres vooraf (`OPTIONS` met `WebHook-Request-Origin`) | De webhook-URL komt bij de onboarding in het register en niet uit een aanvraag, en gaat vóór elke levering door `WebhookUrlValidator` |
| CloudEvents: feed | De feed antwoordt met `application/json`, een object met `events` en `cursor`, en geen kale CloudEvents-batch | De cursor hoort bij de pagina en past niet in een batch; het profiel beschrijft geen leesmodel |

## Open punten

De afwijkingen die nog opgelost of beoordeeld moeten worden, staan in
[MinBZK/MijnOverheidZakelijk#1927](https://github.com/MinBZK/MijnOverheidZakelijk/issues/1927).
De vaste locatie `/openapi.json` (`/core/publish-openapi`) heeft een eigen story.

## Bijhouden

Wie het contract, een foutantwoord, een header of het CloudEvent wijzigt, werkt dit document bij
in dezelfde PR: een nieuwe afwijking komt in de tabel, een opgelost open punt gaat uit de story.
Bij een nieuwe versie van een van de drie standaarden hoort een nieuwe toets, met de versie en de
datum bovenaan.
