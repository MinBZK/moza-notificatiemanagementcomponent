package nl.rijksoverheid.moz.nmc.service.verzending;

import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.notificatie;
import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.overgangen;
import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.taken;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.ConnectException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLJwtFactory;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.GetMessageDataApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetMultipleMessagesResponse;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetOneMessageResponse;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailRequest;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailResponse;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.api.ProfielApi;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.model.ContactgegevenResponse;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.model.PartijResponse;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.domain.TaakStatus;
import nl.rijksoverheid.moz.nmc.job.TaakRonde;
import nl.rijksoverheid.moz.nmc.job.TaakWorker;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameOpdracht;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameService;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptVerwerker;
import nl.rijksoverheid.moz.nmc.service.taak.TaakClaimer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakVerlorenException;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.NotifyNLFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import nl.rijksoverheid.moz.nmc.testhelper.VerstelbareClock;
import nl.rijksoverheid.moz.nmc.testhelper.VerzendpauzeFixtures;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

@QuarkusTest
class VerzendTaakHandlerTest {

    private static final String TEMPLATE_ID = BerichtType.DEMO_TEMPLATE.getTemplateId();
    private static final String EMAIL = "burger@example.nl";

    // De klok staat stil, zodat de test exacte tijdstippen kan verwachten.
    private final VerstelbareClock clock = VerstelbareClock.opNu();

    @InjectMock
    @RestClient
    ProfielApi profielApi;

    @InjectMock
    @RestClient
    SendAMessageApi sendAMessageApi;

    @InjectMock
    @RestClient
    GetMessageDataApi getMessageDataApi;

    @InjectMock
    NotifyNLJwtFactory notifyNLJwtFactory;

    @Inject
    AannameService aannameService;

    @Inject
    TaakWorker taakWorker;

    @Inject
    VerzendTaakHandler verzendTaakHandler;

    @Inject
    ReceiptVerwerker receiptVerwerker;

    @Inject
    Overgangsfunctie overgangsfunctie;

    @Inject
    PogingRepository pogingRepository;

    @Inject
    TaakRepository taakRepository;

    @Inject
    TaakClaimer taakClaimer;

    @Inject
    NotificatieRepository notificatieRepository;

