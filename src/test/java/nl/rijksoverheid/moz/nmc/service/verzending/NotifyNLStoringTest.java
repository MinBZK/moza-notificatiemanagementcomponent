package nl.rijksoverheid.moz.nmc.service.verzending;

import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.notificatie;
import static nl.rijksoverheid.moz.nmc.testhelper.LeesHelper.taken;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLJwtFactory;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.GetMessageDataApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailRequest;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailResponse;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.job.TaakRonde;
import nl.rijksoverheid.moz.nmc.job.TaakWorker;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameOpdracht;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameService;
import nl.rijksoverheid.moz.nmc.testhelper.NotifyNLFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import nl.rijksoverheid.moz.nmc.testhelper.VerstelbareClock;
import nl.rijksoverheid.moz.nmc.testhelper.VerzendpauzeFixtures;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Een storing van NotifyNL van begin tot eind. %test: pauze na 3 systeemfouten, eerste pauze 1 minuut. */
@QuarkusTest
class NotifyNLStoringTest {

    private final VerstelbareClock clock = VerstelbareClock.opNu();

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

    @BeforeEach
    void setUp() {
        QuarkusMock.installMockForType(clock, Clock.class);
        TestDatabase.leeg();
        NotifyNLFixtures.stubJwt(notifyNLJwtFactory);
    }

    @Test
    void storing_stoptHalverwegeDeBatch_enVerstuurtNaHerstelAllesOpVolgordeVanDue() {
        List<UUID> ids = new ArrayList<>();

        for (int i = 0; i < 6; i++) {
            ids.add(aannameService.neemAan(opdracht(i)));
            clock.zet(clock.instant().plusSeconds(1));
        }

        storing(401);
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        verify(sendAMessageApi, times(3)).sendEmail(any());
        assertEquals(0, TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN), "gepauzeerd");

        // De eerste proef faalt: één aanroep, en de pauze wordt 2 minuten.
        clearInvocations(sendAMessageApi);
        clock.zet(VerzendpauzeFixtures.gepauzeerdTot().toInstant());
        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN));
        verify(sendAMessageApi, times(1)).sendEmail(any());
        assertEquals(
                clock.nu().plusMinutes(2).toInstant(),
                VerzendpauzeFixtures.gepauzeerdTot().toInstant());

        // NotifyNL is terug en elke uitgestelde taak is weer aan de beurt.
        List<String> verzonden = herstel();
        clock.zet(clock.instant().plus(Duration.ofMinutes(10)));
        List<String> verwacht = taken(TaakSoort.VERZENDEN).stream()
                .sorted(Comparator.comparing(Taak::getDue))
                .map(taak -> adres(ids.indexOf(taak.getNotificatieId())))
                .toList();
        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN), "de proef");
        assertEquals(5, TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN), "de rest");

        assertEquals(verwacht, verzonden);
        assertNull(VerzendpauzeFixtures.gepauzeerdTot());
        ids.forEach(
                id -> assertEquals(NotificatieStatus.VERZONDEN, notificatie(id).getStatus()));
    }

    @Test
    void geldigTotVerstrektTijdensDePauze_eindigtInVerlopen() {
        VerzendpauzeFixtures.zet(3, clock.nu().plusDays(1));
        UUID id = aannameService.neemAan(opdracht(0));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        assertEquals(NotificatieStatus.AANGENOMEN, notificatie(id).getStatus());

        clock.zet(clock.instant().plus(Duration.ofDays(8)));
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);

        assertEquals(NotificatieStatus.VERLOPEN, notificatie(id).getStatus());
        assertEquals(Reden.VERLOPEN, notificatie(id).getReden());
    }

    // De zoekvraag bij een herclaim slaagt, maar het versturen blijft falen: de teller loopt dan door.
    @Test
    void alleenVersturenFaalt_pauzeertOokBijGeslaagdeZoekvragen() {
        aannameService.neemAan(opdracht(0));
        storing(503);

        for (int i = 0; i < 3; i++) {
            TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
            clock.zet(clock.instant().plus(Duration.ofMinutes(6)));
        }

        assertEquals(3, VerzendpauzeFixtures.systeemfouten());

        // De proef zoekt ook eerst met succes op; de pauze loopt desondanks op.
        TaakRonde.draai(taakWorker, TaakSoort.VERZENDEN);
        assertEquals(
                clock.nu().plusMinutes(2).toInstant(),
                VerzendpauzeFixtures.gepauzeerdTot().toInstant());
    }

    // De klok loopt per aanroep door: twee uitgestelde taken met dezelfde due hebben geen vaste volgorde.
    private void storing(int status) {
        doAnswer(aanroep -> {
                    clock.zet(clock.instant().plusMillis(1));

                    return Uni.createFrom()
                            .failure(new WebApplicationException(
                                    Response.status(status).build()));
                })
                .when(sendAMessageApi)
                .sendEmail(any());
    }

    /** @return de adressen waarnaar vanaf nu verstuurd wordt, op volgorde */
    private List<String> herstel() {
        List<String> verzonden = new ArrayList<>();
        doAnswer(aanroep -> {
                    SendEmailRequest verzoek = aanroep.getArgument(0);
                    verzonden.add(verzoek.getEmailAddress());

                    return Uni.createFrom()
                            .item(new SendEmailResponse().id(UUID.randomUUID().toString()));
                })
                .when(sendAMessageApi)
                .sendEmail(any());

        return verzonden;
    }

    private static String adres(int nummer) {
        return "burger" + nummer + "@example.nl";
    }

    private static AannameOpdracht opdracht(int nummer) {
        return new AannameOpdracht(
                Regie.DECENTRAAL,
                Ontvanger.email(adres(nummer)),
                null,
                BerichtType.DEMO_TEMPLATE,
                Map.of("naam", "Voorbeeld BV"));
    }
}
