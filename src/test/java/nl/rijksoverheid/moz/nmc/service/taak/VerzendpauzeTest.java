package nl.rijksoverheid.moz.nmc.service.taak;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import nl.rijksoverheid.moz.nmc.config.NotifyConfig;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.repository.VerzendpauzeRepository;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import nl.rijksoverheid.moz.nmc.testhelper.VerstelbareClock;
import nl.rijksoverheid.moz.nmc.testhelper.VerzendpauzeFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

// %test: pauze na 3 systeemfouten, eerste pauze 1 minuut, lease 2 minuten.
@QuarkusTest
class VerzendpauzeTest {

    private final VerstelbareClock clock = VerstelbareClock.opNu();

    @Inject
    Verzendpauze verzendpauze;

    @Inject
    TaakClaimer taakClaimer;

    @Inject
    Verzendbudget verzendbudget;

    @Inject
    EntityManager entityManager;

    @Inject
    MeterRegistry meterRegistry;

    @Inject
    NotifyConfig notifyConfig;

    @InjectSpy
    TaakRepository taakRepository;

    @InjectSpy
    VerzendpauzeRepository verzendpauzeRepository;

    @BeforeEach
    void setUp() {
        QuarkusMock.installMockForType(clock, Clock.class);
        TestDatabase.leeg();
    }

    @Test
    void registreerSysteemfout_onderHetMaximum_pauzeertNiet() {
        faal(2);

        assertEquals(2, VerzendpauzeFixtures.systeemfouten());
        assertNull(VerzendpauzeFixtures.gepauzeerdTot());
        assertEquals(0, pauzeMetriek());
    }

    @Test
    void registreerSysteemfout_bijHetMaximum_pauzeertDeWachttijd() {
        double geteld = systeemfoutenMetriek();

        faal(3);

        assertPauzeTot(clock.nu().plusMinutes(1));
        assertEquals(1, pauzeMetriek());
        assertEquals(geteld + 3, systeemfoutenMetriek());
    }

    // Een navraag herstelt de teller niet, dus haar fouten zouden zich over uren opstapelen.
    @Test
    void registreerSysteemfout_vanEenNavraag_teltAlleenInDeMetriek() {
        double geteld = systeemfoutenMetriek();

        for (int i = 0; i < 4; i++) {
            verzendpauze.registreerSysteemfout(gewoneTaak(TaakSoort.RECONCILIEREN));
        }

        assertEquals(0, VerzendpauzeFixtures.systeemfouten());
        assertNull(VerzendpauzeFixtures.gepauzeerdTot());
        assertEquals(geteld + 4, systeemfoutenMetriek());
    }

    // Zonder langere pauze zou een achterstand aan navragen een NotifyNL dat plat ligt elke ronde aanroepen.
    @Test
    void navraagAlsProefFaalt_verdubbeltDePauzeEnLaatGeenVolgendeProefToe() {
        plan(TaakSoort.RECONCILIEREN, 2);
        faal(3);
        naDePauze();
        Taak proef = taakClaimer.claim(TaakSoort.RECONCILIEREN, 10).getFirst();

        verzendpauze.registreerSysteemfout(proef);
        taakClaimer.sluitProefAf(proef);

        assertPauzeTot(clock.nu().plusMinutes(2));
        assertEquals(4, VerzendpauzeFixtures.systeemfouten());
        plan(TaakSoort.VERZENDEN, 1);
        assertTrue(taakClaimer.claim(TaakSoort.RECONCILIEREN, 10).isEmpty());
        assertTrue(taakClaimer.claim(TaakSoort.VERZENDEN, 10).isEmpty());
    }

    // Opvragen kan werken terwijl versturen faalt: de pauze blijft, en de volgende proef mag meteen.
    @Test
    void navraagAlsProefSlaagt_heftDePauzeNietOpEnLaatMeteenEenVolgendeProefToe() {
        plan(TaakSoort.RECONCILIEREN, 3);
        faal(3);
        naDePauze();
        Taak proef = taakClaimer.claim(TaakSoort.RECONCILIEREN, 10).getFirst();

        taakClaimer.sluitProefAf(proef);

        assertEquals(1, pauzeMetriek());
        assertEquals(3, VerzendpauzeFixtures.systeemfouten());
        assertEquals(1, taakClaimer.claim(TaakSoort.RECONCILIEREN, 10).size());
    }

