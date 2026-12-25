# ZAD PR-deploy

`deploy.yml` bouwt per Pull Request een container-image en deployt die naar een
ephemeral ZAD-omgeving (`pr-<nummer>`). Bij sluiten van de PR ruimt
`cleanup-preview` die weer op; zie [Opruimen](#opruimen).

> **Scope:** ZAD is de **PR-preview**- en ontwikkelomgeving: PR-previews en `latest` in
> `nd-j7s`, en `latest` en `pentest` in het tst-project `nt-8bl`. Echte releases draaien
> op een ander cluster. De env-vars uit dit document (datasource, notify, pepper)
> zijn nodig op elke deployomgeving; op ZAD staan ze op de `latest`-deployment,
> op het release-cluster op de eigen deploymentconfig. `latest` is hier de naam van een
> ZAD-deployment die `main` volgt, geen image-tag: de deploy gaat op digest.

Issue: [#749](https://github.com/MinBZK/MijnOverheidZakelijk/issues/749).
ZAD-project: `nd-j7s`.

## Hoe ZAD hier werkt

De `RijksICTGilde/zad-actions/deploy` action zet alleen **welk container-image** +
optioneel **`clone-from`** (config erven van een bestaande deployment). De action
zet **geen** app-config (DB-url, wachtwoorden, `hash.pepper`, notify-keys). Die
config leeft in de deployment zelf, ingesteld in de ZAD **Operations Manager**.
Een PR-deploy erft die via `clone-from latest`.

→ Gevolg: er moet **eenmalig** een base-deployment met de juiste env bestaan,
anders start de app zonder DB en gaat de deploy rood (`/q/health/ready` faalt).

## Eenmalige setup

### 1. Repo-secrets

| Secret | Waarvoor |
| --- | --- |
| `ZAD_API_KEY` | ZAD Operations Manager API key (deploy + cleanup) |
| `ZAD_API_KEY_TST` | Idem voor het tst-project `nt-8bl` (alleen de `latest`-deploy) |

`GITHUB_TOKEN` is automatisch beschikbaar (image push naar GHCR, PR-comment).

### 2. Applicatieconfiguratie in ZAD (managed DB + secrets)

De `zad-actions/deploy` action zet **geen** env-vars of DB-config; de app krijgt
die uit de ZAD-deploymentconfig. Dit is geregeld via de **`latest`-deployment**
(component `nmcapi`), waar `clone-from: latest` in `deploy.yml` naar verwijst.
PR-deploys erven die env.

Benodigde env-vars op die deployment:

| Env var | Reden |
| --- | --- |
| `QUARKUS_DATASOURCE_USERNAME`, `QUARKUS_DATASOURCE_PASSWORD` | Datasource-credentials (managed Postgres) |
| `QUARKUS_DATASOURCE_JDBC_URL` | JDBC-url naar de managed Postgres |
| `QUARKUS_FLYWAY_MIGRATE_AT_START` = `true` | Container draait prod-profiel waar dit `false` is; zonder migraties faalt boot op `schema-management=validate` |
| `NOTIFY_API_KEY` | NotifyNL-integratie. De templates staan per berichttype in `BerichtType` |
| `NOTIFY_CALLBACK_BEARER_TOKEN` | Token dat NotifyNL meestuurt op de receipt-callback; gelijk aan het token in het dashboard van NotifyNL ("API integration" → "Callbacks"). Ontbreekt hij, dan start de app niet |
| `QUARKUS_REST_CLIENT_NOTIFY_URL` | NotifyNL-endpoint; `application.properties` heeft geen default (leeg buiten `%test`), dus verplicht per deployomgeving |
| `QUARKUS_REST_CLIENT_PROFIELSERVICE_URL` | Profielservice-endpoint; idem, geen default, verplicht per deployomgeving |
| `NMC_CHS_URL` | Optioneel. Adres van de Contactherstelservice (CHS), met https en zonder pad. Zonder url stuurt de NMC niets naar de CHS en antwoordt `POST /api/nmc/v1/contactherstellen` 501; met een url zijn de twee hieronder verplicht en start de app zonder niet |
| `NMC_CHS_BEARER_TOKEN` | Token dat de NMC als bearer meestuurt op elke aanroep van de CHS |
| `NMC_CHS_LINK` | Volledig adres (met `https://`) dat de CHS bij elke start als `organisatie.link` meekrijgt |
| `NMC_CHS_CALLBACK_BEARER_TOKEN` | Optioneel. Token dat de CHS als bearer meestuurt op `POST /api/nmc/v1/chs-callback`. Zonder token weigert de NMC elke terugmelding |
| `HASH_PEPPER` | Keyed HMAC pepper (mag niet leeg in prod) |
| `NMC_KEK_HUIDIGE_VERSIE` | Versie van de KEK waarmee `Sleutelbeheer` nieuwe sleutels per notificatie wrapt (geheel getal, 1 of hoger). Ontbreekt hij, dan start de app niet |
| `NMC_KEK_VERSIE_<n>` | KEK van versie `<n>`: base64 van precies 32 random bytes (bijvoorbeeld `openssl rand -base64 32`). Die van de huidige versie is verplicht; ontbreekt hij of is hij geen 32 bytes, dan start de app niet. Een versie houdt altijd dezelfde waarde: bij het opstarten pakt `KekOpstartcontrole` van elke versie tot drie sleutels uit van notificaties zonder eindstatus. Ontbreekt de versie, of gaat geen van die sleutels open (opnieuw gegenereerd, verkeerd geplakt, verkeerde omgeving), dan start de app niet; is het er maar één, dan alleen bij de huidige versie. Gaat een enkele sleutel niet open terwijl de KEK klopt, dan start de app wel: de melding in het log noemt de notificatie, en de verzendtaak zet die op `technisch-mislukt` (of op `bezorgstatus-onbekend` als er al een poging gepland is), zodat de Dienstverlener het hoort. Een pod die bij het opstarten nog geen rijen onder een nieuwe versie zag en voor die versie een andere waarde heeft, zet de rijen van andere pods onder die versie op `technisch-mislukt`; zet een versie daarom in alle pods uit hetzelfde secret. Een rotatie gaat in twee deploys: eerst `NMC_KEK_VERSIE_<n+1>` toevoegen met `NMC_KEK_HUIDIGE_VERSIE` ongewijzigd, en pas als die volledig is uitgerold `NMC_KEK_HUIDIGE_VERSIE` verhogen. Anders wrapt een nieuwe pod onder een versie die een oude pod niet kent; zo'n oude pod start na een herstart niet meer. De onderhoudstaak herwrapt daarna de sleutels onder de oude versie. Een KEK-versie haal je pas weg als `SELECT count(*) FROM notificatie WHERE kek_versie = <n>` nul geeft, en nooit bij een rollback: staan er onder die versie nog notificaties zonder eindstatus, dan start de app niet, en de sleutels van de andere zijn niet meer te herwrappen |
| `NMC_AFLEVERBEWIJS_BEWAARTERMIJN` | Optioneel, default `365d`. Bewaartermijn van het afleverbewijs: daarna verwijdert de onderhoudstaak notificaties, pogingen en eventpartities. De wettelijke termijn is nog niet vastgesteld, dus per omgeving te kiezen; niet korter dan `NMC_WISSEN_TERMIJN`, anders start de app niet |
| `NMC_WISSEN_TERMIJN`, `NMC_FEED_MAX_CURSORLEEFTIJD` | Optioneel, default `7d` en `30d`. Wistermijn van de sleutel na de eindstatus, en de leeftijd waarna een bevestiging of leverpositie het opruimen van het eventlog niet meer tegenhoudt (per dienstverlener te overschrijven met `dienstverlener.max_cursorleeftijd`) |
| `NMC_NOTIFY_MAX_SYSTEEMFOUTEN`, `NMC_NOTIFY_PAUZE_WACHTTIJD` | Optioneel, default `5` en `1m`. Na hoeveel systeemfouten op rij bij het verzenden alle pods stoppen met verzenden en navragen, en hoe lang de eerste pauze duurt; zie de toelichting onder deze tabel |
| `NMC_NOTIFY_AFWIJZING_UITSTEL` | Optioneel, default `1h`. Hoe lang een verzending wacht nadat NotifyNL haar weigerde om iets dat niet aan de notificatie hoeft te liggen; zie de toelichting onder deze tabel |
| `NMC_WEBHOOK_JWT_PRIVATE_KEY` | RSA-sleutel waarmee de NMC de JWT op elke webhook-aanroep ondertekent: PKCS#8-PEM van minstens 2048 bits (`openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048`) |
| `NMC_WEBHOOK_JWT_KEY_ID` | Sleutel-id (`kid`) in de JWT-header en in `GET /api/nmc/v1/.well-known/jwks.json`. Kies bij een nieuwe sleutel een nieuwe id |
| `NMC_WEBHOOK_JWT_EXTRA_PUBLIC_KEY`, `NMC_WEBHOOK_JWT_EXTRA_KEY_ID` | Optioneel, alleen tijdens een sleutelwissel: een tweede publieke RSA-sleutel (X.509-PEM, `openssl pkey -in sleutel.pem -pubout`) en zijn sleutel-id, die de JWKS naast de eigen sleutel publiceert. Zet beide of geen van beide; de stappen staan in `docs/architectuur.md` |
| `NMC_WEBHOOK_JWT_JWKS_MAX_AGE` | Optioneel, default `1h`. Hoe lang een ontvanger de JWKS mag bewaren (`Cache-Control: max-age`) |
| `NMC_FEED_SOURCE` | De `source` van elk CloudEvent: de URN van dit NMC volgens het NL GOV profiel, `urn:nld:oin:<OIN>:systeem:<naam>`. Ontbreekt hij of heeft hij een andere vorm, dan start de app niet |
| `NMC_FSC_INGESCHAKELD` | Optioneel, default `true`. Met `true` eist de NMC op elke aanroep van een dienstverlener een geldig FSC-toegangstoken in de header `Fsc-Authorization`; de vijf waarden hieronder zijn dan verplicht en zonder start de app niet. Met `false` is er geen controle en telt elke aanroep voor de dienstverlener uit de migratie; de naam van die rij is dan ook de scope bij de Profielservice. De env-vars gelden voor het hele component: `latest`, `feature` en elke PR-preview krijgen dezelfde waarde, en een preview is met `true` alleen nog over FSC te bereiken |
| `NMC_FSC_JWKS_URL` | Het adres van de JWKS van de Manager die de tokens uitgeeft: `https://<manager>/.well-known/jwks.json`. Alleen `https` |
| `NMC_FSC_UITGEVER`, `NMC_FSC_GROEP`, `NMC_FSC_DIENST` | De verwachte `iss` (het PeerID van de peer die de NMC aanbiedt), `gid` (de FSC-groep) en `svc` (de naam waaronder de NMC op de inway staat) van het token |
| `NMC_FSC_INWAY_ADRES` | De verwachte `aud` van het token: het adres van de inway waarop de NMC is gepubliceerd, letterlijk zoals de Manager het in het token zet (bijvoorbeeld `https://inway.example.nl:443`). Een token voor een andere inway wordt geweigerd |
| `QUARKUS_TLS_FSC_TRUST_STORE_PEM_CERTS`, `QUARKUS_TLS_FSC_KEY_STORE_PEM_0_CERT`, `QUARKUS_TLS_FSC_KEY_STORE_PEM_0_KEY` | Optioneel. De CA waarmee het certificaat van de Manager is ondertekend, en een clientcertificaat met sleutel als de Manager mTLS eist, elk als pad naar een PEM-bestand. Zonder gelden de CA's van de JVM en gaat er geen clientcertificaat mee |
| `NMC_FEED_CURSOR_SLEUTEL` | Sleutel waarmee de NMC de cursor van de eventfeed en de header `Nmc-Cursor` van de webhook ondertekent, gebonden aan het OIN van de dienstverlener: base64 van precies 32 random bytes (bijvoorbeeld `openssl rand -base64 32`). Ontbreekt hij of is hij geen 32 bytes, dan start de app niet. Zet hem in alle pods uit hetzelfde secret: een cursor van een pod met een andere sleutel krijgt 400. Een nieuwe sleutel maakt elke uitgegeven cursor ongeldig, net als een nieuw OIN van een dienstverlener in het register voor diens cursors: de dienstverlener krijgt dan 400 en moet zelf opnieuw beginnen zonder cursor. Bij de eerste uitrol krijgt een cursor van vóór de ondertekening 410 |
| `NMC_FEED_CLUSTER_EPOCH` | Optioneel, default `1`. Epoch in de cursor van de eventfeed. Beheer verhoogt hem na een herstel uit back-up of een promotie waarbij de transactie-id-reeks niet doorloopt, op alle pods tegelijk; een cursor met een ander epoch krijgt 410 |
| `LOGBOEKDATAVERWERKING_ENABLED` | Logboek Dataverwerkingen (LDV). `%prod` laat 'm leeg, dus verplicht per deployomgeving. Met `true` legt de NMC elke verwerking met `@Logboek` vast in het logboek en zijn de url, gebruiker en het wachtwoord hieronder verplicht. Ontbreekt er een, of is het logboek bij het opstarten niet bereikbaar, dan start de app niet. Elke verwerking wacht op de bevestiging van het logboek en faalt als die uitblijft (`simple` en `fail-closed`): is het logboek niet bereikbaar, dan geven die endpoints een fout. Met `false` is er geen logboek nodig |
| `LOGBOEKDATAVERWERKING_POSTGRESQL_URL` | JDBC-url van het logboek (`jdbc:postgresql://<host>:5432/<database>?currentSchema=<schema>&connectTimeout=5&socketTimeout=10`). Voorlopig de database van de NMC, met een eigen schema voor het logboek in `currentSchema`; zonder komt de tabel in `public`, tussen die van de NMC. Het schema moet al bestaan: de wrapper maakt alleen de tabel aan, en zonder schema start de app niet. Op ZAD maakt `zadctl db schema add logboek` het schema aan; de naam staat dan in `DATABASE_SCHEMA_LOGBOEK` (zie "LDV inrichten op ZAD" hieronder). Zet de time-outs erbij: de wrapper schrijft per pod over één verbinding, met één verwerking tegelijk, en zonder `socketTimeout` wacht een insert op een logboek dat niet meer antwoordt oneindig lang, en daarmee elke verwerking met `@Logboek` op die pod |
| `LOGBOEKDATAVERWERKING_POSTGRESQL_USERNAME`, `LOGBOEKDATAVERWERKING_POSTGRESQL_PASSWORD` | Databaserol voor het logboek. De rol moet in het schema van het logboek een tabel mogen aanmaken: de wrapper maakt bij het opstarten zelf de tabel aan |
| `LOGBOEKDATAVERWERKING_POSTGRESQL_TABLE` | Optioneel, default `spans`. De tabel in het schema van het logboek |
| `QUARKUS_DATASOURCE_JDBC_MAX_SIZE` | Op ZAD verplicht, met `15`. Het maximale aantal verbindingen van de datasource per pod; de default van Quarkus is `50`. ZAD staat per databasegebruiker per deployment 20 verbindingen toe: zonder deze waarde kan één pod onder belasting daarboven komen, en dan faalt elke verwerking die een nieuwe verbinding nodig heeft. Met LDV aan opent de wrapper er per pod één extra onder dezelfde gebruiker. Met `15` blijft er ruimte voor die verbinding en voor een tweede pod tijdens een rolling deploy, zolang de pools niet allebei vol zijn: de pool opent een verbinding pas als hij nodig is |

> **Eis aan de omgeving, nog niet ingericht of gecontroleerd:** met `NMC_FSC_INGESCHAKELD=true`
> moeten de endpoints voor dienstverleners op netwerkniveau alleen vanaf de inway bereikbaar zijn.
> De NMC toetst het token, maar niet of de aanroeper het certificaat heeft waaraan het token
> gebonden is; dat doet alleen de inway. Buiten de inway om blijven alleen
> `/api/nmc/v1/notifynl-callback` (publiek, voor NotifyNL) en `/api/nmc/v1/chs-callback` (voor
> de CHS) bereikbaar.

> **Bij een storing van NotifyNL** (geen antwoord, 401, 403, 429, 5xx, een 4xx van een
> gateway ervoor of een onbruikbare `NOTIFY_API_KEY`) blijft de NMC notificaties aannemen, receipts verwerken en events leveren,
> maar pauzeert het verzenden. Na elke pauze gaat één taak door als proef; mislukt die, dan
> verdubbelt de pauze, tot ten hoogste een dag. Een notificatie die tijdens de pauze haar
> `geldig_tot` passeert, eindigt daarna in `verlopen`. De metriek `nmc.notify.pauze` is 1 zolang
> er een pauze is, `nmc.notify.systeemfouten` telt de fouten per pod en
> `nmc.profielservice.geweigerd` de 401 en 403 van de Profielservice. `nmc.notify.pauze` blijft
> ook na de wachttijd 1 tot NotifyNL weer een verzending verwerkt, ook als het die weigert. Zonder
> aanbod kan een alarm dus blijven staan terwijl NotifyNL al terug is. Is de oorzaak verholpen,
> dan hervat het verzenden vanzelf bij de volgende proef. Eerder hervatten kan met
> `UPDATE verzendpauze SET gepauzeerd_tot = now();`: de volgende claim is dan de proef.

> **Weigert NotifyNL een verzending om iets anders dan het adres of de gegevens** (een team-only
> key, een service in trial mode of zonder e-mailrecht, een onbekend of verwijderd template, of een
> melding die de NMC niet kent), dan wacht die notificatie steeds `NMC_NOTIFY_AFWIJZING_UITSTEL`,
> zonder pauze voor de rest. Na het herstel gaat ze dus binnen die tijd, zolang `geldig_tot` niet
> verstreken is. Elke weigering geeft een ERROR-regel met de melding van NotifyNL en telt in
> `nmc.notify.uitgestelde-afwijzingen`.

> De drie `QUARKUS_DATASOURCE_*` zijn geen env-vars maar **aliassen** op component `nmcapi`
> (`zadctl alias list nmcapi`). Ze vertalen de variabelen die de `postgresql-database`-service
> injecteert: `QUARKUS_DATASOURCE_USERNAME=$APP_DATABASE_USER`,
> `QUARKUS_DATASOURCE_PASSWORD=$APP_DATABASE_PASSWORD` en
> `QUARKUS_DATASOURCE_JDBC_URL=jdbc:postgresql://$APP_DATABASE_SERVER_HOST:$APP_DATABASE_PORT/$APP_DATABASE_DB`.
> Ontbreken ze, dan probeert de app `localhost:5432` en faalt Flyway bij het starten.

> **LDV inrichten op ZAD**, per project (`-p <project>`):
>
> 1. `zadctl db schema add logboek --description "Logboek Dataverwerkingen van de NMC"`. Elke
>    deployment krijgt dan in zijn database het schema `<project>_<deployment>_logboek` (met `_` voor `-`, bijvoorbeeld `nd_j7s_latest_logboek`), met de naam
>    in `DATABASE_SCHEMA_LOGBOEK` (`zadctl -o json db schema list` toont ze per deployment).
> 2. Gebruiker en wachtwoord als aliassen:
>    `zadctl alias add nmcapi 'LOGBOEKDATAVERWERKING_POSTGRESQL_USERNAME=$APP_DATABASE_USER' 'LOGBOEKDATAVERWERKING_POSTGRESQL_PASSWORD=$APP_DATABASE_PASSWORD'`.
> 3. De url als gewone env-var, niet als alias:
>    `zadctl env add nmcapi 'LOGBOEKDATAVERWERKING_POSTGRESQL_URL=jdbc:postgresql://${APP_DATABASE_SERVER_HOST}:${APP_DATABASE_PORT}/${APP_DATABASE_DB}?currentSchema=${DATABASE_SCHEMA_LOGBOEK}&connectTimeout=5&socketTimeout=10'`.
>    Een alias met `$DATABASE_SCHEMA_LOGBOEK` weigert ZAD (422), omdat de controle van aliassen de
>    variabelen van een extra schema niet kent; de pod krijgt de variabele wel. ZAD geeft een env-var
>    ongewijzigd door, en Quarkus vult de `${...}` bij het opstarten in uit de omgeving van de pod.
>    Een alias kan niet per deployment, dus de aliassen en de url gelden voor het hele component.
> 4. `zadctl env add nmcapi 'QUARKUS_DATASOURCE_JDBC_MAX_SIZE=15'`.
> 5. `zadctl env add nmcapi --deployment latest 'LOGBOEKDATAVERWERKING_ENABLED=true'`. Op de
>    deployment zelf: de previews die er al staan, houden LDV uit. Een nieuwe preview kloont de
>    config van `latest` (`clone-from`), neemt deze waarde mee en heeft LDV dus aan, met een eigen
>    `<project>_pr_<nummer>_logboek` in zijn eigen database.
>
> Zet de waarden tussen enkele aanhalingstekens, in PowerShell en in bash, anders vult de shell de
> `$` zelf in. Controle na het opstarten: het log toont `Initializing LDV OpenTelemetry`, en na een
> aanroep met `@Logboek` staat er in `<schema>.spans` een rij met alleen een hash in
> `dpl.core.data_subject_id`. `start_time` en `end_time` staan in milliseconden.

> Quarkus mapt env-vars naar properties via name-mangling (uppercase, niet-alfanumeriek
> → `_`): `QUARKUS_DATASOURCE_USERNAME`/`_PASSWORD`/`_JDBC_URL` vullen de datasource-config,
> `QUARKUS_FLYWAY_MIGRATE_AT_START` overschrijft `%prod.quarkus.flyway.migrate-at-start`.
> `application.properties` bevat hiervoor geen placeholders meer — alle prod-config loopt
> uniform via deze `QUARKUS_*`-env-vars.

> Migratie V15 zet `statement_timeout` (30s), `transaction_timeout` (1min) en
> `idle_in_transaction_session_timeout` (30s) op de databaserol van de datasource, voor
> deze database. Dat vraagt geen extra rechten: een rol mag zijn eigen defaults zetten.
> `transaction_timeout` bestaat vanaf PostgreSQL 17. De onderhoudstaak maakt en verwijdert
> partities van `event` tijdens het draaien; de rol moet dus eigenaar van `event` blijven,
> zoals hij dat is als Flyway de tabellen onder dezelfde rol aanmaakt.

> De NMC hoort een eigen PostgreSQL-instantie te hebben. De eventfeed, de webhook en het
> opruimen van het eventlog lezen onder het watermerk van de oudste lopende transactie, en
> dat watermerk geldt per instantie, niet per database: een lange of vergeten
> schrijftransactie van een andere applicatie op dezelfde instantie zet de feed voor alle
> dienstverleners stil, en de timeouts uit V15 gelden alleen voor de rol van de NMC. Is een
> gedeelde instantie onvermijdelijk, bewaak dan de leeftijd van de oudste open transactie
> van de hele instantie (de watermerkmetriek uit MinBZK/MijnOverheidZakelijk#1253).

> Op de `latest`-deployment in `nd-j7s` wijst `QUARKUS_REST_CLIENT_NOTIFY_URL` naar een
> NotifyNL-mock. De ZAP API-scan (`.github/workflows/zap.yml`) stuurt na elke deploy vanuit
> `main` en elke nacht honderden aanvalsachtige verzoeken naar die deployment, ook naar de
> endpoints die een notificatie versturen. Wijst die URL naar het echte NotifyNL, dan verstuurt
> elke scan mail. Een PR die de scan wijzigt, draait hem tegen de eigen preview; die erft de URL
> via `clone-from` van `latest`.

> Deze env-vars worden nu handmatig gezet. Automatiseren via de ZAD Operations
> Manager API staat open als [#10](https://github.com/MinBZK/moza-notificatiemanagementcomponent/issues/10).

## Hoe het draait

- PR open/synchronize/reopen → `build` (image `pr-<n>` naar GHCR) → `deploy-preview`
  (deploy + wacht op `/q/health/ready` + plaatst deploy-URL als PR-comment).
- PR closed (gemerged of niet) → `cleanup-preview`, via `pull_request_target`: een
  `pull_request`-run start niet voor een PR met een mergeconflict. Die run gebruikt de
  workflow van de base-branch, dus een gestapelde PR ruimt pas goed op als zijn base
  deze versie van `deploy.yml` heeft.

URL-patroon: `https://nmcapi-pr-<n>-nd-j7s.rig.prd1.gn2.quattro.rijksapps.nl`
→ `/q/swagger-ui`, `/q/openapi`, `/q/health/ready`.

## Tst-project (`nt-8bl`)

Naast `nd-j7s` (NMC - dev) bestaat het ZAD-project `nt-8bl` (NMC - tst), met dezelfde opbouw:
component `nmcapi`, `postgresql-database`, `publish-on-web` en de datasource-aliassen. De
env-vars zijn de component-brede van `nd-j7s`, dus dezelfde als de PR-deploys krijgen, niet
de `latest`-overrides. De `notify-cert`-bijlage ontbreekt bewust: de NMC praat hier met een
WireMock en `QUARKUS_TLS_NOTIFY_TRUST_ALL` staat aan. Er zijn twee deployments:

| Deployment | Wordt bijgewerkt door |
| --- | --- |
| `latest` | `deploy-latest-tst` in `deploy.yml`, bij elke push naar `main` (secret `ZAD_API_KEY_TST`) |
| `pentest` | Alleen met de hand: Actions → **ZAD Deploy pentest** (`deploy-pentest.yml`) → *Run workflow*. Bouwt niets: zet het image `main-<sha7>` van de laatste geslaagde main-run van `deploy.yml` op digest op `pentest` |

URL-patroon: `https://nmcapi-<deployment>-nt-8bl.rig.prd1.gn2.quattro.rijksapps.nl`.

### Pentest-dienstverleners

De pentest-peers `nmc-pentest-1` (OIN `00000000000000110000`) en `nmc-pentest-2`
(`00000000000000120000`) komen in het register via de repeatable migratie
`R__pentest_dienstverleners.sql`, niet met de hand: de databasegebruiker van het team mag
alleen lezen. De migratie draait op elke database, ook op `latest`.

- **Webhook-URL zetten:** pas de URL in het script aan via een PR. Flyway draait een
  repeatable migratie opnieuw zodra de inhoud verandert; het id van een bestaande rij blijft
  gelijk. Daarna **ZAD Deploy pentest** draaien, want `pentest` volgt `main` niet.
- Zet de URL vóór de eerste notificatie van de pentesters: een webhook krijgt alleen events van
  na zijn eerste ronde.
- Haal het script niet uit de repo zolang de huidige databases bestaan. Flyway weigert dan te
  starten op elke database waar het gedraaid heeft ("Detected applied migration not resolved
  locally").

## Opruimen

Twee workflows ruimen een preview op. Beide verwijderen de ZAD-deployment `pr-<n>` en het
image `pr-<n>` in GHCR.

| Workflow | Wanneer |
| --- | --- |
| `cleanup-preview` in `deploy.yml` | Bij sluiten van de PR. De deploy-comment blijft staan: de action haalt die alleen weg bij een `pull_request`-event, en deze job draait op `pull_request_target` |
| `zad-scheduled-cleanup.yml` | Dagelijks om 03:17 UTC, en met de hand via *Run workflow* (standaard als dry-run). Vraagt de deployments `pr-<n>` op bij ZAD en ruimt die van gesloten PR's op. Vangnet voor als `cleanup-preview` niet startte of faalde |

Een PR-preview krijgt **geen GitHub-environment**. Een environment verwijderen vraagt
"Administration: write" op de repo, en dat recht kan `GITHUB_TOKEN` in een workflow niet
krijgen. Elke PR liet er dus een achter. De preview-URL staat in de PR-comment
"🚀 Preview Deployment" die de deploy-action plaatst en bij elke deploy bijwerkt.

## Gotchas (al opgelost in de workflow)

- **JDBC-URL** moet volledig zijn: `jdbc:postgresql://host:5432/<db>` (env op
  `latest/nmcapi`), niet enkel host of `jdbc://...`.
- **Image-digest i.p.v. mutable `pr-N` tag**: ZAD/k8s pullt een gelijke tag niet
  opnieuw, waardoor image-wijzigingen niet live kwamen. Deploy gaat nu op digest.
- **Swagger UI** alleen in preview-image via de Maven-flag
  `-Dquarkus.swagger-ui.always-include=true`; prod-build blijft schoon.

## Restpunten

- [ ] De environments `pr-<n>` van vóór deze wijziging met de hand verwijderen. Dat kan
  alleen een repo-admin: `gh api -X DELETE repos/MinBZK/moza-notificatiemanagementcomponent/environments/pr-<n>`.
