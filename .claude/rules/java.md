---
paths:
  - "src/**/*.java"
---

# Java-code

De formatter regelt inspringing, regellengte, witruimte en de volgorde van imports. De regels
hieronder kan hij niet afdwingen.

## Codestijl

- **Packages zijn technisch ingedeeld**: `controller/`, `service/`, `domain/`, `repository/`,
  `client/<systeem>/`, `job/`, `helper/`, `validation/`, `config/` (`@ConfigMapping`-interfaces).
  Uitzondering: `notifynlcallback/` en `chscallback/` hebben een eigen `controller/` en
  `filter/`, omdat ze uit een eigen contract komen. Hun filters erven van `BearerTokenFilter` in
  `controller/`. Direct in `client/` staat wat alle clients delen: `ClientCredentialsProvider`.
- **`service/` is per domein onderverdeeld**: `aanname/`, `contactherstel/`, `feed/`, `onderhoud/`,
  `receipt/`, `sleutel/`, `taak/`, `toegang/`, `verzending/` en `webhook/`, elk met de eigen exceptions. Direct in
  `service/` staat wat meerdere domeinen delen en zelf van geen domein afhangt:
  `Overgangsfunctie`, `Opruimtermijnen`, `Verzendbeleid`, `DvProvider`, `BerichtType` en `Regie`. `taak/`,
  `sleutel/` en `feed/` hangen van geen ander domein af; de handlers staan bij hun domein en
  importeren `taak/`. Een methode of veld dat een ander domein niet nodig heeft, blijft
  package-private.
- **Constructor-injectie, geen field-injectie.** Dit wijkt bewust af van andere repo's.
- **Repositories implementeren `PanacheRepositoryBase<T, Id>`**, niet `PanacheRepository<T>`:
  die legt het id-type vast op `Long`, en methodes als `deleteById` gaan dan stil verkeerd.
- **Foutafhandeling**: adapters vertalen een `WebApplicationException` naar een eigen exception,
  services gooien domeinexceptions, en alleen controllers en filters bouwen een HTTP-antwoord via
  `Problems`. Er is geen globale exception mapper: wat een controller niet afvangt, wordt een 500.
- **SQL-keywords in hoofdletters**, in native SQL, HQL, Panache-fragmenten, migraties en tests:
  `SELECT ... FROM Taak WHERE ... IS NULL`, ook `COUNT`. In HQL blijft `excluded` klein, want
  Hibernate leest het als alias. Namen van tabellen, kolommen, entiteiten en PostgreSQL-functies
  houden hun eigen schrijfwijze.
- **Witregels rond `if`-blokken met accolades**: een lege regel ervóór (behalve als het het
  eerste statement is), een erna, en een vóór een afsluitende `return`. Een eenregelige guard
  clause staat juist tegen de regel erboven. Pas het toe op code die je schrijft of wijzigt.

## Javadoc en commentaar

De algemene regels voor commentaar staan in `AGENTS.md`.

- **De javadoc van een klasse die een mechanisme uitvoert, mag langer zijn.** Hij beschrijft hoe
  dat werkt (stappen, grenzen, foutafhandeling), omdat `docs/architectuur.md` daarvoor naar die
  javadoc verwijst. Kort hem niet in zonder de details elders onder te brengen.
- **Eén declaratie, één soort commentaar.** Staat er javadoc boven een klasse, record of methode,
  dan hoort alles daarover in die javadoc, niet in een `//`-regel eronder. Inline commentaar is
  voor regels binnen een methode en voor velden.
- **Javadoc is volledig of laat de tags weg**: met `@param` beschrijf je elke parameter (bij een
  record elke component). `@throws` staat op de methode die de exception zelf gooit, niet op een
  interfacemethode waarvan de implementaties hem alleen doorlaten. De eerste zin van de javadoc
  op een klasse zegt wat de klasse ís en noemt haar bij naam of rol.
