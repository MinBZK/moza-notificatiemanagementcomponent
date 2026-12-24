package nl.rijksoverheid.moz.nmc.notifynlcallback.controller;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLJwtFactory;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailResponse;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.api.ProfielApi;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.model.ContactgegevenResponse;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.model.PartijResponse;
import nl.rijksoverheid.moz.nmc.config.LogboekInstelling;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.job.TaakRonde;
import nl.rijksoverheid.moz.nmc.job.TaakWorker;
import nl.rijksoverheid.moz.nmc.repository.EventRepository;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptOpslag;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptVerwerker;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.NotifyNLFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

@QuarkusTest
class NotifyNLCallbackControllerTest {

    // Een vast tijdstip in het verleden: moet herkenbaar verschillen van het moment waarop de test
    // de callback verwerkt, anders bewijst de assertie op het receipttijdstip niets.
    // Rond het moment van verzenden: een tijdstip van vóór het verzenden wordt het moment van ontvangst.
    private static final OffsetDateTime CREATED_AT =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
    private static final OffsetDateTime SENT_AT = CREATED_AT.plusSeconds(1);
    private static final OffsetDateTime COMPLETED_AT = CREATED_AT.plusSeconds(2);

    // Moet overeenkomen met %test.notify.callback.bearer-token in application.properties
    private static final String CALLBACK_BEARER_TOKEN = "test-callback-token-niet-voor-productie";

    private static final String AANVRAAG = """
            {
              "identificatieType": "KVK",
              "identificatieNummer": "12345678",
              "dienst": "Parkeervergunning",
              "berichtType": "Stuurgroep Agenda"
            }
            """;

    @InjectMock
    @RestClient
    ProfielApi profielApi;

    @InjectMock
    @RestClient
    SendAMessageApi sendAMessageApi;

    @InjectMock
    NotifyNLJwtFactory notifyNLJwtFactory;

    @Inject
    TaakWorker taakWorker;

    @Inject
    TaakRepository taakRepository;

    @Inject
    MeterRegistry meterRegistry;

    @InjectSpy
    ReceiptVerwerker receiptVerwerker;

    @Inject
    NotificatieRepository notificatieRepository;

    @Inject
    PogingRepository pogingRepository;

    @Inject
    EventRepository eventRepository;

    @InjectSpy
    LogboekContext logboekContext;

    @InjectSpy
    ReceiptOpslag receiptOpslag;

    @InjectSpy
    Sleutelbeheer sleutelbeheer;

    @Inject
    HashHelper hashHelper;

    /** Het logboek staat in dit testprofiel uit; de tests op de betrokkene hebben het aan nodig. */
    @InjectMock
    LogboekInstelling logboekInstelling;

    @BeforeEach
    void setUp() {
        TestDatabase.leeg();

        NotifyNLFixtures.stubJwt(notifyNLJwtFactory);
        Mockito.when(logboekInstelling.aan()).thenReturn(true);
        Mockito.when(profielApi.apiProfielserviceV1PartijPost(any())).thenReturn(partijMetEmail("test@example.nl"));
    }

    @Test
    void verwerkAfleverstatus_gelukt_retourneert204EnZetDeNotificatieOpBezorgd() {
        UUID notifyNlId = verstuurNotificatie();

        stuurDeliveryReceipt(deliveryReceipt(notifyNlId, "delivered"));

        assertEquals(NotificatieStatus.BEZORGD, status(notifyNlId));
    }

    // Dezelfde betrokkene als bij de aanname, zodat beide logregels op het identificerend nummer te vinden zijn.
    @Test
    void verwerkAfleverstatus_centraleRegie_zetHetGehashteNummerAlsBetrokkene() {
        UUID notifyNlId = verstuurNotificatie();
        Mockito.clearInvocations(logboekContext);

        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(notifyNlId, "delivered"));

