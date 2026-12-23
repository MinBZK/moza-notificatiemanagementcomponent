package nl.rijksoverheid.moz.nmc.service.verzending;

import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.notificatie;
import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.overgangen;
import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.poging;
import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.taken;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLJwtFactory;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.GetMessageDataApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetOneMessageResponse;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.domain.Taak_;
import nl.rijksoverheid.moz.nmc.job.TaakRonde;
import nl.rijksoverheid.moz.nmc.job.TaakWorker;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptVerwerker;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.NotifyNLFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import nl.rijksoverheid.moz.nmc.testhelper.VerstelbareClock;
import nl.rijksoverheid.moz.nmc.testhelper.VerzendpauzeFixtures;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// %test: 20 tokens per minuut, waarvan 5 voor de navraag.
@QuarkusTest
class NotifyNLNavraagTaakHandlerTest {

    // De klok staat stil, zodat de test exacte tijdstippen kan verwachten.
    private final VerstelbareClock clock = VerstelbareClock.opNu();

    @InjectMock
    @RestClient
    GetMessageDataApi getMessageDataApi;

    @InjectMock
    NotifyNLJwtFactory notifyNLJwtFactory;

    @Inject
    MeterRegistry meterRegistry;

    @Inject
    TaakWorker taakWorker;

    @Inject
    ReceiptVerwerker receiptVerwerker;

    @Inject
    Overgangsfunctie overgangsfunctie;

    @Inject
    PogingRepository pogingRepository;

    @Inject
    TaakRepository taakRepository;

    @BeforeEach
    void setUp() {
        QuarkusMock.installMockForType(clock, Clock.class);
        TestDatabase.leeg();
        NotifyNLFixtures.stubJwt(notifyNLJwtFactory);
    }

