-- V18: per Dienstverlener hoort bij een referentieId ten hoogste één notificatie. Rijen zonder
-- referentie botsen niet: NULL is in een unieke index nooit gelijk aan NULL. CONCURRENTLY, omdat de
-- tabel gevuld is; daarom zonder transactie (zie V18__referentie_id_index.sql.conf) en met SET in
-- plaats van SET LOCAL voor de timeouts van de databaserol.

SET statement_timeout = 0;
SET transaction_timeout = 0;

CREATE UNIQUE INDEX CONCURRENTLY notificatie_referentie_idx
    ON notificatie (dv_id, referentie_id);
