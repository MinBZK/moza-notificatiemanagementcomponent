package nl.rijksoverheid.moz.nmc.service.aanname;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.api.ProfielApi;
import nl.rijksoverheid.moz.nmc.domain.Event;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.repository.EventRepository;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import nl.rijksoverheid.moz.nmc.testhelper.VerstelbareClock;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class AannameServiceTest {

    private static final String TEMPLATE_ID = BerichtType.DEMO_TEMPLATE.getTemplateId();

    // De klok staat stil, zodat de test exacte tijdstippen kan verwachten.
    private final VerstelbareClock clock = VerstelbareClock.opNu();

    @InjectMock
    @RestClient
    ProfielApi profielApi;

    @InjectMock
    @RestClient
    SendAMessageApi sendAMessageApi;

    @Inject
    AannameService aannameService;

    @InjectSpy
    NotificatieRepository notificatieRepository;

    @Inject
    EventRepository eventRepository;

    @Inject
    TaakRepository taakRepository;

    @Inject
    Sleutelbeheer sleutelbeheer;

    @BeforeEach
    void setUp() {
        QuarkusMock.installMockForType(clock, Clock.class);
        TestDatabase.leeg();
    }

    @AfterEach
    void quotumWeg() {
        TaakFixtures.zetQuotumPerDag(null);
    }

    @Test
    void neemAan_centraal_slaatNotificatieEventEnVerzendtaakOpZonderExterneAanroep() {
        UUID referentieId = UUID.randomUUID();

        UUID id = aannameService.neemAan(centraal(referentieId));

        QuarkusTransaction.requiringNew().run(() -> {
            Notificatie notificatie = notificatieRepository.findById(id);
            assertNotEquals(referentieId, id, "het interne id is niet de referentie van de dienstverlener");
            assertEquals(referentieId, notificatie.getReferentieId());
            assertEquals(NotificatieStatus.AANGENOMEN, notificatie.getStatus());
            assertEquals(0, notificatie.getVersie());
            assertEquals(NotificatieFixtures.DV_ID, notificatie.getDvId());
            assertFalse(notificatie.getAangenomenOp().isAfter(clock.nu()));
            assertEquals(
                    new Ontvanger(Ontvanger.Soort.KVK, "12345678"),
                    sleutelbeheer.ontsleutelOntvanger(id, notificatie.getVersleuteldeGegevens()));
            assertEquals(
                    Map.of("naam", "Voorbeeld BV"),
                    sleutelbeheer.ontsleutelPersonalisation(id, notificatie.getVersleuteldeGegevens()));

            List<Event> events = eventRepository.findByNotificatie(id);
            assertEquals(1, events.size());
            assertEquals(NotificatieStatus.AANGENOMEN, events.getFirst().getNaar());
            assertEquals(referentieId, events.getFirst().getReferentieId(), "het event draagt de referentie");

            Taak taak = taakRepository.listAll().getFirst();
            assertEquals(TaakSoort.VERZENDEN, taak.getTaakSoort());
            assertEquals(id, taak.getNotificatieId());
            assertEquals(NotificatieFixtures.DV_ID, taak.getDvId());
            assertFalse(taak.getDue().isAfter(clock.nu()));
            assertEquals(Map.of(), taak.getPayload(), "de verzendgegevens staan op de notificatie");
            assertEquals(TEMPLATE_ID, notificatie.getTemplateId());
            assertEquals("CENTRAAL", notificatie.getRegie());
            assertEquals(
                    "Geconfigureerde dienstverlener",
                    notificatie.getDienstverlenerNaam(),
                    "de naam komt uit het register, niet uit de aanvraag");
            assertEquals("Parkeervergunning", notificatie.getDienst());
            assertNull(taak.getLeaseTot());
        });
        verifyNoInteractions(profielApi, sendAMessageApi);
    }

    @Test
    void neemAan_decentraal_bewaartHetAdresVersleuteldEnLaatDienstverlenerUitDePayload() {
        UUID id = aannameService.neemAan(new AannameOpdracht(
                UUID.randomUUID(),
                Regie.DECENTRAAL,
                Ontvanger.email("burger@example.nl"),
                null,
                BerichtType.DEMO_TEMPLATE,
                null));

        QuarkusTransaction.requiringNew().run(() -> {
            Notificatie notificatie = notificatieRepository.findById(id);
            assertEquals(
                    Ontvanger.email("burger@example.nl"),
                    sleutelbeheer.ontsleutelOntvanger(id, notificatie.getVersleuteldeGegevens()));
            assertEquals(Map.of(), sleutelbeheer.ontsleutelPersonalisation(id, notificatie.getVersleuteldeGegevens()));

            assertEquals("DECENTRAAL", notificatie.getRegie());
            assertNull(notificatie.getDienstverlenerNaam());
        });
        verifyNoInteractions(profielApi, sendAMessageApi);
    }

    // Een Dienstverlener die de 202 niet zag en opnieuw aanbiedt, krijgt een weigering: de ontvanger krijgt
    // het bericht niet twee keer. De inhoud doet er niet toe, alleen de referentieId.
    @Test
    void neemAan_zelfdeReferentieIdOpnieuw_weigertOngeachtDeInhoudEnMaaktNietsAan() {
        UUID referentieId = UUID.randomUUID();
        aannameService.neemAan(centraal(referentieId));

        ReferentieIdBestaatAlException zelfdeInhoud = assertThrows(
                ReferentieIdBestaatAlException.class, () -> aannameService.neemAan(centraal(referentieId)));
        assertThrows(
                ReferentieIdBestaatAlException.class,
                () -> aannameService.neemAan(new AannameOpdracht(
                        referentieId,
                        Regie.DECENTRAAL,
                        Ontvanger.email("burger@example.nl"),
                        null,
                        BerichtType.STUURGROEP_AGENDA,
                        null)));

        assertEquals(
                "Er is al een notificatie aangenomen met referentieId " + referentieId
                        + ". Elke notificatie moet een unieke referentieId hebben.",
                zelfdeInhoud.getMessage());
        assertEquals(1, LeesHelper.aantalNotificaties());
        assertEquals(1, LeesHelper.aantalTaken(TaakSoort.VERZENDEN));
    }

    @Test
    void neemAan_andereReferentieIdMetDezelfdeInhoud_maaktEenNieuweNotificatie() {
        UUID eerste = aannameService.neemAan(centraal());
        UUID tweede = aannameService.neemAan(centraal());

        assertNotEquals(eerste, tweede);
        assertEquals(2, LeesHelper.aantalNotificaties());
    }

    // Een herhaling is geen nieuwe notificatie: ook bij een bereikt quotum is het antwoord dat de
    // referentieId al bestaat, zodat de Dienstverlener weet dat de eerste aanvraag is aangekomen.
    @Test
    void neemAan_herhalingBijEenBereiktQuotum_weigertAlsHerhalingEnNietOpHetQuotum() {
        TaakFixtures.zetQuotumPerDag(1);
        UUID referentieId = UUID.randomUUID();
        aannameService.neemAan(centraal(referentieId));

        assertThrows(ReferentieIdBestaatAlException.class, () -> aannameService.neemAan(centraal(referentieId)));
        assertThrows(QuotumOverschredenException.class, () -> aannameService.neemAan(centraal()));
    }

    // Twee aanvragen met dezelfde referentieId tegelijk, zoals een time-out met een directe herhaling:
    // precies één wordt aangenomen, de rest krijgt de weigering en geen andere fout.
    @Test
    void neemAan_zelfdeReferentieIdTegelijk_neemtErEenAanEnWeigertDeRest() throws Exception {
        int aantal = 8;
        UUID referentieId = UUID.randomUUID();
        ExecutorService executor = Executors.newFixedThreadPool(aantal);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<UUID>> aanvragen = new ArrayList<>();
            for (int i = 0; i < aantal; i++) {
                aanvragen.add(executor.submit(() -> {
                    start.await();

                    return aannameService.neemAan(centraal(referentieId));
                }));
            }
            start.countDown();

            int aangenomen = 0;
            int geweigerd = 0;
            for (Future<UUID> aanvraag : aanvragen) {
                try {
                    aanvraag.get(30, TimeUnit.SECONDS);
                    aangenomen++;
                } catch (ExecutionException e) {
                    assertInstanceOf(ReferentieIdBestaatAlException.class, e.getCause());
                    geweigerd++;
                }
            }

            assertEquals(1, aangenomen);
            assertEquals(aantal - 1, geweigerd);
            assertEquals(1, LeesHelper.aantalNotificaties());
            assertEquals(1, LeesHelper.aantalTaken(TaakSoort.VERZENDEN));
        } finally {
            executor.shutdownNow();
        }
    }

    // De controle vooraf ziet een gelijktijdige aanvraag niet; dan beslist de unieke index. Hier slaat de
    // controle vooraf niet aan, zodat de insert zelf op de index botst.
    @Test
    void neemAan_controleVoorafMistDeEerdereNotificatie_weigertOpDeUniekeIndexEnMaaktNietsAan() {
        UUID referentieId = UUID.randomUUID();
        aannameService.neemAan(centraal(referentieId));
        doReturn(false).when(notificatieRepository).bestaatMetReferentieId(any(), any());

        assertThrows(ReferentieIdBestaatAlException.class, () -> aannameService.neemAan(centraal(referentieId)));

        assertEquals(1, LeesHelper.aantalNotificaties());
        assertEquals(1, LeesHelper.aantalTaken(TaakSoort.VERZENDEN));
        assertEquals(1L, (long) QuarkusTransaction.requiringNew().call(eventRepository::count));
    }

    // De referentieId blijft bezet zolang de rij er is, ook nadat de sleutel van de notificatie gewist is.
    @Test
    void neemAan_herhalingNaHetWissenVanDeSleutel_weigert() {
        UUID referentieId = UUID.randomUUID();
        UUID eerste = aannameService.neemAan(centraal(referentieId));
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.wisSleutel(eerste));

        assertThrows(ReferentieIdBestaatAlException.class, () -> aannameService.neemAan(centraal(referentieId)));
    }

    // Is de notificatie opgeruimd, dan is haar referentieId weer vrij.
    @Test
    void neemAan_referentieIdVanEenVerwijderdeNotificatie_wordtOpnieuwAangenomen() {
        UUID referentieId = UUID.randomUUID();
        UUID eerste = aannameService.neemAan(centraal(referentieId));
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.deleteById(eerste));

        UUID tweede = aannameService.neemAan(centraal(referentieId));

        assertNotEquals(eerste, tweede);
        assertEquals(referentieId, LeesHelper.notificatie(tweede).getReferentieId());
    }

    // Het quotum telt per dienstverlener per dag; zonder quotum in het register is er geen grens.
    @Test
    void neemAan_quotumBereikt_weigertEnLegtNietsVast() {
        TaakFixtures.zetQuotumPerDag(1);
        aannameService.neemAan(centraal());

        assertThrows(QuotumOverschredenException.class, () -> aannameService.neemAan(centraal()));

        assertEquals(1, LeesHelper.aantalNotificaties());
        assertEquals(1, LeesHelper.aantalTaken());
    }

    // Het quotum telt per kalenderdag in UTC: wat voor middernacht is aangenomen telt de dag erna niet mee,
    // wat op middernacht is aangenomen wel.
    @Test
    void neemAan_quotumBereikt_teltDeVorigeDagNietMee() {
        TaakFixtures.zetQuotumPerDag(1);
        clock.zet(Instant.parse("2030-01-01T23:59:59Z"));
        aannameService.neemAan(centraal());

        clock.zet(Instant.parse("2030-01-02T00:00:00Z"));
        aannameService.neemAan(centraal());

        assertThrows(QuotumOverschredenException.class, () -> aannameService.neemAan(centraal()));
        assertEquals(2, LeesHelper.aantalNotificaties());
    }

    @Test
    void neemAan_zonderQuotum_kentGeenGrens() {
        for (int i = 0; i < 3; i++) {
            aannameService.neemAan(centraal());
        }

        assertEquals(3, LeesHelper.aantalNotificaties());
    }

    @Test
    void aannameOpdracht_zonderOntvanger_weigert() {
        assertThrows(
                NullPointerException.class,
                () -> new AannameOpdracht(
                        UUID.randomUUID(), Regie.DECENTRAAL, null, null, BerichtType.DEMO_TEMPLATE, null));
    }

    @Test
    void aannameOpdracht_zonderReferentieId_weigert() {
        assertThrows(
                NullPointerException.class,
                () -> new AannameOpdracht(
                        null,
                        Regie.DECENTRAAL,
                        Ontvanger.email("burger@example.nl"),
                        null,
                        BerichtType.DEMO_TEMPLATE,
                        null));
    }

    private static AannameOpdracht centraal() {
        return centraal(UUID.randomUUID());
    }

    private static AannameOpdracht centraal(UUID referentieId) {
        return new AannameOpdracht(
                referentieId,
                Regie.CENTRAAL,
                new Ontvanger(Ontvanger.Soort.KVK, "12345678"),
                "Parkeervergunning",
                BerichtType.DEMO_TEMPLATE,
                Map.of("naam", "Voorbeeld BV"));
    }
}