        assertEquals(hashHelper.hashIdentifier("12345678"), laatsteBetrokkeneId());
        assertEquals("KVK", laatsteBetrokkeneType());
    }

    // Het adres uit de aanvraag telt, niet het adres zoals NotifyNL het in de receipt teruggeeft.
    @Test
    void verwerkAfleverstatus_decentraleRegie_zetHetGehashteAdresUitDeAanvraagAlsBetrokkene() {
        UUID notifyNlId = verstuurDecentraleNotificatie("Ontvanger@example.nl");
        Mockito.clearInvocations(logboekContext);

        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(notifyNlId, "delivered"));

        assertEquals(hashHelper.hashIdentifier("Ontvanger@example.nl"), laatsteBetrokkeneId());
        assertEquals("EMAIL", laatsteBetrokkeneType());
    }

    @Test
    void verwerkAfleverstatus_sleutelGewist_zetHetGehashteAdresUitDeReceiptAlsBetrokkene() {
        UUID notifyNlId = verstuurNotificatie();
        UUID notificatieId = poging(notifyNlId).getNotificatieId();
        QuarkusTransaction.requiringNew()
                .run(() ->
                        NotificatieFixtures.wisAlleenSleutel(notificatieRepository.getEntityManager(), notificatieId));
        Mockito.clearInvocations(logboekContext);

        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(notifyNlId, "delivered"));

        assertEquals(hashHelper.hashIdentifier("test@example.nl"), laatsteBetrokkeneId());
        assertEquals("EMAIL", laatsteBetrokkeneType());
        assertEquals(1L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN), "de receipt ligt wel vast");
    }

    // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie nog niet. De receipt ligt dan vast, en
    // de herhaling van NotifyNL registreert de juiste betrokkene.
    @Test
    void verwerkAfleverstatus_kekOntbreekt_retourneert503EnDeHerhalingZetHetGehashteNummerAlsBetrokkene() {
        UUID notifyNlId = verstuurNotificatie();
        String receipt = deliveryReceipt(notifyNlId, "delivered");
        Mockito.doThrow(new KekOntbreektException("KEK-versie 2 is niet geconfigureerd"))
                .doCallRealMethod()
                .when(sleutelbeheer)
                .ontsleutelOntvanger(any(), any());
        Mockito.clearInvocations(logboekContext);

        stuurDeliveryReceiptMetFout(receipt, 503);

        assertEquals(1L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN), "de receipt ligt wel vast");
        verify(logboekContext, never()).setDataSubjectType("KVK");

        stuurDeliveryReceiptZonderVerwerking(receipt);

        assertEquals(hashHelper.hashIdentifier("12345678"), laatsteBetrokkeneId());
        assertEquals("KVK", laatsteBetrokkeneType());
        assertEquals(1L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN));
    }

    /**
     * Staat het logboek uit, dan is er geen logregel waarvoor de ontvanger ontsleuteld moet worden, en dus ook geen
     * 503 om een herhaling af te dwingen.
     */
    @Test
    void verwerkAfleverstatus_logboekUitEnKekOntbreekt_retourneert204ZonderTeOntsleutelen() {
        UUID notifyNlId = verstuurNotificatie();
        Mockito.when(logboekInstelling.aan()).thenReturn(false);
        Mockito.doThrow(new KekOntbreektException("KEK-versie 2 is niet geconfigureerd"))
                .when(sleutelbeheer)
                .ontsleutelOntvanger(any(), any());
        Mockito.clearInvocations(sleutelbeheer, logboekContext);

        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(notifyNlId, "delivered"));

        verify(sleutelbeheer, never()).ontsleutelOntvanger(any(), any());
        verify(logboekContext, never()).setDataSubjectType("KVK");
        assertEquals(1L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN), "de receipt ligt vast");
    }

    // Het adres uit de receipt staat er al vóór het opslaan, zodat ook een mislukte aanroep een betrokkene
    // in de logregel heeft.
    @Test
    void verwerkAfleverstatus_opslaanMislukt_retourneert500MetHetGehashteAdresUitDeReceiptAlsBetrokkene() {
        Mockito.doThrow(new IllegalStateException("gesimuleerde storing"))
                .when(receiptOpslag)
                .slaOp(any(), any(), any(), any(), anyBoolean());

        stuurDeliveryReceiptMetFout(deliveryReceipt(UUID.randomUUID(), "delivered"), 500);

        verify(logboekContext).setDataSubjectId(hashHelper.hashIdentifier("test@example.nl"));
        verify(logboekContext).setDataSubjectType("EMAIL");
    }

    @Test
    void verwerkAfleverstatus_onbekendeReceipt_zetHetGehashteAdresUitDeReceiptAlsBetrokkene() {
        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(UUID.randomUUID(), "delivered"));

        verify(logboekContext).setDataSubjectId(hashHelper.hashIdentifier("test@example.nl"));
        verify(logboekContext, never()).setDataSubjectId("test@example.nl");
        verify(logboekContext).setDataSubjectType("EMAIL");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"to\": \"  \","})
    void verwerkAfleverstatus_zonderEmailadres_zetBetrokkeneOnbekend(String veldTo) {
        stuurDeliveryReceiptZonderVerwerking("""
                {
                  %s
                  "id": "%s",
                  "status": "delivered"
                }
                """.formatted(veldTo, UUID.randomUUID()));

        verify(logboekContext).setDataSubjectId("onbekend");
        verify(logboekContext).setDataSubjectType("ONBEKEND");
    }

    // Een receipt die bij geen poging hoort krijgt 2xx, zodat NotifyNL hem niet vijf keer herhaalt, en
    // wordt geteld maar niet opgeslagen.
    @Test
    void verwerkAfleverstatus_onbekendeReceipt_retourneert204ZonderTaakEnTeltHem() {
        double voor = meterRegistry.get("nmc.receipts.afgewezen").counter().count();

        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(UUID.randomUUID(), "delivered"));

        assertEquals(
                voor + 1, meterRegistry.get("nmc.receipts.afgewezen").counter().count());
        assertEquals(0L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN));
    }

    // De receipt ligt vast voordat hij verwerkt wordt, zonder het e-mailadres uit het veld `to`.
    @Test
    void verwerkAfleverstatus_slaatDeReceiptOpZonderEmailadres() {
        UUID notifyNlId = verstuurNotificatie();

        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(notifyNlId, "delivered"));

        Taak taak = LeesHelper.enigeTaak(TaakSoort.RECEIPT_VERWERKEN);
        assertEquals("delivered", taak.getPayload().get("status"));
        assertTrue(
                taak.getPayload().values().stream().noneMatch(waarde -> waarde.contains("@")),
                "het e-mailadres staat niet in de payload: " + taak.getPayload());
        assertEquals(NotificatieStatus.VERZONDEN, status(notifyNlId), "verwerking volgt pas in de taak");
    }

    // NotifyNL herhaalt een receipt bij elke niet-2xx; dezelfde receipt levert één taak op.
    @Test
    void verwerkAfleverstatus_herhaaldeReceipt_levertEenTaak() {
        UUID notifyNlId = verstuurNotificatie();
        String receipt = deliveryReceipt(notifyNlId, "delivered");

        stuurDeliveryReceiptZonderVerwerking(receipt);
        stuurDeliveryReceiptZonderVerwerking(receipt);

        assertEquals(1L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN));
    }

    // Na verwerking is de taakrij weg, dus een herhaling van NotifyNL levert een nieuwe taak op. De
    // verwerker herkent dezelfde uitkomst: geen tweede event, en dus ook niets nieuws voor de webhook.
    @Test
    void verwerkAfleverstatus_herhaaldeReceiptNaVerwerking_geeftGeenTweedeEvent() {
        UUID notifyNlId = verstuurNotificatie();
        String receipt = deliveryReceipt(notifyNlId, "delivered");
        stuurDeliveryReceipt(receipt);
        UUID notificatieId = poging(notifyNlId).getNotificatieId();
        int events = aantalEvents(notificatieId);

        stuurDeliveryReceipt(receipt);

        assertEquals(NotificatieStatus.BEZORGD, status(notifyNlId));
        assertEquals(events, aantalEvents(notificatieId), "een herhaalde receipt schrijft geen tweede event");
        assertEquals(
                0L,
                LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN),
                "de tweede receipttaak is verwerkt en opgeruimd");
    }

    // Een fout in de verwerking kost de receipt niet: de taak blijft staan en slaagt bij een volgende ronde.
    @Test
    void verwerkAfleverstatus_foutInDeVerwerking_verliestDeReceiptNiet() {
        UUID notifyNlId = verstuurNotificatie();
        stuurDeliveryReceiptZonderVerwerking(deliveryReceipt(notifyNlId, "delivered"));
        Mockito.doThrow(new IllegalStateException("gesimuleerde storing"))
                .doCallRealMethod()
                .when(receiptVerwerker)
                .verwerk(any(), any(), any(), any());

        TaakRonde.draai(taakWorker, TaakSoort.RECEIPT_VERWERKEN);
        assertEquals(NotificatieStatus.VERZONDEN, status(notifyNlId));
        Taak taak = LeesHelper.enigeTaak(TaakSoort.RECEIPT_VERWERKEN);
        QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.zetDue(
                        taakRepository.getEntityManager(),
                        TaakSoort.RECEIPT_VERWERKEN,
                        taak.getId(),
                        OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1)));

        TaakRonde.draai(taakWorker, TaakSoort.RECEIPT_VERWERKEN);

        assertEquals(NotificatieStatus.BEZORGD, status(notifyNlId));
        assertEquals(0L, LeesHelper.aantalTaken(TaakSoort.RECEIPT_VERWERKEN));
    }

    @Test
    void verwerkAfleverstatus_ongeldigBearerToken_retourneert401() {
        given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer ongeldig-token")
                .body(deliveryReceipt(UUID.randomUUID(), "delivered"))
                .when()
                .post("/api/nmc/v1/notifynl-callback")
                .then()
                .statusCode(401)
                .contentType("application/problem+json");
    }

    @Test
    void verwerkAfleverstatus_geenBearerToken_retourneert401() {
        given().contentType(ContentType.JSON)
                .body(deliveryReceipt(UUID.randomUUID(), "delivered"))
                .when()
                .post("/api/nmc/v1/notifynl-callback")
                .then()
                .statusCode(401)
                .contentType("application/problem+json");
    }

    // Een status die de NMC niet kent krijgt 204, zodat NotifyNL niet blijft herhalen, maar verandert
    // niets.
    @Test
    void verwerkAfleverstatus_onbekendeStatus_retourneert204ZonderOvergang() {
        UUID notifyNlId = verstuurNotificatie();

        stuurDeliveryReceipt(deliveryReceipt(notifyNlId, "some-unknown-status"));

        assertEquals(NotificatieStatus.VERZONDEN, status(notifyNlId));
    }

    // completed_at is het tijdstip van déze status en bepaalt de volgorde van receipts; het moment
    // van verwerken hoort er niet in.
    @Test
    void verwerkAfleverstatus_legtCompletedAtVastOpDePoging() {
        UUID notifyNlId = verstuurNotificatie();

        stuurDeliveryReceipt(deliveryReceipt(notifyNlId, "delivered"));

        Poging poging = poging(notifyNlId);
        assertEquals(PogingStatus.BEZORGD, poging.getStatus());
        assertEquals(COMPLETED_AT, poging.getReceiptTijdstip());
    }

    // Zonder completed_at geldt sent_at, en zonder die created_at: een andere volgorde zou receipts
    // verkeerd ten opzichte van elkaar ordenen.
    @Test
    void verwerkAfleverstatus_zonderCompletedAt_legtSentAtVast() {
        UUID notifyNlId = verstuurNotificatie();

        stuurDeliveryReceipt("""
                {"id": "%s", "status": "delivered", "created_at": "%s", "sent_at": "%s"}
                """.formatted(notifyNlId, CREATED_AT, SENT_AT));

        assertEquals(SENT_AT, poging(notifyNlId).getReceiptTijdstip());
    }

    @Test
    void verwerkAfleverstatus_alleenCreatedAt_legtCreatedAtVast() {
        UUID notifyNlId = verstuurNotificatie();

        stuurDeliveryReceipt("""
                {"id": "%s", "status": "delivered", "created_at": "%s"}
                """.formatted(notifyNlId, CREATED_AT));

        assertEquals(CREATED_AT, poging(notifyNlId).getReceiptTijdstip());
    }

    // De database bewaart microseconden in UTC; een tijdstip met nanoseconden en een andere offset komt
    // als hetzelfde moment op de poging.
    @Test
    void verwerkAfleverstatus_tijdstipMetNanosecondenEnOffset_legtHetzelfdeMomentVast() {
        UUID notifyNlId = verstuurNotificatie();
        OffsetDateTime completedAt = COMPLETED_AT.plusNanos(123_456_789).withOffsetSameInstant(ZoneOffset.ofHours(2));

        stuurDeliveryReceipt("""
                {"id": "%s", "status": "delivered", "completed_at": "%s"}
                """.formatted(notifyNlId, completedAt));

        assertEquals(COMPLETED_AT.plusNanos(123_456_000), poging(notifyNlId).getReceiptTijdstip());
    }

    // Geen van de tijdstipvelden is verplicht; een 400 zou de receipt na vijf herhalingen kosten.
    @Test
    void verwerkAfleverstatus_receiptZonderTijdstippen_wordtVerwerktOpDeEigenKlok() {
        UUID notifyNlId = verstuurNotificatie();
        OffsetDateTime voorCallback = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

        stuurDeliveryReceipt("""
                {"id": "%s", "status": "delivered"}
                """.formatted(notifyNlId));

        assertEquals(NotificatieStatus.BEZORGD, status(notifyNlId));
        assertFalse(poging(notifyNlId).getReceiptTijdstip().isBefore(voorCallback));
    }

    private UUID verstuurNotificatie() {
        UUID notifyNlId = UUID.randomUUID();
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id(notifyNlId.toString())));

        given().contentType(ContentType.JSON)
                .body(AANVRAAG)
                .when()
                .post("/api/nmc/v1/centraal/notificaties")
                .then()
                .statusCode(202);
        // De verzending is asynchroon: de verzendtaak zet de poging op het NotifyNL-id uit de mock.
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        return notifyNlId;
    }

    private UUID verstuurDecentraleNotificatie(String emailAdres) {
        UUID notifyNlId = UUID.randomUUID();
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id(notifyNlId.toString())));

        given().contentType(ContentType.JSON)
                .body("""
                        {
                          "emailAdres": "%s",
                          "berichtType": "Stuurgroep Agenda",
                          "berichtgegevens": { "naam": "Voorbeeld BV" }
                        }
                        """.formatted(emailAdres))
                .when()
                .post("/api/nmc/v1/decentraal/notificaties")
                .then()
                .statusCode(202);
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        return notifyNlId;
    }

    // De controller zet eerst het adres uit de receipt en daarna de ontvanger; de laatste waarde komt in
    // de logregel.
    private String laatsteBetrokkeneId() {
        ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
        verify(logboekContext, atLeastOnce()).setDataSubjectId(id.capture());

        return id.getValue();
    }

    private String laatsteBetrokkeneType() {
        ArgumentCaptor<String> type = ArgumentCaptor.forClass(String.class);
        verify(logboekContext, atLeastOnce()).setDataSubjectType(type.capture());

        return type.getValue();
    }

    // De callback slaat op; de receipttaak verwerkt.
    private void stuurDeliveryReceipt(String body) {
        stuurDeliveryReceiptZonderVerwerking(body);
        TaakRonde.draai(taakWorker, TaakSoort.RECEIPT_VERWERKEN);
    }

    private static void stuurDeliveryReceiptZonderVerwerking(String body) {
        given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + CALLBACK_BEARER_TOKEN)
                .body(body)
                .when()
                .post("/api/nmc/v1/notifynl-callback")
                .then()
                .statusCode(204);
    }

    private static void stuurDeliveryReceiptMetFout(String body, int status) {
        given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + CALLBACK_BEARER_TOKEN)
                .body(body)
                .when()
                .post("/api/nmc/v1/notifynl-callback")
                .then()
                .statusCode(status);
    }

    private Poging poging(UUID notifyNlId) {
        return LeesHelper.pogingVanNotifyId(notifyNlId);
    }

    private int aantalEvents(UUID notificatieId) {
        return QuarkusTransaction.requiringNew()
                .call(() -> eventRepository.findByNotificatie(notificatieId).size());
    }

    private NotificatieStatus status(UUID notifyNlId) {
        return QuarkusTransaction.requiringNew()
                .call(() -> notificatieRepository
                        .findById(pogingRepository
                                .findByNotifyId(notifyNlId)
                                .orElseThrow()
                                .getNotificatieId())
                        .getStatus());
    }

    private static String deliveryReceipt(UUID notifyNlId, String status) {
        return """
                {
                  "id": "%s",
                  "to": "test@example.nl",
                  "status": "%s",
                  "notification_type": "email",
                  "created_at": "%s",
                  "sent_at": "%s",
                  "completed_at": "%s"
                }
                """.formatted(notifyNlId, status, CREATED_AT, SENT_AT, COMPLETED_AT);
    }

    private static PartijResponse partijMetEmail(String email) {
        ContactgegevenResponse contactgegeven = new ContactgegevenResponse()
                .type(ContactgegevenResponse.TypeEnum.EMAIL)
                .waarde(email)
                .isDefault(true);

        return new PartijResponse().partijId(UUID.randomUUID()).contactgegevens(List.of(contactgegeven));
    }
}
