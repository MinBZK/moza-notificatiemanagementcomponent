package nl.rijksoverheid.moz.nmc.service.taak;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import nl.rijksoverheid.moz.nmc.config.TaakConfig;
import nl.rijksoverheid.moz.nmc.domain.BudgetDoel;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.domain.TaakStatus;
import nl.rijksoverheid.moz.nmc.domain.Taak_;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

// %test: 20 tokens per minuut, 10 gereserveerd voor het verzenden en 5 voor de navraag, lease 2m.
@QuarkusTest
class TaakClaimerTest {

    private static final UUID TWEEDE_DV = UUID.fromString("00000000-0000-4000-8000-000000000002");

    // Vast tijdvak voor het verzendbudget, zodat een test niet over een minuutgrens heen twee budgetten ziet.
    @InjectMock
    Clock clock;

    @Inject
    TaakClaimer taakClaimer;

    @Inject
    Verzendbudget verzendbudget;

    @Inject
    Verzendpauze verzendpauze;

    @InjectSpy
    TaakRepository taakRepository;

    @Inject
    EntityManager entityManager;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(Instant.parse("2030-01-01T10:00:30Z"));
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        TestDatabase.leeg();
        QuarkusTransaction.requiringNew().run(() -> {
            TaakFixtures.voegDienstverlenerToe(entityManager, TWEEDE_DV, "00000000000000000002", "Tweede");
        });
    }

    @Test
    void claim_neemtAlleenTakenDieAanDeBeurtZijn_oudsteEerst() {
        UUID later = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().plusHours(1));
        UUID oud = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusHours(2));
        UUID recent = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));

        List<Taak> geclaimd = taakClaimer.claim(TaakSoort.ONDERHOUD, 10);

        assertEquals(List.of(oud, recent), geclaimd.stream().map(Taak::getId).toList());
        assertEquals(1, geclaimd.getFirst().getClaimEpoch());
        assertTrue(geclaimd.getFirst().getLeaseTot().isAfter(nu().plusMinutes(1)));
        assertNull(zoek(later).getLeaseTot());
    }

    @Test
    void claim_geclaimdeTaak_isNietOpnieuwTeClaimenZolangDeLeaseLoopt() {
        plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));

        assertEquals(1, taakClaimer.claim(TaakSoort.ONDERHOUD, 10).size());
        assertEquals(0, taakClaimer.claim(TaakSoort.ONDERHOUD, 10).size());
    }

    // Een verlopen lease betekent dat de worker is uitgevallen; de taak gaat naar de volgende claim,
    // met een hoger epoch zodat de oude worker niets meer kan afronden.
    @Test
    void claim_verlopenLease_leidtTotHerclaimMetHogerEpoch() {
        UUID id = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        Taak eerste = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();
        laatLeaseVerlopen(id);

        Taak tweede = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();

        assertEquals(id, tweede.getId());
        assertEquals(eerste.getClaimEpoch() + 1, tweede.getClaimEpoch());
        assertThrows(TaakVerlorenException.class, () -> taakClaimer.rondAf(eerste));
        assertEquals(TaakStatus.OPEN, zoek(id).getStatus(), "de oude worker mocht de taak niet afronden");
        taakClaimer.rondAf(tweede);
        assertTrue(taakRepository.zoek(TaakSoort.ONDERHOUD, id).isEmpty());
    }

    // De epochtoets geldt voor elke schrijfactie, ook in de transactie van een handler: de exceptie
    // laat die transactie terugrollen.
    @Test
    void rondAf_binnenEenTransactieMetVerlorenLease_rolDeTransactieTerug() {
        UUID id = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        Taak eerste = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();
        laatLeaseVerlopen(id);
        taakClaimer.claim(TaakSoort.ONDERHOUD, 10);
        UUID markering = UUID.randomUUID();

        assertThrows(
                TaakVerlorenException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    TaakFixtures.voegDienstverlenerToe(entityManager, markering, "markering00000000001", "markering");
                    taakClaimer.rondAf(eerste);
                }));

        assertEquals(
                0,
                QuarkusTransaction.requiringNew().call(() -> TaakFixtures.telDienstverleners(entityManager, markering)),
                "het werk in dezelfde transactie is teruggerold");
    }

    @Test
    void stelUit_metEnZonderPoging_zetDueLaatDeLeaseLosEnTeltAlleenAlsGevraagd() {
        UUID id = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        Taak taak = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();
        OffsetDateTime straks = nu().plusMinutes(10).truncatedTo(java.time.temporal.ChronoUnit.MICROS);

        taakClaimer.stelUit(taak, straks, false);
        Taak naEersteUitstel = zoek(id);
        assertEquals(straks.toInstant(), naEersteUitstel.getDue().toInstant());
        assertNull(naEersteUitstel.getLeaseTot());
        assertEquals(0, naEersteUitstel.getPogingen());

        taakClaimer.stelUit(taak, straks, true);
        assertEquals(1, zoek(id).getPogingen());
    }

    @Test
    void markeerMislukt_zetStatusEnHoudtDeTaakUitDeClaim() {
        UUID id = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        Taak taak = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();

        taakClaimer.markeerMislukt(taak);

        assertEquals(TaakStatus.MISLUKT, zoek(id).getStatus());
        laatLeaseVerlopen(id);
        assertEquals(0, taakClaimer.claim(TaakSoort.ONDERHOUD, 10).size());
        assertEquals(1, taakRepository.telMetStatus(TaakSoort.ONDERHOUD, TaakStatus.MISLUKT));
    }

    @Test
    void verleng_zetDeLeaseVerderVooruit() {
        UUID id = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        Taak taak = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();
        QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.zetLeaseTot(entityManager, TaakSoort.ONDERHOUD, id, nu().plusSeconds(5)));

        taakClaimer.verleng(taak);

        assertTrue(zoek(id).getLeaseTot().isAfter(nu().plusMinutes(1)));
    }

    static Stream<Arguments> schrijfacties() {
        OffsetDateTime straks = OffsetDateTime.parse("2030-01-01T11:00:00Z");

        return Stream.of(
                arguments("verleng", (BiConsumer<TaakClaimer, Taak>) TaakClaimer::verleng),
                arguments("eisClaim", (BiConsumer<TaakClaimer, Taak>) TaakClaimer::eisClaim),
                arguments("rondAf", (BiConsumer<TaakClaimer, Taak>) TaakClaimer::rondAf),
                arguments("stelUit", (BiConsumer<TaakClaimer, Taak>)
                        (claimer, taak) -> claimer.stelUit(taak, straks, true)),
                arguments("herplanNaSucces", (BiConsumer<TaakClaimer, Taak>)
                        (claimer, taak) -> claimer.herplanNaSucces(taak, straks)),
                arguments("markeerMislukt", (BiConsumer<TaakClaimer, Taak>) TaakClaimer::markeerMislukt));
    }

    // Elke schrijfactie op een geclaimde taak toetst het claim-epoch: een worker die zijn claim kwijt
    // is, verandert niets aan de rij van de nieuwe eigenaar.
    @ParameterizedTest(name = "{0}")
    @MethodSource("schrijfacties")
    void schrijfactie_naEenClaimDoorEenAndereWorker_gooitTaakVerlorenExceptionEnVerandertNiets(
            String naam, BiConsumer<TaakClaimer, Taak> schrijfactie) {
        UUID id = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        Taak taak = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();
        QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.claimDoorAndereWorker(entityManager, TaakSoort.ONDERHOUD, id));
        Taak voor = zoek(id);

        assertThrows(
                TaakVerlorenException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> schrijfactie.accept(taakClaimer, taak)));

        Taak na = zoek(id);
        assertEquals(TaakStatus.OPEN, na.getStatus());
        assertEquals(voor.getDue().toInstant(), na.getDue().toInstant());
        assertEquals(voor.getLeaseTot().toInstant(), na.getLeaseTot().toInstant());
        assertEquals(0, na.getPogingen());
        assertEquals(voor.getClaimEpoch(), na.getClaimEpoch());
    }

    // Twee workers op dezelfde achterstand krijgen elk een deel en nooit dezelfde taak.
    @Test
    void claim_tweeGelijktijdigeWorkers_claimenNooitDezelfdeTaak() throws Exception {
        for (int i = 0; i < 20; i++) {
            plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        }
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);

        try {
            List<Future<List<Taak>>> resultaten = new ArrayList<>();

            for (int w = 0; w < 2; w++) {
                resultaten.add(workers.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);

                    return taakClaimer.claim(TaakSoort.ONDERHOUD, 20);
                }));
            }

            start.countDown();
            Set<UUID> gezien = new HashSet<>();
            int totaal = 0;

            for (Future<List<Taak>> resultaat : resultaten) {
                for (Taak taak : resultaat.get(20, TimeUnit.SECONDS)) {
                    assertTrue(gezien.add(taak.getId()), "taak " + taak.getId() + " is twee keer geclaimd");
                    totaal++;
                }
            }

            assertEquals(20, totaal);
        } finally {
            workers.shutdownNow();
        }
    }

    // Een rij die een andere transactie vergrendeld houdt, wordt overgeslagen in plaats van afgewacht.
    @Test
    void claim_vergrendeldeTaak_wordtOvergeslagenZonderTeWachten() throws Exception {
        UUID vergrendeld = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(2));
        UUID vrij = plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        CountDownLatch vast = new CountDownLatch(1);
        CountDownLatch los = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);

        try {
            Future<?> houder =
                    threads.submit(() -> QuarkusTransaction.requiringNew().run(() -> {
                        TaakFixtures.vergrendel(entityManager, TaakSoort.ONDERHOUD, vergrendeld);
                        vast.countDown();
                        try {
                            los.await(20, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }));
            assertTrue(vast.await(10, TimeUnit.SECONDS));

            List<Taak> geclaimd = threads.submit(() -> taakClaimer.claim(TaakSoort.ONDERHOUD, 10))
                    .get(5, TimeUnit.SECONDS);

            assertEquals(List.of(vrij), geclaimd.stream().map(Taak::getId).toList());
            los.countDown();
            houder.get(10, TimeUnit.SECONDS);
        } finally {
            los.countDown();
            threads.shutdownNow();
        }
    }

    // De batch wordt over de dienstverleners met werk verdeeld, zodat een piek van de ene de andere
    // niet blokkeert.
    @Test
    void claim_meerdereDienstverleners_verdeeltDeBatch() {
        for (int i = 0; i < 5; i++) {
            plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusHours(2));
            plan(TaakSoort.ONDERHOUD, TWEEDE_DV, nu().minusMinutes(1));
        }

        List<Taak> geclaimd = taakClaimer.claim(TaakSoort.ONDERHOUD, 4);

        assertEquals(4, geclaimd.size());
        assertEquals(
                2,
                geclaimd.stream()
                        .filter(t -> NotificatieFixtures.DV_ID.equals(t.getDvId()))
                        .count());
        assertEquals(
                2, geclaimd.stream().filter(t -> TWEEDE_DV.equals(t.getDvId())).count());
    }

    // Een dienstverlener met weinig werk laat zijn aandeel niet ongebruikt: de rest gaat naar wie meer heeft.
    @Test
    void claim_dienstverlenerMetWeinigWerk_geeftZijnAandeelDoor() {
        plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusHours(2));

        for (int i = 0; i < 10; i++) {
            plan(TaakSoort.ONDERHOUD, TWEEDE_DV, nu().minusMinutes(1));
        }

        List<Taak> geclaimd = taakClaimer.claim(TaakSoort.ONDERHOUD, 6);

        assertEquals(6, geclaimd.size());
        assertEquals(
                1,
                geclaimd.stream()
                        .filter(t -> NotificatieFixtures.DV_ID.equals(t.getDvId()))
                        .count());
        assertEquals(
                5, geclaimd.stream().filter(t -> TWEEDE_DV.equals(t.getDvId())).count());
        assertEquals(6, geclaimd.stream().map(Taak::getId).distinct().count(), "geen taak twee keer geclaimd");
    }

    // Meer dienstverleners dan plek in de batch: de dienstverlener die het langst wacht gaat voor.
    @Test
    void claim_minderPlekDanDienstverleners_geeftVoorrangAanWieHetLangstWacht() {
        plan(TaakSoort.ONDERHOUD, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        plan(TaakSoort.ONDERHOUD, TWEEDE_DV, nu().minusHours(3));

        List<Taak> geclaimd = taakClaimer.claim(TaakSoort.ONDERHOUD, 1);

        assertEquals(List.of(TWEEDE_DV), geclaimd.stream().map(Taak::getDvId).toList());
    }

    @Test
    void claim_takenPerSysteem_claimtZonderDienstverlener() {
        UUID id = plan(TaakSoort.ONDERHOUD, null, nu().minusMinutes(1));

        List<Taak> geclaimd = taakClaimer.claim(TaakSoort.ONDERHOUD, 10);

        assertEquals(List.of(id), geclaimd.stream().map(Taak::getId).toList());
        assertNull(geclaimd.getFirst().getDvId());
    }

    @Test
    void claim_zonderWerk_geeftLegeLijst() {
        assertEquals(List.of(), taakClaimer.claim(TaakSoort.WISSEN, 10));
    }

    // Verzenden claimt tegen het budget: 20 tokens min 5 voor de navraag, en niet meer. Een uitgeput
    // budget stelt de claim uit zonder dat een taak wordt aangeraakt.
    @Test
    void claim_verzenden_isBegrensdDoorHetVerzendbudget() {
        for (int i = 0; i < 30; i++) {
            plan(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        }

        assertEquals(15, taakClaimer.claim(TaakSoort.VERZENDEN, 100).size());
        assertEquals(0, taakClaimer.claim(TaakSoort.VERZENDEN, 100).size(), "budget voor dit tijdvak is op");
        assertEquals(
                15,
                taakRepository.count(
                        Taak_.TAAK_SOORT + " = ?1 AND " + Taak_.LEASE_TOT + " IS NULL AND " + Taak_.POGINGEN + " = 0",
                        TaakSoort.VERZENDEN),
                "de niet-geclaimde taken zijn onaangeraakt");
    }

    // Wat wel uit het budget kwam maar niet nodig was, gaat terug: drie taken kosten drie tokens.
    @Test
    void claim_verzenden_geeftOngebruikteTokensTerug() {
        for (int i = 0; i < 3; i++) {
            plan(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        }

        assertEquals(3, taakClaimer.claim(TaakSoort.VERZENDEN, 100).size());

        int tokens = QuarkusTransaction.requiringNew().call(() -> TaakFixtures.tokens(entityManager));
        assertEquals(17, tokens);
    }

    // Alle pods delen de rij van het verzendbudget voor verzenden en navraag. Tijdens het claimen van de
    // taken moet een andere pod hem kunnen vergrendelen; NOWAIT faalt direct als dat niet kan.
    @Test
    void claim_tijdensHetClaimenVanVerzendtaken_isHetVerzendbudgetNietVergrendeld() {
        plan(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        List<Integer> tokensTijdensClaim = new ArrayList<>();
        doAnswer(aanroep -> {
                    tokensTijdensClaim.add(QuarkusTransaction.requiringNew().call(() -> (Integer) entityManager
                            .createNativeQuery("SELECT tokens FROM verzendbudget FOR UPDATE NOWAIT")
                            .getSingleResult()));

                    return aanroep.callRealMethod();
                })
                .when(taakRepository)
                .claim(any(), any(), anyInt(), any(), any());

        assertEquals(1, taakClaimer.claim(TaakSoort.VERZENDEN, 10).size());

        assertEquals(List.of(10), tokensTijdensClaim, "de tien gevraagde tokens zijn al genomen en vastgelegd");
        assertEquals(19, QuarkusTransaction.requiringNew().call(() -> TaakFixtures.tokens(entityManager)));
    }

    // De tokens zijn al vastgelegd voordat de taken geclaimd worden; mislukt het claimen, dan gaan ze terug.
    @Test
    void claim_claimenVanVerzendtakenFaalt_geeftDeTokensTerug() {
        plan(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        doThrow(new IllegalStateException("gesimuleerde fout"))
                .when(taakRepository)
                .claim(any(), any(), anyInt(), any(), any());

        assertThrows(IllegalStateException.class, () -> taakClaimer.claim(TaakSoort.VERZENDEN, 10));

        assertEquals(20, QuarkusTransaction.requiringNew().call(() -> TaakFixtures.tokens(entityManager)));
    }

    // Het aanhangen van een eventpartitie mag vijf minuten duren; met de gewone lease van 2m zou een
    // tweede pod de onderhoudstaak intussen claimen.
    @Test
    void claim_onderhoud_krijgtEenLeaseLangerDanHetAanhangenVanEenPartitie() {
        UUID onderhoud = plan(TaakSoort.ONDERHOUD, null, nu().minusMinutes(1));
        UUID wissen = plan(TaakSoort.WISSEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));

        Taak taak = taakClaimer.claim(TaakSoort.ONDERHOUD, 10).getFirst();
        taakClaimer.claim(TaakSoort.WISSEN, 10);

        assertEquals(
                nu().plusMinutes(6).toInstant(), zoek(onderhoud).getLeaseTot().toInstant());
        assertEquals(
                nu().plusMinutes(2).toInstant(),
                LeesHelper.taak(TaakSoort.WISSEN, wissen)
                        .orElseThrow()
                        .getLeaseTot()
                        .toInstant());

        QuarkusTransaction.requiringNew()
                .run(() ->
                        TaakFixtures.zetLeaseTot(entityManager, TaakSoort.ONDERHOUD, onderhoud, nu().plusSeconds(5)));
        taakClaimer.verleng(taak);

        assertEquals(
                nu().plusMinutes(6).toInstant(), zoek(onderhoud).getLeaseTot().toInstant());
    }

    // Een geconfigureerde lease die al minstens zo lang is als die van het onderhoud, blijft staan.
    @ParameterizedTest
    @ValueSource(ints = {6, 10})
    void claim_onderhoudMetEenLangereLease_houdtDeGeconfigureerdeLease(int minuten) {
        TaakConfig config = TestConfig.taak();
        when(config.lease()).thenReturn(Duration.ofMinutes(minuten));
        TaakClaimer claimer = new TaakClaimer(taakRepository, verzendbudget, verzendpauze, clock, config);
        UUID onderhoud = plan(TaakSoort.ONDERHOUD, null, nu().minusMinutes(1));

        claimer.claim(TaakSoort.ONDERHOUD, 10);

        assertEquals(
                nu().plusMinutes(minuten).toInstant(),
                zoek(onderhoud).getLeaseTot().toInstant());
    }

    // De taken zijn al geclaimd als het teruggeven van de ongebruikte tokens faalt; de claim gaat door.
    @Test
    void claim_teruggevenVanOngebruikteTokensFaalt_levertDeGeclaimdeTaken() {
        Verzendbudget budget = budgetDatNietTerugneemt();
        UUID id = plan(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));

        List<Taak> geclaimd = new TaakClaimer(taakRepository, budget, verzendpauze, clock, TestConfig.taak())
                .claim(TaakSoort.VERZENDEN, 10);

        assertEquals(List.of(id), geclaimd.stream().map(Taak::getId).toList());
        verify(budget).geefTerug(any(), eq(9));
    }

    // Faalt na een mislukte claim ook het teruggeven, dan komt de fout van de claim boven, niet die van het budget.
    @Test
    void claim_claimEnTeruggevenFalen_gooitDeFoutVanDeClaim() {
        Verzendbudget budget = budgetDatNietTerugneemt();
        plan(TaakSoort.VERZENDEN, NotificatieFixtures.DV_ID, nu().minusMinutes(1));
        doThrow(new IllegalStateException("claim mislukt"))
                .when(taakRepository)
                .claim(any(), any(), anyInt(), any(), any());
        TaakClaimer claimer = new TaakClaimer(taakRepository, budget, verzendpauze, clock, TestConfig.taak());

        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> claimer.claim(TaakSoort.VERZENDEN, 10));

        assertEquals("claim mislukt", fout.getMessage());
        verify(budget).geefTerug(any(), eq(10));
    }

    private Verzendbudget budgetDatNietTerugneemt() {
        Verzendbudget budget = mock(Verzendbudget.class);
        Verzendbudget.Genomen genomen = new Verzendbudget.Genomen(10, nu(), BudgetDoel.VERZENDEN, 0);
        when(budget.neem(BudgetDoel.VERZENDEN, 10)).thenReturn(genomen);
        doThrow(new IllegalStateException("budget weg")).when(budget).geefTerug(any(), anyInt());

        return budget;
    }

    private UUID plan(TaakSoort taakSoort, UUID dvId, OffsetDateTime due) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Taak taak = new Taak(taakSoort, dvId, null, due, "trace-" + UUID.randomUUID(), Map.of("k", "v"));
            taakRepository.persist(taak);

            return taak.getId();
        });
    }

    private Taak zoek(UUID id) {
        return LeesHelper.taak(TaakSoort.ONDERHOUD, id).orElseThrow();
    }

    private void laatLeaseVerlopen(UUID id) {
        QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.zetLeaseTot(entityManager, TaakSoort.ONDERHOUD, id, nu().minusSeconds(1)));
    }

    private OffsetDateTime nu() {
        return OffsetDateTime.now(clock);
    }
}
