-- V17: de referentieId van de Dienstverlener, het id waaronder hij de notificatie kent. Op het event
-- staat een kopie, omdat een event langer kan bestaan dan zijn notificatie en de referentie het subject
-- van het CloudEvent is. Leeg op rijen van vóór deze migratie. De unieke index volgt in V18.

ALTER TABLE notificatie
    ADD COLUMN referentie_id uuid;

ALTER TABLE event
    ADD COLUMN referentie_id uuid;
