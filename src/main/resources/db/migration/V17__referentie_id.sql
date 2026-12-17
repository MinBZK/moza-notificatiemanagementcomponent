-- V17: de referentieId van de Dienstverlener, het id waaronder hij de notificatie kent. Op het event
-- staat een kopie, omdat een event langer kan bestaan dan zijn notificatie en de referentie het subject
-- van het CloudEvent is.

SET LOCAL statement_timeout = 0;
SET LOCAL transaction_timeout = 0;

ALTER TABLE notificatie ADD COLUMN referentie_id uuid;
ALTER TABLE event ADD COLUMN referentie_id uuid;

-- Bestaande rijen krijgen het notificatie-id: daaronder kent de Dienstverlener ze.
UPDATE notificatie SET referentie_id = id;
UPDATE event SET referentie_id = notificatie_id;

-- De update zet deferred triggercontroles klaar (zelfde versie en status, dus die slagen), en zolang die
-- openstaan weigert PostgreSQL DDL op notificatie.
SET CONSTRAINTS notificatie_overgang IMMEDIATE;

ALTER TABLE notificatie ALTER COLUMN referentie_id SET NOT NULL;
ALTER TABLE event ALTER COLUMN referentie_id SET NOT NULL;

-- Over alle Dienstverleners heen hoort bij een referentieId ten hoogste één notificatie, zodat het
-- subject van een CloudEvent in het hele NMC één notificatie aanwijst. Zonder CONCURRENTLY, omdat deze
-- migratie vóór de eerste productiedata draait.
CREATE UNIQUE INDEX notificatie_referentie_idx ON notificatie (referentie_id);