    // Een verzending hief de pauze op terwijl de navraag-proef nog liep; haar late fout begint geen nieuwe.
    @Test
    void navraagAlsProefFaaltNaHetOpheffenVanDePauze_teltNiet() {
        plan(TaakSoort.RECONCILIEREN, 1);
        faal(3);
        naDePauze();
        Taak proef = taakClaimer.claim(TaakSoort.RECONCILIEREN, 10).getFirst();
        verzendpauze.registreerVerstuurd();

        verzendpauze.registreerSysteemfout(proef);

        assertNull(VerzendpauzeFixtures.gepauzeerdTot());
        assertEquals(0, VerzendpauzeFixtures.systeemfouten());
    }

    @Test
    void vergrendel_rijOntbreekt_noemtDeRijEnDeTabel() {
        QuarkusTransaction.begin();

        try {
            verzendpauzeRepository.deleteAll();

            IllegalStateException fout = assertThrows(
                    IllegalStateException.class, () -> verzendpauzeRepository.vergrendel(Verzendpauze.NOTIFY_SERVICE));

            assertEquals("Rij 'standaard' ontbreekt in tabel verzendpauze; voeg haar weer toe", fout.getMessage());
        } finally {
            QuarkusTransaction.rollback();
        }
    }

    // De rest van een batch kan nog falen nadat de pauze begon; dat mag de wachttijd niet verdubbelen.
    @Test
    void registreerSysteemfout_vanEenTaakVanVoorDePauze_laatDePauzeStaan() {
        faal(3);
        OffsetDateTime tot = VerzendpauzeFixtures.gepauzeerdTot();
        clock.zet(clock.instant().plusSeconds(10));

        faal(2);

        assertPauzeTot(tot);
        assertEquals(3, VerzendpauzeFixtures.systeemfouten());
    }

    @Test
    void registreerVerstuurd_zetDeTellerOpNulEnHeftDePauzeOp() {
        faal(3);

        verzendpauze.registreerVerstuurd();

        assertEquals(0, VerzendpauzeFixtures.systeemfouten());
        assertNull(VerzendpauzeFixtures.gepauzeerdTot());
        assertEquals(0, pauzeMetriek());
    }

    // De uitkomst van de taak staat al vast; een fout in de administratie mag die niet veranderen.
    @Test
    void registreren_databaseFaalt_gooitNiet() {
        doThrow(new IllegalStateException("database weg"))
                .when(verzendpauzeRepository)
                .herstel(any());
        doThrow(new IllegalStateException("database weg"))
                .when(verzendpauzeRepository)
                .vergrendel(any());

        assertDoesNotThrow(() -> verzendpauze.registreerVerstuurd());
        assertDoesNotThrow(() -> verzendpauze.registreerSysteemfout(gewoneTaak()));
    }

    @ParameterizedTest
    @EnumSource(TaakSoort.class)
    void claim_tijdensDePauze_levertAlleenTakenDieNotifyNLNietAanroepen(TaakSoort soort) {
        faal(3);
        plan(soort, 1);

        List<Taak> geclaimd = taakClaimer.claim(soort, 10);

        boolean roeptNotifyNLAan = soort == TaakSoort.VERZENDEN || soort == TaakSoort.RECONCILIEREN;
        assertEquals(roeptNotifyNLAan ? 0 : 1, geclaimd.size());
    }

    @Test
    void claim_tijdensDePauze_kostGeenBudget() {
        plan(TaakSoort.VERZENDEN, 1);
        faal(3);

        taakClaimer.claim(TaakSoort.VERZENDEN, 10);
        verzendpauze.registreerVerstuurd();

        // %test: 20 tokens, waarvan 5 gereserveerd voor de navraag.
        plan(TaakSoort.VERZENDEN, 19);
        assertEquals(15, taakClaimer.claim(TaakSoort.VERZENDEN, 20).size());
    }

    // De tweede claimer staat voor een andere pod: eigen objecten, dezelfde database.
    @Test
    void claim_naDePauze_geeftEenPodEenProefEnDeAnderNiets() {
        plan(TaakSoort.VERZENDEN, 5);
        faal(3);
        TaakClaimer anderePod = anderePod();
        assertTrue(anderePod.claim(TaakSoort.VERZENDEN, 10).isEmpty(), "ziet dezelfde pauze");
        naDePauze();

        List<Taak> proef = taakClaimer.claim(TaakSoort.VERZENDEN, 10);

        assertEquals(1, proef.size());
        assertNotNull(proef.getFirst().getEindeProefPeriode());
        assertTrue(anderePod.claim(TaakSoort.VERZENDEN, 10).isEmpty());
        assertTrue(anderePod.claim(TaakSoort.RECONCILIEREN, 10).isEmpty());
    }

