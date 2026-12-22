package nl.rijksoverheid.moz.nmc.service.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

// De opslag met een database staat in ReceiptReferentieTest; hier de notificatie die tussen het vinden
// van de poging en het lezen van de notificatie is verwijderd, en de ontvanger die de opslag teruggeeft.
@Tag("unit")
class ReceiptOpslagTest {

    private final PogingRepository pogingRepository = mock(PogingRepository.class);
    private final NotificatieRepository notificatieRepository = mock(NotificatieRepository.class);
    private final TaakRepository taakRepository = mock(TaakRepository.class);
    private final Sleutelbeheer sleutelbeheer = mock(Sleutelbeheer.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ReceiptOpslag receiptOpslag = new ReceiptOpslag(
            pogingRepository,
            notificatieRepository,
            taakRepository,
            sleutelbeheer,
            meterRegistry,
            Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneOffset.UTC));

    @Test
    void slaOp_notificatieIntussenVerwijderd_slaatNietsOpEnTeltDeReceiptAlsAfgewezen() {
        UUID notifyId = UUID.randomUUID();
        Poging poging = new Poging(UUID.randomUUID(), 1);
        when(pogingRepository.zoekVoorReceipt(notifyId, null)).thenReturn(Optional.of(poging));
        when(notificatieRepository.findById(poging.getNotificatieId())).thenReturn(null);

        assertEquals(
                new ReceiptOpslag.Resultaat(ReceiptOpslag.Uitkomst.GEEN_POGING, null),
                receiptOpslag.slaOp(notifyId, null, "delivered", null));

        assertEquals(1.0, meterRegistry.counter("nmc.receipts.afgewezen").count());
        verifyNoInteractions(taakRepository, sleutelbeheer);
    }

    @Test
    void slaOp_nieuweReceipt_geeftDeOntsleuteldeOntvangerTerug() {
        UUID notifyId = UUID.randomUUID();
        Notificatie notificatie = notificatieMetPoging(notifyId);
        Ontvanger ontvanger = new Ontvanger(Ontvanger.Soort.KVK, "12345678");
        when(sleutelbeheer.ontsleutelOntvanger(eq(notificatie.getId()), any())).thenReturn(ontvanger);
        when(taakRepository.planReceipt(any(), any(), any(), any())).thenReturn(true);

        assertEquals(
                new ReceiptOpslag.Resultaat(ReceiptOpslag.Uitkomst.OPGESLAGEN, ontvanger),
                receiptOpslag.slaOp(notifyId, null, "delivered", null));
    }

    @Test
    void slaOp_herhaaldeReceipt_geeftDeOntvangerOokTerug() {
        UUID notifyId = UUID.randomUUID();
        Notificatie notificatie = notificatieMetPoging(notifyId);
        Ontvanger ontvanger = Ontvanger.email("ontvanger@example.nl");
        when(sleutelbeheer.ontsleutelOntvanger(eq(notificatie.getId()), any())).thenReturn(ontvanger);
        when(taakRepository.planReceipt(any(), any(), any(), any())).thenReturn(false);

        assertEquals(
                new ReceiptOpslag.Resultaat(ReceiptOpslag.Uitkomst.HERHALING, ontvanger),
                receiptOpslag.slaOp(notifyId, null, "delivered", null));
    }

    // Een ontbrekende KEK mag de receipt niet kosten: NotifyNL herhaalt hem maar een beperkt aantal keer.
    @Test
    void slaOp_ontvangerNietTeOntsleutelen_slaatDeReceiptOpZonderOntvanger() {
        UUID notifyId = UUID.randomUUID();
        Notificatie notificatie = notificatieMetPoging(notifyId);
        when(sleutelbeheer.ontsleutelOntvanger(eq(notificatie.getId()), any()))
                .thenThrow(new KekOntbreektException("KEK-versie 1 is niet geconfigureerd"));
        when(taakRepository.planReceipt(any(), any(), any(), any())).thenReturn(true);

        ReceiptOpslag.Resultaat resultaat = receiptOpslag.slaOp(notifyId, null, "delivered", null);

        assertEquals(ReceiptOpslag.Uitkomst.OPGESLAGEN, resultaat.uitkomst());
        assertNull(resultaat.ontvanger());
    }

    private Notificatie notificatieMetPoging(UUID notifyId) {
        Notificatie notificatie =
                new Notificatie(NotificatieFixtures.DV_ID, OffsetDateTime.parse("2026-01-15T09:00:00Z"));
        // Een poging krijgt haar id pas bij de persist.
        Poging poging = mock(Poging.class);
        when(poging.getId()).thenReturn(UUID.randomUUID());
        when(poging.getNotificatieId()).thenReturn(notificatie.getId());
        when(pogingRepository.zoekVoorReceipt(notifyId, null)).thenReturn(Optional.of(poging));
        when(notificatieRepository.findById(notificatie.getId())).thenReturn(notificatie);

        return notificatie;
    }
}