    @Test
    void navraag_delivered_brengtDeNotificatieNaarBezorgdEnPlantDeVaststeltaak() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        OffsetDateTime afgeleverd = clock.nu().minusHours(1).truncatedTo(ChronoUnit.MICROS);
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom()
                        .item(new GetOneMessageResponse().status("delivered").completedAt(afgeleverd.toString())));

        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN));

        assertEquals(
                NotificatieStatus.BEZORGD,
                notificatie(verzonden.notificatieId()).getStatus());
        assertEquals(PogingStatus.BEZORGD, poging(verzonden.pogingId()).getStatus());
        List<Taak> taken = taken();
        assertEquals(1, taken.size(), "de navraag is af, de vaststeltaak staat");
        assertEquals(TaakSoort.BEZORGING_VASTSTELLEN, taken.getFirst().getTaakSoort());
        assertEquals(
                afgeleverd.plusDays(8).toInstant(),
                taken.getFirst().getDue().toInstant(),
                "vaststellingstermijn plus callback-venster na het tijdstip uit NotifyNL");
    }

    @Test
    void navraag_404_leidtTotBezorgstatusOnbekend_enEenLateReceiptCorrigeertDie() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(404)
                                .entity(NotifyNLFixtures.VERZENDING_ONBEKEND)
                                .build())));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(
                NotificatieStatus.BEZORGSTATUS_ONBEKEND,
                notificatie(verzonden.notificatieId()).getStatus());
        assertEquals(PogingStatus.ONBEKEND, poging(verzonden.pogingId()).getStatus());
        assertTrue(taken().isEmpty());

        receiptVerwerker.verwerk(verzonden.notifyId(), verzonden.pogingId().toString(), "delivered", clock.nu());

        assertEquals(
                NotificatieStatus.BEZORGD,
                notificatie(verzonden.notificatieId()).getStatus());
        assertEquals(
                List.of(
                        NotificatieStatus.AANGENOMEN,
                        NotificatieStatus.IN_VERZENDING,
                        NotificatieStatus.VERZONDEN,
                        NotificatieStatus.BEZORGSTATUS_ONBEKEND,
                        NotificatieStatus.BEZORGD),
                overgangen(verzonden.notificatieId()));
    }

    // Valt de route naar NotifyNL weg, dan mag dat geen notificatie op een eindstatus zetten.
    @Test
    void navraag_404VanEenGateway_steltUitEnLaatDeNotificatieStaan() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(404)
                                .entity("<html>not found</html>")
                                .build())));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(
                NotificatieStatus.VERZONDEN,
                notificatie(verzonden.notificatieId()).getStatus());
        assertEquals(PogingStatus.VERZONDEN, poging(verzonden.pogingId()).getStatus());
        Taak navraag = taken().getFirst();
        assertEquals(TaakSoort.RECONCILIEREN, navraag.getTaakSoort());
        assertEquals(0, navraag.getPogingen());
        assertEquals(clock.nu().plusMinutes(5).toInstant(), navraag.getDue().toInstant());
    }

    @Test
    void navraag_tussenstatus_plantDeVolgendeNavraag() {
        OffsetDateTime verzondenOp = clock.nu().minusHours(2).truncatedTo(ChronoUnit.MICROS);
        Verzonden verzonden = verzonden(verzondenOp);
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse().status("sending")));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        Taak navraag = taken().getFirst();
        assertEquals(TaakSoort.RECONCILIEREN, navraag.getTaakSoort());
        assertEquals(verzondenOp.plusHours(6).toInstant(), navraag.getDue().toInstant());
        assertEquals(0, navraag.getPogingen());
        assertEquals(
                NotificatieStatus.VERZONDEN,
                notificatie(verzonden.notificatieId()).getStatus());
    }

    // Met de callback bij NotifyNL uitgeschakeld eindigt de notificatie toch in een eindstatus.
    @Test
    void navraag_tussenstatusNaDeBewaartermijn_leidtTotBezorgstatusOnbekend() {
        Verzonden verzonden = verzonden(clock.nu().minusDays(8));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse().status("pending")));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(
                NotificatieStatus.BEZORGSTATUS_ONBEKEND,
                notificatie(verzonden.notificatieId()).getStatus());
        assertTrue(taken().isEmpty());
    }

    @Test
    void navraag_storingBijNotifyNL_steltUitZonderPoging() {
        double geteld = systeemfouten();
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom()
                        .failure(
                                new WebApplicationException(Response.status(503).build())));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        Taak navraag = taken().getFirst();
        assertEquals(0, navraag.getPogingen());
        assertEquals(geteld + 1, systeemfouten());
        assertEquals(clock.nu().plusMinutes(5).toInstant(), navraag.getDue().toInstant());
        assertEquals(
                NotificatieStatus.VERZONDEN,
                notificatie(verzonden.notificatieId()).getStatus());
    }

    @Test
    void navraag_apiKeyOnbruikbaar_teltAlsSysteemfoutZonderPoging() {
        double geteld = systeemfouten();
        verzonden(clock.nu().minusHours(2));
        when(notifyNLJwtFactory.authorizationHeader(any())).thenThrow(new IllegalArgumentException("geen geldige key"));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(0, taken().getFirst().getPogingen());
        assertEquals(geteld + 1, systeemfouten());
    }

    // NotifyNL antwoordde: een antwoord zonder status zegt niets over de aansluiting.
    @Test
    void navraag_antwoordZonderStatus_steltUitZonderSysteemfout() {
        double geteld = systeemfouten();
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse()));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(0, taken().getFirst().getPogingen());
        assertEquals(geteld, systeemfouten());
    }

    // Opvragen kan werken terwijl NotifyNL het versturen weigert; alleen versturen herstelt de teller.
    @Test
    void navraag_geslaagd_laatDeSysteemfoutenStaan() {
        VerzendpauzeFixtures.zet(2, null);
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse().status("sending")));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(2, VerzendpauzeFixtures.systeemfouten());
    }

    // Een navraag die blijft mislukken (hier een ingetrokken key) houdt ook op bij de bewaartermijn.
    @Test
    void navraag_storingNaDeBewaartermijn_leidtTotBezorgstatusOnbekend() {
        Verzonden verzonden = verzonden(clock.nu().minusDays(8));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom()
                        .failure(
                                new WebApplicationException(Response.status(403).build())));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(
                NotificatieStatus.BEZORGSTATUS_ONBEKEND,
                notificatie(verzonden.notificatieId()).getStatus());
        assertTrue(taken().isEmpty());
    }

    @Test
    void navraag_pogingMetUitkomst_rondtAfZonderOpvraag() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        QuarkusTransaction.requiringNew()
                .run(() -> pogingRepository
                        .findById(verzonden.pogingId())
                        .verwerkReceipt(PogingStatus.BEZORGD, clock.nu()));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        verify(getMessageDataApi, never()).getMessageData(any());
        assertTrue(taken().isEmpty());
    }

    // Een navraagtaak zonder poging-id, bijvoorbeeld een met de hand of door een oudere versie aangemaakte.
    @Test
    void navraag_taakZonderPogingId_rondtAfZonderOpvraag() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        vervangNavraagtaak(verzonden.notificatieId(), Map.of());

        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN));

        verify(getMessageDataApi, never()).getMessageData(any());
        assertTrue(taken().isEmpty());
        assertEquals(PogingStatus.VERZONDEN, poging(verzonden.pogingId()).getStatus());
        assertEquals(
                NotificatieStatus.VERZONDEN,
                notificatie(verzonden.notificatieId()).getStatus());
    }

    @Test
    void navraag_pogingBestaatNiet_rondtAfZonderOpvraag() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        vervangNavraagtaak(
                verzonden.notificatieId(),
                Map.of(VerzendTaakHandler.PAYLOAD_POGING_ID, UUID.randomUUID().toString()));

        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN));

        verify(getMessageDataApi, never()).getMessageData(any());
        assertTrue(taken().isEmpty());
        assertEquals(
                NotificatieStatus.VERZONDEN,
                notificatie(verzonden.notificatieId()).getStatus());
    }

    // De notificatie kwam al verder, bijvoorbeeld door een late bezorging van een eerdere poging; alleen de
    // lopende poging gaat naar onbekend.
    @Test
    void navraag_404OpEenAlBezorgdeNotificatie_zetAlleenDePogingOpOnbekend() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        QuarkusTransaction.requiringNew()
                .run(() -> overgangsfunctie.voerUit(verzonden.notificatieId(), NotificatieStatus.BEZORGD, null));
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(404)
                                .entity(NotifyNLFixtures.VERZENDING_ONBEKEND)
                                .build())));

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(PogingStatus.ONBEKEND, poging(verzonden.pogingId()).getStatus());
        assertEquals(
                NotificatieStatus.BEZORGD,
                notificatie(verzonden.notificatieId()).getStatus());
        assertEquals(
                List.of(
                        NotificatieStatus.AANGENOMEN,
                        NotificatieStatus.IN_VERZENDING,
                        NotificatieStatus.VERZONDEN,
                        NotificatieStatus.BEZORGD),
                overgangen(verzonden.notificatieId()));
        assertTrue(taken().isEmpty());
    }

    @Test
    void receipt_rondtDeOpenNavraagAf() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));

        receiptVerwerker.verwerk(
                verzonden.notifyId(), verzonden.pogingId().toString(), "permanent-failure", clock.nu());

        assertTrue(taken().isEmpty());
        assertEquals(
                NotificatieStatus.NIET_BEZORGBAAR,
                notificatie(verzonden.notificatieId()).getStatus());
    }

    // %test: 20 tokens, 10 gereserveerd voor het verzenden; de navraag krijgt haar 5 plus de gedeelde 5.
    @Test
    void navraag_laatDeReserveringVanHetVerzendenStaan() {
        for (int i = 0; i < 12; i++) {
            verzonden(clock.nu().minusHours(2));
        }

        when(getMessageDataApi.getMessageData(any()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse().status("sending")));

        assertEquals(10, TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN));
        assertEquals(0, TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN), "de ruimte voor dit tijdvak is op");
    }

    // Een andere worker claimt de navraagtaak terwijl de opvraag bij NotifyNL loopt. De uitkomst is dan
    // aan die worker: deze legt niets vast.
    @Test
    void navraag_claimVerlorenTijdensDeOpvraag_verwerktDeUitkomstNiet() {
        Verzonden verzonden = verzonden(clock.nu().minusHours(2));
        UUID taakId = taken().getFirst().getId();
        when(getMessageDataApi.getMessageData(verzonden.notifyId().toString())).thenAnswer(aanroep -> {
            QuarkusTransaction.requiringNew()
                    .run(() -> TaakFixtures.claimDoorAndereWorker(
                            taakRepository.getEntityManager(), TaakSoort.RECONCILIEREN, taakId));

            return Uni.createFrom()
                    .item(new GetOneMessageResponse()
                            .status("delivered")
                            .completedAt(clock.nu().minusHours(1).toString()));
        });

        TaakRonde.draai(taakWorker, TaakSoort.RECONCILIEREN);

        assertEquals(
                NotificatieStatus.VERZONDEN,
                notificatie(verzonden.notificatieId()).getStatus());
        assertEquals(PogingStatus.VERZONDEN, poging(verzonden.pogingId()).getStatus());
        assertEquals(
                List.of(TaakSoort.RECONCILIEREN),
                taken().stream().map(Taak::getTaakSoort).toList(),
                "de navraagtaak blijft staan en er komt geen vaststeltaak");
    }

    private double systeemfouten() {
        return meterRegistry.get("nmc.notify.systeemfouten").counter().count();
    }

    private record Verzonden(UUID notificatieId, UUID pogingId, UUID notifyId) {}

    // Een verzonden notificatie met een lopende poging en een navraagtaak die aan de beurt is.
    private Verzonden verzonden(OffsetDateTime verzondenOp) {
        UUID notifyId = UUID.randomUUID();

        return QuarkusTransaction.requiringNew().call(() -> {
            Notificatie notificatie = new Notificatie(NotificatieFixtures.DV_ID, clock.nu());
            overgangsfunctie.neemAan(notificatie);
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.IN_VERZENDING, null);
            Poging poging = new Poging(notificatie.getId(), 1);
            pogingRepository.persist(poging);
            poging.markeerVerzonden(notifyId, verzondenOp.truncatedTo(ChronoUnit.MICROS));
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERZONDEN, null);
            taakRepository.persist(new Taak(
                    TaakSoort.RECONCILIEREN,
                    NotificatieFixtures.DV_ID,
                    notificatie.getId(),
                    clock.nu().minus(Duration.ofSeconds(1)),
                    null,
                    Map.of(VerzendTaakHandler.PAYLOAD_POGING_ID, poging.getId().toString())));

            return new Verzonden(notificatie.getId(), poging.getId(), notifyId);
        });
    }

    private void vervangNavraagtaak(UUID notificatieId, Map<String, String> payload) {
        QuarkusTransaction.requiringNew().run(() -> {
            taakRepository.delete(
                    Taak_.TAAK_SOORT + " = ?1 AND " + Taak_.NOTIFICATIE_ID + " = ?2",
                    TaakSoort.RECONCILIEREN,
                    notificatieId);
            taakRepository.persist(new Taak(
                    TaakSoort.RECONCILIEREN,
                    NotificatieFixtures.DV_ID,
                    notificatieId,
                    clock.nu().minus(Duration.ofSeconds(1)),
                    null,
                    payload));
        });
    }
}