    @Test
    void claim_gelijktijdigNaDePauze_levertPreciesEenProef() throws Exception {
        plan(TaakSoort.VERZENDEN, 8);
        faal(3);
        naDePauze();
        int pods = 4;
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newFixedThreadPool(pods)) {
            List<Future<Integer>> rondes = new ArrayList<>();

            for (int i = 0; i < pods; i++) {
                TaakClaimer pod = anderePod();
                rondes.add(executor.submit(() -> {
                    start.await();

                    return pod.claim(TaakSoort.VERZENDEN, 10).size();
                }));
            }

            start.countDown();
            int totaal = 0;

            for (Future<Integer> ronde : rondes) {
                totaal += ronde.get(30, TimeUnit.SECONDS);
            }

            assertEquals(1, totaal);
        }
    }

    @Test
    void proefSlaagt_laatDeVolgendeClaimWeerEenBatchNemen() {
        plan(TaakSoort.VERZENDEN, 5);
        faal(3);
        Taak proef = startProef();

        verzendpauze.registreerVerstuurd();
        taakClaimer.sluitProefAf(proef);

        assertEquals(4, anderePod().claim(TaakSoort.VERZENDEN, 10).size());
    }

    // De reeks begint op 1 minuut en verdubbelt per mislukte proef: de elfde haalt de grens van een dag.
    @ParameterizedTest
    @CsvSource({"1, 2", "2, 4", "3, 8", "10, 1024", "11, 1440", "40, 1440", "70, 1440"})
    void proefFaalt_verdubbeltDePauzeTotEenDag(int eerdereProeven, long verwachteMinuten) {
        plan(TaakSoort.VERZENDEN, 1);
        VerzendpauzeFixtures.zet(3 + eerdereProeven - 1, clock.nu().minusSeconds(1));
        Taak proef = taakClaimer.claim(TaakSoort.VERZENDEN, 10).getFirst();

        verzendpauze.registreerSysteemfout(proef);
        taakClaimer.sluitProefAf(proef);

        assertPauzeTot(clock.nu().plusMinutes(verwachteMinuten));
    }

    // Een late systeemfout van voor de pauze is niet de uitkomst van de lopende proef.
    @Test
    void systeemfoutVanEenAndereTaakTijdensDeProef_laatDeProefLopen() {
        plan(TaakSoort.VERZENDEN, 1);
        faal(3);
        Taak proef = startProef();

        faal(1);

        assertPauzeTot(proef.getEindeProefPeriode());
        assertEquals(3, VerzendpauzeFixtures.systeemfouten());
    }

    // De eerste proef duurde langer dan haar reservering; intussen loopt er een nieuwe.
    @Test
    void systeemfoutVanEenVerlopenProef_laatDeNieuweProefLopen() {
        plan(TaakSoort.VERZENDEN, 2);
        faal(3);
        Taak verlopen = startProef();
        Taak nieuw = startProef();

        verzendpauze.registreerSysteemfout(verlopen);

        assertPauzeTot(nieuw.getEindeProefPeriode());
        assertEquals(3, VerzendpauzeFixtures.systeemfouten());
    }

    // De proef eindigde zonder NotifyNL te bereiken, bijvoorbeeld op een storing van de Profielservice.
    @Test
    void proefZonderUitsluitsel_laatMeteenEenVolgendeProefToe() {
        plan(TaakSoort.VERZENDEN, 2);
        faal(3);
        Taak proef = startProef();

        taakClaimer.sluitProefAf(proef);

        assertEquals(1, taakClaimer.claim(TaakSoort.VERZENDEN, 10).size());
        assertEquals(3, VerzendpauzeFixtures.systeemfouten());
    }

    @Test
    void podMetDeProefValtUit_laatNaDeProefduurEenVolgendeToe() {
        plan(TaakSoort.VERZENDEN, 2);
        faal(3);
        Taak proef = startProef();
        clock.zet(proef.getEindeProefPeriode().minusSeconds(1).toInstant());
        assertTrue(anderePod().claim(TaakSoort.VERZENDEN, 10).isEmpty());

        clock.zet(proef.getEindeProefPeriode().toInstant());

        assertEquals(1, anderePod().claim(TaakSoort.VERZENDEN, 10).size());
    }

    @Test
    void claimVanDeProefFaalt_laatMeteenEenVolgendeToe() {
        plan(TaakSoort.VERZENDEN, 1);
        faal(3);
        naDePauze();
        doThrow(new IllegalStateException("claim mislukt"))
                .doCallRealMethod()
                .when(taakRepository)
                .claim(any(), any(), anyInt(), any(), any());

        assertThrows(IllegalStateException.class, () -> taakClaimer.claim(TaakSoort.VERZENDEN, 10));

        assertEquals(1, taakClaimer.claim(TaakSoort.VERZENDEN, 10).size());
    }

    @Test
    void claimVanDeProefLevertNiets_laatMeteenEenVolgendeToe() {
        plan(TaakSoort.VERZENDEN, 1);
        faal(3);
        naDePauze();
        doReturn(List.of()).doCallRealMethod().when(taakRepository).claim(any(), any(), anyInt(), any(), any());

        assertTrue(taakClaimer.claim(TaakSoort.VERZENDEN, 10).isEmpty());

        assertEquals(1, taakClaimer.claim(TaakSoort.VERZENDEN, 10).size());
    }

    // Een geslaagde navraag heft de pauze niet op, dus de verzending gaat voor.
    @Test
    void claim_navraagNaDePauzeTerwijlEenVerzendingWacht_laatDeProefAanDeVerzending() {
        plan(TaakSoort.RECONCILIEREN, 1);
        plan(TaakSoort.VERZENDEN, 1);
        faal(3);
        naDePauze();

        assertTrue(taakClaimer.claim(TaakSoort.RECONCILIEREN, 10).isEmpty());
        assertEquals(1, taakClaimer.claim(TaakSoort.VERZENDEN, 10).size());
    }

    @Test
    void claim_navraagNaDePauzeZonderWachtendeVerzending_isDeProef() {
        plan(TaakSoort.RECONCILIEREN, 2);
        faal(3);
        naDePauze();

        List<Taak> geclaimd = taakClaimer.claim(TaakSoort.RECONCILIEREN, 10);

        assertEquals(1, geclaimd.size());
        assertNotNull(geclaimd.getFirst().getEindeProefPeriode());
    }

    // Zonder token start er geen proef; de pauze blijft verstreken zodat het volgende tijdvak haar geeft.
    @Test
    void budgetOpNaDePauze_startGeenProef() {
        plan(TaakSoort.VERZENDEN, 1);
        faal(3);
        naDePauze();
        OffsetDateTime tot = VerzendpauzeFixtures.gepauzeerdTot();
        QuarkusTransaction.requiringNew()
                .run(() ->
                        TaakFixtures.voegBudgetrijToe(entityManager, clock.nu().truncatedTo(ChronoUnit.MINUTES), 0));

        assertTrue(taakClaimer.claim(TaakSoort.VERZENDEN, 10).isEmpty());

        assertPauzeTot(tot);
    }

    @Test
    void moetWachten_alleenVoorEenGewoneTaakDieNotifyNLAanroept() {
        plan(TaakSoort.VERZENDEN, 2);
        Taak eerder = taakClaimer.claim(TaakSoort.VERZENDEN, 1).getFirst();
        assertFalse(taakClaimer.moetWachten(eerder), "geen pauze");
        faal(3);

        Taak proef = startProef();

        assertTrue(taakClaimer.moetWachten(eerder));
        assertFalse(taakClaimer.moetWachten(proef));
        assertFalse(taakClaimer.moetWachten(new Taak(TaakSoort.WISSEN, null, null, clock.nu(), null, null)));
    }

    private void faal(int keer) {
        for (int i = 0; i < keer; i++) {
            verzendpauze.registreerSysteemfout(gewoneTaak());
        }
    }

    private Taak gewoneTaak() {
        return gewoneTaak(TaakSoort.VERZENDEN);
    }

    private Taak gewoneTaak(TaakSoort soort) {
        return new Taak(soort, NotificatieFixtures.DV_ID, null, clock.nu(), null, null);
    }

    private Taak startProef() {
        naDePauze();

        return taakClaimer.claim(TaakSoort.VERZENDEN, 10).getFirst();
    }

    private void naDePauze() {
        clock.zet(VerzendpauzeFixtures.gepauzeerdTot().toInstant());
    }

    private TaakClaimer anderePod() {
        return new TaakClaimer(
                taakRepository,
                verzendbudget,
                new Verzendpauze(
                        verzendpauzeRepository, clock, new SimpleMeterRegistry(), notifyConfig, TestConfig.taak()),
                clock,
                TestConfig.taak());
    }

    private void plan(TaakSoort soort, int aantal) {
        QuarkusTransaction.requiringNew().run(() -> {
            for (int i = 0; i < aantal; i++) {
                taakRepository.persist(new Taak(
                        soort, NotificatieFixtures.DV_ID, null, clock.nu().minus(Duration.ofMinutes(1)), null, null));
            }
        });
    }

    private static void assertPauzeTot(OffsetDateTime verwacht) {
        assertEquals(verwacht.toInstant(), VerzendpauzeFixtures.gepauzeerdTot().toInstant());
    }

    private double pauzeMetriek() {
        return meterRegistry.get("nmc.notify.pauze").gauge().value();
    }

    private double systeemfoutenMetriek() {
        return meterRegistry.get("nmc.notify.systeemfouten").counter().count();
    }
}