    @Inject
    MeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        QuarkusMock.installMockForType(clock, Clock.class);
        TestDatabase.leeg();
        NotifyNLFixtures.stubJwt(notifyNLJwtFactory);
    }

    @Test
    void decentraal_happyFlow_verzondenMetPogingNavraagtaakEnAfgerondeVerzendtaak() {
        UUID notifyId = UUID.randomUUID();
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id(notifyId.toString())));
        UUID id = aannameService.neemAan(decentraal());

        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN));

        Notificatie notificatie = notificatie(id);
        Poging poging = poging(id);
        assertEquals(NotificatieStatus.VERZONDEN, notificatie.getStatus());
        assertEquals(2, notificatie.getVersie());
        assertEquals(PogingStatus.VERZONDEN, poging.getStatus());
        assertEquals(notifyId, poging.getNotifyId());
        assertNotNull(poging.getVerzondenOp());
        assertEquals(
                List.of(NotificatieStatus.AANGENOMEN, NotificatieStatus.IN_VERZENDING, NotificatieStatus.VERZONDEN),
                overgangen(id));

        ArgumentCaptor<SendEmailRequest> verzoek = ArgumentCaptor.forClass(SendEmailRequest.class);
        verify(sendAMessageApi).sendEmail(verzoek.capture());
        assertEquals(EMAIL, verzoek.getValue().getEmailAddress());
        assertEquals(TEMPLATE_ID, verzoek.getValue().getTemplateId());
        assertEquals(poging.getId().toString(), verzoek.getValue().getReference(), "reference is het poging-id");
        assertEquals("Voorbeeld BV", verzoek.getValue().getPersonalisation().get("naam"));

        List<Taak> taken = taken();
        assertEquals(1, taken.size(), "de verzendtaak is afgerond, de navraagtaak staat");
        assertEquals(TaakSoort.RECONCILIEREN, taken.getFirst().getTaakSoort());
        assertEquals(id, taken.getFirst().getNotificatieId());
        assertEquals(
                clock.nu().plusHours(1).toInstant(), taken.getFirst().getDue().toInstant(), "het eerste navraagmoment");
        assertEquals(
                poging.getId().toString(), taken.getFirst().getPayload().get(VerzendTaakHandler.PAYLOAD_POGING_ID));
    }

    @Test
    void centraal_happyFlow_haaltHetAdresOpInDeVerzendtaakEnBewaartHetNiet() {
        when(profielApi.apiProfielserviceV1PartijPost(any())).thenReturn(partijMetEmail(EMAIL));
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));
        UUID id = aannameService.neemAan(centraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());
        ArgumentCaptor<SendEmailRequest> verzoek = ArgumentCaptor.forClass(SendEmailRequest.class);
        verify(sendAMessageApi).sendEmail(verzoek.capture());
        assertEquals(EMAIL, verzoek.getValue().getEmailAddress());
    }

    // Een onbekende partij of een partij zonder adres is een uitkomst van de notificatie, geen fout
    // van de taak.
    @Test
    void centraal_partijNietGevonden_eindigtInNietBezorgbaarMetGeenContactgegevens() {
        when(profielApi.apiProfielserviceV1PartijPost(any()))
                .thenThrow(new WebApplicationException(
                        Response.status(Response.Status.NOT_FOUND).build()));
        UUID id = aannameService.neemAan(centraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.NIET_BEZORGBAAR, notificatie.getStatus());
        assertEquals(Reden.GEEN_CONTACTGEGEVENS, notificatie.getReden());
        assertEquals(List.of(), taken(), "de verzendtaak is afgerond, er komt geen navraag");
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    @Test
    void centraal_partijZonderEmailadres_eindigtInNietBezorgbaar() {
        when(profielApi.apiProfielserviceV1PartijPost(any()))
                .thenReturn(new PartijResponse().partijId(UUID.randomUUID()));
        UUID id = aannameService.neemAan(centraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(Reden.GEEN_CONTACTGEGEVENS, notificatie(id).getReden());
    }

    // Een storing bij de Profielservice stelt de taak uit zonder poging; de notificatie blijft op
    // in-verzending met de geplande poging, die de volgende ronde hergebruikt.
    @Test
    void centraal_profielserviceStoring_steltUitZonderPoging() {
        when(profielApi.apiProfielserviceV1PartijPost(any()))
                .thenThrow(new WebApplicationException(
                        Response.status(Response.Status.INTERNAL_SERVER_ERROR).build()));
        UUID id = aannameService.neemAan(centraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(PogingStatus.GEPLAND, poging(id).getStatus());
        Taak taak = taken().getFirst();
        assertEquals(TaakSoort.VERZENDEN, taak.getTaakSoort());
        assertEquals(TaakStatus.OPEN, taak.getStatus());
        assertEquals(0, taak.getPogingen(), "een storing bij een externe dienst kost geen poging");
        assertNull(taak.getLeaseTot());
        assertEquals(clock.nu().plusMinutes(5).toInstant(), taak.getDue().toInstant());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // Een verbindingsfout of time-out is ook een storing en geen fout in het NMC: geen poging.
    @Test
    void centraal_profielserviceNietBereikbaar_steltUitZonderPoging() {
        when(profielApi.apiProfielserviceV1PartijPost(any())).thenThrow(new ProcessingException("connection refused"));
        aannameService.neemAan(centraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak taak = taken().getFirst();
        assertEquals(TaakStatus.OPEN, taak.getStatus());
        assertEquals(0, taak.getPogingen());
    }

    // De controletaak plant een verzendtaak zonder payload; de verzendgegevens komen van de notificatie.
    @Test
    void verzendtaakZonderPayload_verstuurtMetDeGegevensVanDeNotificatie() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));
        UUID id = aannameService.neemAan(decentraal());
        UUID dvId = notificatie(id).getDvId();
        QuarkusTransaction.requiringNew().run(() -> {
            taakRepository.deleteAll();
            taakRepository.persist(new Taak(TaakSoort.VERZENDEN, dvId, id, clock.nu(), null, null));
        });

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());
        ArgumentCaptor<SendEmailRequest> verzoek = ArgumentCaptor.forClass(SendEmailRequest.class);
        verify(sendAMessageApi).sendEmail(verzoek.capture());
        assertEquals(TEMPLATE_ID, verzoek.getValue().getTemplateId());
    }

    // Een uitgeputte verzendtaak (%test: max-pogingen=2) laat open of NotifyNL de e-mail heeft. De
    // Dienstverlener krijgt een eindstatus die een late receipt nog corrigeert.
    @Test
    void uitgeputteVerzendtaak_eindigtInBezorgstatusOnbekend_enEenLateReceiptCorrigeertDie() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id("geen-uuid")));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.BEZORGSTATUS_ONBEKEND, notificatie(id).getStatus());
        assertNull(notificatie(id).getReden());
        assertEquals(
                List.of(
                        NotificatieStatus.AANGENOMEN,
                        NotificatieStatus.IN_VERZENDING,
                        NotificatieStatus.BEZORGSTATUS_ONBEKEND),
                overgangen(id));
        assertEquals(List.of(), taken(TaakSoort.VERZENDEN));

        UUID notifyId = UUID.randomUUID();
        receiptVerwerker.verwerk(notifyId, poging(id).getId().toString(), "delivered", clock.nu());

        assertEquals(NotificatieStatus.BEZORGD, notificatie(id).getStatus());
        assertEquals(notifyId, poging(id).getNotifyId());
    }

    // Een notificatie van vóór de takentabel heeft geen verzendgegevens; ze eindigt meteen, zonder
    // pogingen te verbruiken.
    @Test
    void notificatieZonderVerzendgegevens_eindigtMeteenInTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.wisTemplateId(taakRepository.getEntityManager(), id));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie.getStatus());
        assertEquals(Reden.TECHNISCH, notificatie.getReden());
        assertEquals(List.of(), taken());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // De fout ligt aan het NMC: na het herstel van de configuratie gaat dezelfde notificatie alsnog.
    @Test
    void notifyWeigertOmDeConfiguratie_steltUitZonderPoging_enVerstuurtNaHerstel() {
        VerzendpauzeFixtures.zet(2, null);
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(400)
                                .entity(NotifyNLFixtures.TEAM_KEY_FOUT)
                                .build())))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));
        UUID id = aannameService.neemAan(decentraal());
        double geteld = uitgesteldeAfwijzingen();

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak uitgesteld = taken().getFirst();
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(0, uitgesteld.getPogingen());
        assertEquals(clock.nu().plusHours(1).toInstant(), uitgesteld.getDue().toInstant());
        assertEquals(geteld + 1, uitgesteldeAfwijzingen());
        assertEquals(0, VerzendpauzeFixtures.systeemfouten(), "NotifyNL verwerkte de aanroep");

        zetDue(uitgesteld, clock.nu().minusSeconds(1));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());
    }

    // Een 400 op de gegevens van de notificatie geeft bij herhaling dezelfde fout.
    @Test
    void notifyWeigertDeGegevens_eindigtMeteenInTechnischMislukt() {
        VerzendpauzeFixtures.zet(2, null);
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(400)
                                .entity(NotifyNLFixtures.PERSONALISATION_ONTBREEKT)
                                .build())));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie(id).getStatus());
        assertEquals(Reden.TECHNISCH, notificatie(id).getReden());
        assertEquals(List.of(), taken(TaakSoort.VERZENDEN));
        assertEquals(0, VerzendpauzeFixtures.systeemfouten(), "NotifyNL verwerkte de aanroep");
        verify(sendAMessageApi, times(1)).sendEmail(any());
    }

    // Een weigering die het NMC niet herkent, is geen reden voor een eindstatus.
    @ParameterizedTest
    @ValueSource(ints = {400, 402, 404, 422, 499})
    void notifyWeigertOmEenOnbekendeReden_steltEenUurUitZonderPoging(int status) {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(status)
                                .entity(NotifyNLFixtures.badRequest("onbekende melding"))
                                .build())));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak uitgesteld = taken().getFirst();
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(0, uitgesteld.getPogingen());
        assertEquals(clock.nu().plusHours(1).toInstant(), uitgesteld.getDue().toInstant());
        assertEquals(0, VerzendpauzeFixtures.systeemfouten(), "NotifyNL verwerkte de aanroep");
    }

    // Wordt de oorzaak niet hersteld, dan begrenst geldig_tot het wachten.
    @Test
    void notifyBlijftWeigeren_eindigtNaGeldigTotInVerlopen() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(400)
                                .entity(NotifyNLFixtures.TEAM_KEY_FOUT)
                                .build())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        clock.zet(clock.instant().plus(Duration.ofDays(8)));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERLOPEN, notificatie(id).getStatus());
        verify(sendAMessageApi, times(1)).sendEmail(any());
    }

    // Een gateway vóór NotifyNL weigert elk verzoek; dat mag de wachtrij niet op een eindstatus zetten.
    @ParameterizedTest
    @CsvSource({
        "400, ''",
        "400, <html>The plain HTTP request was sent to HTTPS port</html>",
        "400, '{\"message\":\"bad request\"}'",
        "404, not found",
        "422, ''"
    })
    void gatewayWeigertMetEen4xx_steltUitZonderPoging_enTeltAlsSysteemfout(int status, String body) {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(
                                Response.status(status).entity(body).build())));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(0, taken().getFirst().getPogingen());
        assertEquals(1, VerzendpauzeFixtures.systeemfouten());
    }

    @Test
    void gatewayWeigertDeZoekvraagBijEenHerclaim_kostGeenPoging() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().failure(new ConnectException("connection timed out")));
        when(getMessageDataApi.getMultipleMessagesStatus(any(), any(), any(), any(), any()))
                .thenReturn(Uni.createFrom()
                        .failure(
                                new WebApplicationException(Response.status(400).build())));
        aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(0, taken().getFirst().getPogingen());
        assertEquals(2, VerzendpauzeFixtures.systeemfouten());
    }

    // Een 401 of 403 betreft de key of de toegang van het NMC, niet de poging: anders eindigt elke
    // notificatie die tijdens zo'n storing aan de beurt is na het maximum op technisch-mislukt.
    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void notifyWeigertDeKey_steltUitZonderPoging(int status) {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(status)
                                .entity(NotifyNLFixtures.badRequest("fout"))
                                .build())));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak uitgesteld = taken().getFirst();
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(0, uitgesteld.getPogingen());
        assertEquals(TaakStatus.OPEN, uitgesteld.getStatus());
        assertEquals(1, VerzendpauzeFixtures.systeemfouten());
    }

    // Een antwoord zonder bruikbaar notificatie-ID herhaalt zich; zonder poging zou de taak eeuwig
    // opnieuw lopen en nooit een eindstatus krijgen.
    @Test
    void notifyGeeftEenOngeldigNotificatieId_kostEenPoging() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id("geen-uuid")));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(1, taken().getFirst().getPogingen());
    }

    // Een 400 op de zoekvraag bij een herclaim zegt niets over het adres.
    @Test
    void herclaimZoekvraagGeeft400_isGeenAdresafwijzing() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(Response.Status.SERVICE_UNAVAILABLE)
                                .build())));
        when(getMessageDataApi.getMultipleMessagesStatus(any(), any(), any(), any(), any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(400)
                                .entity(NotifyNLFixtures.ADRES_AFGEWEZEN)
                                .build())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(1, taken().getFirst().getPogingen());
    }

    // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie niet; dat kost de notificatie geen poging.
    @Test
    void kekVersieNietGeconfigureerd_steltUitZonderPoging() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.zetKekVersie(taakRepository.getEntityManager(), id, 99));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.AANGENOMEN, notificatie(id).getStatus());
        assertEquals(0, taken().getFirst().getPogingen());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // De opstartcontrole heeft de KEK's van deze pod al getoetst, dus een sleutel die niet opengaat is een defect
    // van de rij: de Dienstverlener krijgt meteen een eindstatus in plaats van een notificatie die blijft staan.
    // De sleutel blijft staan tot de wistaak, voor onderzoek.
    @Test
    void gewrapteSleutelPastNietBijDeKek_eindigtMeteenInTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());
        int kekVersie = notificatie(id).getVersleuteldeGegevens().kekVersie();
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.zetSleutel(id, new byte[60], kekVersie));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie.getStatus());
        assertEquals(Reden.TECHNISCH, notificatie.getReden());
        assertEquals(List.of(), taken(TaakSoort.VERZENDEN));
        assertEquals(kekVersie, notificatie.getVersleuteldeGegevens().kekVersie());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // De sleutel gaat open, maar de versleutelde ontvanger niet: ook dat is een defect van de rij.
    @Test
    void versleuteldeOntvangerBeschadigd_eindigtMeteenInTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.beschadigOntvanger(taakRepository.getEntityManager(), id));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie(id).getStatus());
        assertEquals(Reden.TECHNISCH, notificatie(id).getReden());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // Bij een herclaim komt het ontsleutelen vóór de controle op geldig_tot; met uitstel zou de notificatie hier
    // nooit een eindstatus krijgen. De poging kan al bij NotifyNL liggen, dus een receipt mag die nog corrigeren.
    @Test
    void herclaimMetSleutelDieNietOpengaat_eindigtInBezorgstatusOnbekend() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(Response.Status.SERVICE_UNAVAILABLE)
                                .build())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        int kekVersie = notificatie(id).getVersleuteldeGegevens().kekVersie();
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.zetSleutel(id, new byte[60], kekVersie));
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.BEZORGSTATUS_ONBEKEND, notificatie(id).getStatus());
        assertEquals(List.of(), taken(TaakSoort.VERZENDEN));
        verify(sendAMessageApi, times(1)).sendEmail(any());
    }

    // Een gewiste sleutel komt niet terug: de notificatie eindigt in de eerste ronde, zonder herhalingen.
    @Test
    void sleutelGewist_eindigtMeteenInTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.wisSleutel(id));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie.getStatus());
        assertEquals(Reden.TECHNISCH, notificatie.getReden());
        assertEquals(List.of(), taken());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // Poging en status komen uit dezelfde transactie, dus dit ontstaat alleen door een ingreep in de
    // database. Zonder eindstatus plant de controletaak de verzending elke ronde opnieuw.
    @Test
    void inVerzendingZonderPoging_eindigtNaUitputtingInTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.zetStatus(
                        taakRepository.getEntityManager(), id, NotificatieStatus.IN_VERZENDING));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        assertEquals(1, taken().getFirst().getPogingen());
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie.getStatus());
        assertEquals(Reden.TECHNISCH, notificatie.getReden());
        assertEquals(List.of(), taken());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    @Test
    void notifyWeigertHetAdres_eindigtInNietBezorgbaarMetOnbereikbaar() {
        VerzendpauzeFixtures.zet(2, null);
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(400)
                                .entity(NotifyNLFixtures.ADRES_AFGEWEZEN)
                                .build())));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.NIET_BEZORGBAAR, notificatie.getStatus());
        assertEquals(Reden.ONBEREIKBAAR, notificatie.getReden());
        assertEquals(List.of(), taken());
        assertEquals(0, VerzendpauzeFixtures.systeemfouten(), "NotifyNL verwerkte de aanroep");
    }

    // Ook in het foutformaat van NotifyNL gaan deze statussen niet over de notificatie; dit bewaakt dat een
    // 429 niet met de andere 4xx meegaat en dat de grens van de 4xx bij 400 en 499 ligt.
    @ParameterizedTest
    @ValueSource(ints = {399, 429, 500, 503})
    void notifySysteemfout_steltUitZonderPoging(int status) {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(status)
                                .entity(NotifyNLFixtures.badRequest("fout"))
                                .build())));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak uitgesteld = taken().getFirst();
        assertEquals(0, uitgesteld.getPogingen());
        assertEquals(TaakStatus.OPEN, uitgesteld.getStatus());
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(1, VerzendpauzeFixtures.systeemfouten());
    }

    // NotifyNL kreeg de e-mail wel (time-out na het aanbieden), de navraag op reference faalt, en de
    // receipt komt binnen terwijl de taak wacht: de poging neemt het id uit de receipt over, de
    // notificatie wordt bezorgd en de volgende ronde rondt de taak af zonder opnieuw te versturen.
    @Test
    void receiptTijdensHetWachtenNaEenTimeout_bezorgtZonderTweedeVerzending() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().failure(new ConnectException("connection timed out")));
        when(getMessageDataApi.getMultipleMessagesStatus(any(), any(), any(), any(), any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(
                                Response.status(Response.Status.FORBIDDEN).build())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        UUID notifyId = UUID.randomUUID();

        receiptVerwerker.verwerk(notifyId, poging(id).getId().toString(), "delivered", clock.nu());

        assertEquals(NotificatieStatus.BEZORGD, notificatie(id).getStatus());
        assertEquals(PogingStatus.BEZORGD, poging(id).getStatus());
        assertEquals(notifyId, poging(id).getNotifyId());

        zetDue(taken(TaakSoort.VERZENDEN).getFirst(), clock.nu().minusSeconds(1));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(List.of(), taken(TaakSoort.VERZENDEN), "de verzendtaak is afgerond zonder tweede verzending");
        assertEquals(
                1,
                taken(TaakSoort.BEZORGING_VASTSTELLEN).size(),
                "de bezorging uit de receipt wordt na de termijn vastgesteld");
        verify(sendAMessageApi, times(1)).sendEmail(any());
    }

    // Een storing bij NotifyNL kost de notificatie geen poging; bij de herclaim wordt eerst op
    // reference gezocht, zodat een al aangeboden e-mail niet nog eens gaat.
    @Test
    void notifyStoring_steltUit_enHerclaimZoektEerstOpReference() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(Response.Status.SERVICE_UNAVAILABLE)
                                .build())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak uitgesteld = taken().getFirst();
        assertEquals(0, uitgesteld.getPogingen());
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        Poging poging = poging(id);

        // De e-mail bleek toch aangeboden: NotifyNL kent de reference.
        UUID notifyId = UUID.randomUUID();
        when(getMessageDataApi.getMultipleMessagesStatus(
                        isNull(), isNull(), eq(poging.getId().toString()), isNull(), isNull()))
                .thenReturn(Uni.createFrom()
                        .item(new GetMultipleMessagesResponse()
                                .notifications(List.of(new GetOneMessageResponse()
                                        .id(notifyId.toString())
                                        .reference(poging.getId().toString())))));
        zetDue(uitgesteld, clock.nu().minusSeconds(1));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());
        assertEquals(notifyId, poging(id).getNotifyId());
        assertEquals(1, LeesHelper.aantalPogingen(), "dezelfde poging");
        verify(sendAMessageApi, times(1)).sendEmail(any());
    }

    @Test
    void notifyNietBereikbaar_steltUit_enHerclaimZonderTrefferVerstuurtOpnieuwMetDezelfdePoging() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().failure(new ConnectException("connection timed out")))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));
        when(getMessageDataApi.getMultipleMessagesStatus(any(), any(), any(), any(), any()))
                .thenReturn(Uni.createFrom().item(new GetMultipleMessagesResponse().notifications(List.of())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        zetDue(taken().getFirst(), clock.nu().minusSeconds(1));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());
        assertEquals(1, poging(id).getNummer());
        assertEquals(1, LeesHelper.aantalPogingen());
        verify(sendAMessageApi, times(2)).sendEmail(any());
    }

    // De receipt is er eerder dan de verzend-commit: de poging heeft het id al en de notificatie is
    // al bezorgd. De worker overschrijft dat niet en plant geen navraag meer.
    @Test
    void receiptVoorDeVerzendCommit_wordtNietOverschreven() {
        UUID notifyId = UUID.randomUUID();
        when(sendAMessageApi.sendEmail(any())).thenAnswer(aanroep -> {
            SendEmailRequest verzoek = aanroep.getArgument(0);
            receiptVerwerker.verwerk(notifyId, verzoek.getReference(), "delivered", clock.nu());

            return Uni.createFrom().item(new SendEmailResponse().id(notifyId.toString()));
        });
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        Poging poging = poging(id);
        assertEquals(NotificatieStatus.BEZORGD, notificatie.getStatus());
        assertEquals(PogingStatus.BEZORGD, poging.getStatus());
        assertEquals(notifyId, poging.getNotifyId());
        assertEquals(List.of(), poging.getDuplicaatIds());
        assertEquals(
                List.of(
                        NotificatieStatus.AANGENOMEN,
                        NotificatieStatus.IN_VERZENDING,
                        NotificatieStatus.VERZONDEN,
                        NotificatieStatus.BEZORGD),
                overgangen(id));
        assertEquals(
                List.of(TaakSoort.BEZORGING_VASTSTELLEN),
                taken().stream().map(Taak::getTaakSoort).toList(),
                "geen navraag voor een al bezorgde notificatie, wel de vaststeltaak");
    }

    // Een bezorging van een eerdere aanbieding komt binnen terwijl de worker buiten een transactie wacht;
    // de weigering daarna overschrijft die niet.
    @Test
    void receiptTussenDeTransacties_gaatVoorDeUitkomstVanDeVerzendtaak() {
        UUID notifyId = UUID.randomUUID();
        when(sendAMessageApi.sendEmail(any())).thenAnswer(aanroep -> {
            SendEmailRequest verzoek = aanroep.getArgument(0);
            receiptVerwerker.verwerk(notifyId, verzoek.getReference(), "delivered", clock.nu());

            return Uni.createFrom()
                    .failure(new WebApplicationException(Response.status(400)
                            .entity(NotifyNLFixtures.ADRES_AFGEWEZEN)
                            .build()));
        });
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.BEZORGD, notificatie(id).getStatus());
        assertEquals(
                List.of(TaakSoort.BEZORGING_VASTSTELLEN),
                taken().stream().map(Taak::getTaakSoort).toList());
    }

    // Een 400 ligt aan het verzoek van het NMC en zegt niets over de partij: geen eindstatus en geen poging.
    @Test
    void centraal_profielserviceWijstHetVerzoekAf_steltUitZonderPoging() {
        when(profielApi.apiProfielserviceV1PartijPost(any()))
                .thenThrow(new WebApplicationException(
                        Response.status(Response.Status.BAD_REQUEST).build()));
        UUID id = aannameService.neemAan(centraal());
        double geweigerd = profielserviceGeweigerd();

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(PogingStatus.GEPLAND, poging(id).getStatus());
        Taak taak = taken().getFirst();
        assertEquals(TaakStatus.OPEN, taak.getStatus());
        assertEquals(0, taak.getPogingen());
        assertEquals(geweigerd, profielserviceGeweigerd());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // 401 en 403 liggen aan de toegang van het NMC, niet aan de poging: de taak wacht zonder poging,
    // begrensd door geldig_tot.
    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void centraal_profielserviceWeigertDeAanroep_steltUitZonderPoging(int status) {
        when(profielApi.apiProfielserviceV1PartijPost(any()))
                .thenThrow(new WebApplicationException(Response.status(status).build()));
        UUID id = aannameService.neemAan(centraal());
        double geweigerd = profielserviceGeweigerd();

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(0, taken().getFirst().getPogingen());
        assertEquals(geweigerd + 1, profielserviceGeweigerd());
        assertEquals(0, VerzendpauzeFixtures.systeemfouten(), "telt niet mee voor de pauze op NotifyNL");
    }

    @Test
    void notificatieInmiddelsGeannuleerd_rondtDeTaakAfZonderVerzending() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew()
                .run(() -> overgangsfunctie.voerUit(id, NotificatieStatus.GEANNULEERD, Reden.GEANNULEERD));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.GEANNULEERD, notificatie(id).getStatus());
        assertEquals(List.of(), taken());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // Een ongeldige API-key raakt elke notificatie tegelijk en kost daarom geen poging.
    @Test
    void notifyConfiguratieOngeldig_steltUitZonderPoging() {
        when(notifyNLJwtFactory.authorizationHeader(any())).thenThrow(new IllegalArgumentException("geen geldige key"));
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Taak uitgesteld = taken().getFirst();
        assertEquals(0, uitgesteld.getPogingen());
        assertEquals(clock.nu().plusMinutes(5).toInstant(), uitgesteld.getDue().toInstant());
        assertEquals(1, VerzendpauzeFixtures.systeemfouten());
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // Een verzendtaak voor een notificatie die al verzonden is en geen herverzending nodig heeft, bijvoorbeeld
    // een dubbel geplande, verstuurt niets.
    @Test
    void verzendtaakOpVerzondenZonderHerverzending_rondtAfZonderVerzending() {
        UUID id = verzonden();
        QuarkusTransaction.requiringNew()
                .run(() -> taakRepository.persist(new Taak(
                        TaakSoort.VERZENDEN,
                        NotificatieFixtures.DV_ID,
                        id,
                        clock.nu().minusSeconds(1),
                        null,
                        null)));

        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN));

        assertEquals(List.of(), taken(TaakSoort.VERZENDEN));
        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());
        assertEquals(1, QuarkusTransaction.requiringNew().call(() -> pogingRepository.count()));
        verify(sendAMessageApi, times(1)).sendEmail(any());
    }

    @Test
    void notificatieZonderRegie_eindigtMeteenInTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.wisRegie(taakRepository.getEntityManager(), id));

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Notificatie notificatie = notificatie(id);
        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie.getStatus());
        assertEquals(Reden.TECHNISCH, notificatie.getReden());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // Een receipt van een eerdere aanbieding (een herclaim die al verstuurd had) komt vóór de verzend-commit;
    // het id van deze aanbieding komt als duplicaat bij de poging.
    @Test
    void receiptMetAnderIdVoorDeVerzendCommit_legtHetNieuweIdVastAlsDuplicaat() {
        UUID eerder = UUID.randomUUID();
        UUID nieuw = UUID.randomUUID();
        when(sendAMessageApi.sendEmail(any())).thenAnswer(aanroep -> {
            SendEmailRequest verzoek = aanroep.getArgument(0);
            receiptVerwerker.verwerk(eerder, verzoek.getReference(), "delivered", clock.nu());

            return Uni.createFrom().item(new SendEmailResponse().id(nieuw.toString()));
        });
        UUID id = aannameService.neemAan(decentraal());

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        Poging poging = poging(id);
        assertEquals(eerder, poging.getNotifyId());
        assertEquals(List.of(nieuw), poging.getDuplicaatIds());
        assertEquals(PogingStatus.BEZORGD, poging.getStatus());
        assertEquals(NotificatieStatus.BEZORGD, notificatie(id).getStatus());
    }

    @Test
    void handelUitputtingAf_aangenomen_gaatViaInVerzendingNaarTechnischMislukt() {
        UUID id = aannameService.neemAan(decentraal());

        assertTrue(handelUitputtingAf(id));

        assertEquals(NotificatieStatus.TECHNISCH_MISLUKT, notificatie(id).getStatus());
        assertEquals(Reden.TECHNISCH, notificatie(id).getReden());
        assertEquals(
                List.of(
                        NotificatieStatus.AANGENOMEN,
                        NotificatieStatus.IN_VERZENDING,
                        NotificatieStatus.TECHNISCH_MISLUKT),
                overgangen(id));
    }

    // Verzonden met een lopende poging, of al bezorgd: de uitgeputte taak raakt de status niet meer.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void handelUitputtingAf_notificatieAlVerder_laatDeStatusStaan(boolean bezorgd) {
        UUID id = verzonden();

        if (bezorgd) {
            receiptVerwerker.verwerk(poging(id).getNotifyId(), null, "delivered", clock.nu());
        }

        NotificatieStatus voor = notificatie(id).getStatus();

        assertTrue(handelUitputtingAf(id));

        assertEquals(voor, notificatie(id).getStatus());
        assertEquals(bezorgd ? NotificatieStatus.BEZORGD : NotificatieStatus.VERZONDEN, voor);
    }

    // De herverzending maakte haar poging aan; of NotifyNL haar aannam, is niet bekend.
    @Test
    void handelUitputtingAf_herverzendingMetGeplandePoging_eindigtInBezorgstatusOnbekend() {
        UUID id = verzonden();
        Poging eerste = poging(id);
        receiptVerwerker.verwerk(eerste.getNotifyId(), eerste.getId().toString(), "temporary-failure", clock.nu());
        QuarkusTransaction.requiringNew().run(() -> {
            overgangsfunctie.voerUit(id, NotificatieStatus.VERZONDEN, null);
            pogingRepository.persist(new Poging(id, 2));
        });

        assertTrue(handelUitputtingAf(id));

        assertEquals(NotificatieStatus.BEZORGSTATUS_ONBEKEND, notificatie(id).getStatus());
    }

    // Een andere worker claimt de taak terwijl de e-mail bij NotifyNL ligt. De tweede transactie mag dan
    // niets vastleggen: de andere worker vindt de e-mail terug op de reference en rondt zelf af.
    @Test
    void claimVerlorenTijdensHetVersturen_legtGeenVerzendingVast() {
        UUID id = aannameService.neemAan(decentraal());
        UUID taakId = taken(TaakSoort.VERZENDEN).getFirst().getId();
        when(sendAMessageApi.sendEmail(any())).thenAnswer(aanroep -> {
            claimDoorAndereWorker(taakId);

            return Uni.createFrom()
                    .item(new SendEmailResponse().id(UUID.randomUUID().toString()));
        });

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        verify(sendAMessageApi, times(1)).sendEmail(any());
        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        Poging poging = poging(id);
        assertEquals(PogingStatus.GEPLAND, poging.getStatus());
        assertNull(poging.getNotifyId());
        assertTrue(taken(TaakSoort.RECONCILIEREN).isEmpty(), "geen navraagtaak van de worker die zijn claim kwijt is");
        assertEquals(
                List.of(taakId),
                taken(TaakSoort.VERZENDEN).stream().map(Taak::getId).toList());
    }

    // Hetzelfde voor een uitkomst zonder verzending: de eindstatus is aan de worker die de taak nu heeft.
    @Test
    void claimVerlorenTijdensDeProfielserviceLookup_geeftGeenEindstatus() {
        UUID id = aannameService.neemAan(centraal());
        UUID taakId = taken(TaakSoort.VERZENDEN).getFirst().getId();
        when(profielApi.apiProfielserviceV1PartijPost(any())).thenAnswer(aanroep -> {
            claimDoorAndereWorker(taakId);

            throw new WebApplicationException(
                    Response.status(Response.Status.NOT_FOUND).build());
        });

        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.IN_VERZENDING, notificatie(id).getStatus());
        assertEquals(List.of(NotificatieStatus.AANGENOMEN, NotificatieStatus.IN_VERZENDING), overgangen(id));
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    // De claim is al weg voordat de handler begint: geen poging en geen overgang.
    @Test
    void claimVerlorenVoorDeEersteTransactie_startGeenPoging() {
        UUID id = aannameService.neemAan(decentraal());
        Taak taak =
                TaakFixtures.geclaimdEnVerloren(taakClaimer, taakRepository.getEntityManager(), TaakSoort.VERZENDEN);

        assertThrows(TaakVerlorenException.class, () -> verzendTaakHandler.voerUit(taak, () -> {}));

        assertEquals(NotificatieStatus.AANGENOMEN, notificatie(id).getStatus());
        assertTrue(QuarkusTransaction.requiringNew()
                .call(() -> pogingRepository.findLaatsteVan(id))
                .isEmpty());
        verify(sendAMessageApi, never()).sendEmail(any());
    }

    private double uitgesteldeAfwijzingen() {
        return meterRegistry.get("nmc.notify.uitgestelde-afwijzingen").counter().count();
    }

    private double profielserviceGeweigerd() {
        return meterRegistry.get("nmc.profielservice.geweigerd").counter().count();
    }

    private void claimDoorAndereWorker(UUID taakId) {
        QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.claimDoorAndereWorker(
                        taakRepository.getEntityManager(), TaakSoort.VERZENDEN, taakId));
    }

    // Een decentrale notificatie op verzonden, met een lopende poging en haar navraagtaak.
    private UUID verzonden() {
        when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));
        UUID id = aannameService.neemAan(decentraal());
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus());

        return id;
    }

    // Zoals de worker het doet: in de transactie waarin hij de taak daarna afrondt.
    private boolean handelUitputtingAf(UUID id) {
        Taak taak = new Taak(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, id, clock.nu(), null, null);

        return QuarkusTransaction.requiringNew().call(() -> verzendTaakHandler.handelUitputtingAf(taak));
    }

    private static AannameOpdracht decentraal() {
        return new AannameOpdracht(
                Regie.DECENTRAAL,
                Ontvanger.email(EMAIL),
                null,
                BerichtType.DEMO_TEMPLATE,
                Map.of("naam", "Voorbeeld BV"));
    }

    private static AannameOpdracht centraal() {
        return new AannameOpdracht(
                Regie.CENTRAAL,
                new Ontvanger(Ontvanger.Soort.KVK, "12345678"),
                "Parkeervergunning",
                BerichtType.DEMO_TEMPLATE,
                Map.of("naam", "Voorbeeld BV"));
    }

    private static PartijResponse partijMetEmail(String email) {
        return new PartijResponse()
                .partijId(UUID.randomUUID())
                .contactgegevens(List.of(new ContactgegevenResponse()
                        .type(ContactgegevenResponse.TypeEnum.EMAIL)
                        .waarde(email)
                        .isDefault(true)));
    }

    private Poging poging(UUID notificatieId) {
        return QuarkusTransaction.requiringNew()
                .call(() -> pogingRepository.findLaatsteVan(notificatieId).orElseThrow());
    }

    private void zetDue(Taak taak, OffsetDateTime due) {
        QuarkusTransaction.requiringNew()
                .run(() ->
                        TaakFixtures.zetDue(taakRepository.getEntityManager(), taak.getTaakSoort(), taak.getId(), due));
    }
}
