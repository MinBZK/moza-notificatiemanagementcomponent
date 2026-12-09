-- V19: twee herstellingen bij de referentieId uit V17 en V18.

-- V18 zette de timeouts van de sessie uit voor het bouwen van de index en zette ze niet terug. Flyway
-- draait V18 en V19 op dezelfde verbinding, en die gaat daarna terug in de pool van de applicatie. RESET
-- herstelt de waarde van de databaserol uit V15.
RESET statement_timeout;
RESET transaction_timeout;

-- Elk event van een notificatie met een referentieId draagt die referentie, wie het ook schrijft. Een pod
-- met de code van vóór V17 kent de kolom niet en laat hem leeg; zonder deze trigger houdt zo'n event
-- voorgoed het interne id als subject van het CloudEvent.
CREATE FUNCTION event_vul_referentie_id() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.referentie_id IS NULL THEN
        SELECT n.referentie_id INTO NEW.referentie_id FROM notificatie n WHERE n.id = NEW.notificatie_id;
    END IF;

    RETURN NEW;
END
$$;

CREATE TRIGGER event_referentie_id
    BEFORE INSERT ON event
    FOR EACH ROW
EXECUTE FUNCTION event_vul_referentie_id();
