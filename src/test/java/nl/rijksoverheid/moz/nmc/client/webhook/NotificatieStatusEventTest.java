package nl.rijksoverheid.moz.nmc.client.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.OffsetDateTime;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Event;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class NotificatieStatusEventTest {

    private static final String SOURCE = "urn:nld:oin:00000001823288444000:systeem:nmc";
    private static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID NOTIFICATIE_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID REFERENTIE_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @Test
    void of_eventMetReferentieId_heeftDeReferentieAlsSubject() {
        assertEquals(REFERENTIE_ID.toString(), cloudEvent(REFERENTIE_ID).subject());
    }

    // Een notificatie van vóór de referentieId is bij de Dienstverlener bekend onder het notificatie-id.
    @Test
    void of_eventZonderReferentieId_houdtHetNotificatieIdAlsSubject() {
        assertEquals(NOTIFICATIE_ID.toString(), cloudEvent(null).subject());
    }

    private static NotificatieStatusEvent cloudEvent(UUID referentieId) {
        Event event = new Event(
                DV_ID,
                NOTIFICATIE_ID,
                referentieId,
                0,
                null,
                NotificatieStatus.AANGENOMEN,
                null,
                OffsetDateTime.parse("2030-01-01T10:00:00Z"));

        return NotificatieStatusEvent.of(event, SOURCE);
    }
}
