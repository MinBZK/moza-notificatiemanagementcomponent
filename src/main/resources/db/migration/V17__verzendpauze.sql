-- V17: de pauze op de aanroepen van NotifyNL. Eén rij per Notify-service, los van verzendbudget: die rij
-- vervalt met haar tijdvak van een minuut en kan een pauze dus niet dragen.

CREATE TABLE verzendpauze (
    notify_service varchar(64) PRIMARY KEY,
    systeemfouten integer NOT NULL DEFAULT 0 CHECK (systeemfouten >= 0),
    gepauzeerd_tot timestamp(6) with time zone
);

-- Het NMC heeft één geconfigureerde Notify-service. De rij staat er vast, zodat een claim haar altijd kan
-- vergrendelen.
INSERT INTO verzendpauze (notify_service) VALUES ('standaard');
