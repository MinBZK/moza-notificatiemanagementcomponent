# NMC op Fundament

De NMC draait op [Fundament](https://docs.fundament-poc.nl) (of een ander Haven-cluster) als gewone
workload in een namespace, met een eigen PostgreSQL uit CloudNativePG, via de Helm-chart in
`chart/nmc`. De externe diensten (Profielservice, NotifyNL) komen lokaal uit
[moza-mock](https://github.com/MinBZK/moza-mock).

Issue: MinBZK/MijnOverheidZakelijk#1637. Getest op de lokale Fundament-sandbox en op het fieldlab
(`cluster-c`, november 2026).

```text
namespace moza-mock                namespace nmc
┌──────────────────────┐           ┌───────────────────────────────┐
│ moza-mock (WireMock) │◄──────────┤ nmc ──► nmc-db (CNPG, PG 18)  │
│  /api/profielservice │   HTTP    │                               │
│  /notifynl/lokaal/…  ├──────────►│ /api/nmc/v1/notifynl-callback │
└──────────────────────┘  receipt  └───────────────────────────────┘
```

FSC zit niet in de chart. Op ZAD loopt FSC via de gedeelde MOZa-peer uit
[moza-fsc-moza-peer](https://github.com/MinBZK/moza-fsc-moza-peer); de NMC roept dan de outway van die
peer aan in plaats van de Profielservice zelf (`profielservice.url`).

## Lokaal: de Fundament-sandbox

Voorwaarde: het lokale platform van Fundament met zijn plugin-sandbox (`k3d-fundament-plugin`), met de
plug-ins cert-manager en CloudNativePG; zie de
[ontwikkeldocumentatie van Fundament](https://github.com/fundament-oss/fundament/blob/master/docs/developer/plugins/testing-plugins-locally.md).
Alle commando's hieronder met `--context k3d-fundament-plugin` (of `--kube-context` bij helm).

### 1. Geheimen

De charts maken geen Secrets aan. Het bearer token van de NotifyNL-callback staat in beide namespaces
en moet gelijk zijn, anders weigert de NMC de receipt met 401 en blijft een notificatie op `SENDING`.

```bash
kubectl create namespace moza-mock
kubectl create namespace nmc

TOKEN=$(openssl rand -hex 32)
uuid() { cat /proc/sys/kernel/random/uuid; }
(umask 077; openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out /tmp/webhook.pem)   # PKCS#8-PEM, alleen voor jou leesbaar

kubectl -n moza-mock create secret generic moza-mock-admin \
  --from-literal=gebruiker=admin --from-literal=wachtwoord="$(openssl rand -hex 16)"
kubectl -n moza-mock create secret generic moza-mock-notifynl --from-literal=callback-token="$TOKEN"

kubectl -n nmc create secret generic nmc-secrets \
  --from-literal=NOTIFY_API_KEY="fundament-lokaal-$(uuid)-$(uuid)" \
  --from-literal=NOTIFY_CALLBACK_BEARER_TOKEN="$TOKEN" \
  --from-literal=HASH_PEPPER="$(openssl rand -hex 32)" \
  --from-literal=NMC_KEK_VERSIE_1="$(openssl rand -base64 32)" \
  --from-file=NMC_WEBHOOK_JWT_PRIVATE_KEY=/tmp/webhook.pem
rm /tmp/webhook.pem
```

- `NOTIFY_API_KEY` heeft de vorm van een NotifyNL-key (`<naam>-<service-id>-<secret>`, twee UUID's
  aan het eind); de mock controleert de handtekening niet.
- `--from-literal` met `$(...)` zet geen newline in de waarde. `openssl rand > bestand` plus
  `--from-file` wel, en dan verschillen de tokens aan beide kanten.

### 2. Installeren

`values-lokaal.yaml` pint geen image: geef de digest van een image van main (`main-<sha>` in GHCR) mee.

```bash
helm -n moza-mock install moza-mock <moza-mock>/chart/moza-mock -f <moza-mock>/chart/moza-mock/values-lokaal.yaml
helm -n nmc install nmc chart/nmc -f chart/nmc/values-lokaal.yaml --set image.digest=sha256:<digest>
```

Bij een nieuwe installatie start de NMC eerder dan zijn database. Flyway probeert dan tot 30 keer
met 5 seconden ertussen (`QUARKUS_FLYWAY_CONNECT_RETRIES`), en migreert daarna tot en met de laatste
`V*.sql`. Ontbreekt het Secret `nmc-db-app` nog, dan staat de pod even in `CreateContainerConfigError`;
dat lost zichzelf op.

`helm uninstall nmc` laat het CNPG-`Cluster` en zijn PVC staan (`helm.sh/resource-policy: keep`):
daarin staan de notificaties en het afleverbewijs. Weggooien gaat bewust met
`kubectl -n nmc delete cluster nmc-db`.

### 3. Controleren

```bash
kubectl -n nmc port-forward svc/nmc 8080:8080 &
kubectl -n moza-mock port-forward svc/moza-mock 8081:8080 &

curl -s localhost:8080/q/health/ready
curl -s localhost:8080/api/nmc/v1/.well-known/jwks.json          # toont kid fundament-lokaal-1
curl -s -X POST localhost:8080/api/nmc/v1/centraal/notificaties -H 'Content-Type: application/json' \
  -d '{"identificatieType":"KVK","identificatieNummer":"68750110","dienstverlener":"RVO","dienst":"eLoket","berichtType":"Demo template","berichtgegevens":{"naam":"Test BV Donald"}}'
curl -s -u admin:<wachtwoord> localhost:8081/__admin/requests   # Profielservice- en NotifyNL-aanroepen
```

Of met Bruno: de collectie van moza-mock, request `nmc/1-centrale-notificatie`, environment `lokaal`.

## Lokaal stoppen en weer starten

In `~/dev/fundament`, in WSL:

```bash
mise exec -- k3d cluster stop fundament fundament-plugin                 # stoppen (niet met docker stop)
docker start registry.localhost plugin-registry.localhost
mise exec -- k3d cluster start fundament fundament-plugin                # weer starten
```

- Faalt het starten met `error waiting for log line … status=restarting`, dan herstartte de node één
  keer; start daarna `fundament-plugin` apart. Geeft `kubectl --context k3d-fundament` daarna
  `x509: certificate signed by unknown authority`, dan wijst de load balancer nog naar het oude IP van
  de node: `docker restart k3d-fundament-serverlb`.
- Port-forwards stoppen bij het stoppen; start ze opnieuw.

## Wat de chart verwacht

| Waarde | Waarvoor |
|---|---|
| `image.digest` | Verplicht. Een tag wordt bij een gelijke naam niet opnieuw gepulld |
| `profielservice.url`, `notify.url` | Verplicht. Bij de mock is het target in `…/notifynl/<target>` de bestemming van de receipt |
| `webhook.jwtKeyId`, `feed.source` | Verplicht; `feed.source` volgens `urn:nld:oin:<20 cijfers>:systeem:<naam>` |
| `postgres.*` | Een eigen CNPG-`Cluster` (1 instantie, `imageCatalogRef` naar `postgres.imageCatalog`); V15 vraagt PostgreSQL 17 of hoger |
| `kek.huidigeVersie`, `kek.versies` | De huidige KEK-versie en alle versies die de NMC moet kunnen lezen. Bij een rotatie blijft de oude versie in `versies` (en in het Secret) staan tot er geen notificaties meer onder gewrapt zijn |
| `gateway.*` | Optioneel een eigen Envoy Gateway met een publieke hostname; zie [Publiek adres](#publiek-adres) |
| Secret `nmc-secrets` | `NOTIFY_API_KEY`, `NOTIFY_CALLBACK_BEARER_TOKEN`, `HASH_PEPPER`, `NMC_KEK_VERSIE_<n>` per versie, `NMC_WEBHOOK_JWT_PRIVATE_KEY` |

De overige configuratie en wat elke env-var doet, staat in `docs/zad-deploy.md`. Eén replica: Flyway
migreert bij het starten.

## Op een gedeeld Fundament-cluster

Een namespace `X` van een project `P` heet in Kubernetes **`tnt-P--X`**. Maak de namespaces met
`functl namespace create --project=<PROJECT_ID> <X> --org=<ORG_ID>`, de Secrets zoals bij
[Lokaal](#1-geheimen), en installeer met een eigen values-bestand naast `values-lokaal.yaml`.

### Toegang

`functl` met een API-key uit de console, in een eigen configmap, zodat een lokale sandbox-login
blijft werken. Gebruik het binaire `functl` (de kubeconfig roept het aan), niet `just functl`.

```bash
curl -fsSL https://github.com/fundament-oss/fundament/releases/download/functl-latest/functl_linux_amd64.tar.gz \
  | tar -xzf - -C ~/.local/bin functl
export FUNCTL_CONFIG_DIR=$HOME/.config/fundament-poc
functl auth login                                   # API-key uit de console
functl org list; functl cluster list --org=<ORG_ID>
functl cluster kubeconfig <CLUSTER_ID> --org=<ORG_ID> > kubeconfig
export KUBECONFIG=$PWD/kubeconfig
```

Het exec-blok in die kubeconfig roept `functl cluster token` aan. Zet daar `FUNCTL_CONFIG_DIR` in
(`env:`) en het volledige pad naar `functl`, anders gebruikt `kubectl` de lokale login.

### Wat het fieldlab-cluster bood

- **CloudNativePG** van Haven+ in plaats van de plug-in, met de catalogus `postgresql-standard-trixie`
  (PG 15 tot en met 18): zet `postgres.imageCatalog` daarop.
- **cert-manager** van Haven+, **opslag** `ceph-incluster` (default storageClass).
- **Kyverno** dwingt het restricted-profiel af (non-root, geen privilege escalation, seccomp, alleen
  veilige volumetypes). De chart voldoet.
- Geen ResourceQuota, LimitRange of NetworkPolicies in de namespaces van het project.

### Publiek adres

Met `gateway.enabled` maakt de chart een eigen Envoy Gateway (`className: eg`): een Let's
Encrypt-certificaat via HTTP-01, een `HTTPRoute` voor `gateway.paths` en een `DNSEndpoint` voor
external-dns. Standaard gaan alleen `/q/openapi` en `/q/swagger-ui` naar buiten: de NMC heeft nog geen
authenticatie, dus de API blijft dicht. Het publieke IP kent de Gateway pas na het aanmaken, dus dat
gaat in twee stappen: installeren, `status.addresses` van de Gateway in `gateway.address` zetten, nog
een `helm upgrade`.

## Een nieuw image en Flyway

Wijzigt een nieuw image een migratie die al is uitgevoerd, dan start het niet: `Migration checksum
mismatch for migration version …`, terwijl de oude pod blijft draaien. Dat gebeurt bij een `pr-<n>`
image waarvan de base nog migraties aanpast. Zolang er alleen testgegevens in staan: database opnieuw
aanmaken, niet `flyway repair` (het schema verschilt dan echt).

```bash
kubectl -n <namespace> delete cluster nmc-db
helm -n <namespace> upgrade nmc chart/nmc -f <values> --set image.digest=sha256:<digest>
kubectl -n <namespace> rollout restart deploy/nmc
```

## Bekende beperkingen

- De webhook naar een dienstverlener en een `callbackUrl` naar een adres binnen het cluster gaan niet:
  `WebhookUrlValidator` weigert `*.svc` en namen zonder punt. Daarvoor is een hostname via de Gateway
  nodig.
- Geen NetworkPolicies of PodDisruptionBudget in de chart.
