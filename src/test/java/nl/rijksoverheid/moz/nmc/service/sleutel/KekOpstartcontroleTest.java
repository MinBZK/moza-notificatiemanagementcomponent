package nl.rijksoverheid.moz.nmc.service.sleutel;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.repository.GewrapteSleutel;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.SleutelFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// %test: KEK-versie 1 en 2 geconfigureerd, 2 is de huidige.
@QuarkusTest
class KekOpstartcontroleTest {

    // base64 van "test-kek-niet-voor-productie-001" en "-002": versie 1 en 2 uit de testconfiguratie.
    private static final String TEST_KEK_1 = "dGVzdC1rZWstbmlldC12b29yLXByb2R1Y3RpZS0wMDE=";
    private static final String TEST_KEK_2 = "dGVzdC1rZWstbmlldC12b29yLXByb2R1Y3RpZS0wMDI=";
    private static final Ontvanger ONTVANGER = Ontvanger.email("burger@example.nl");
    private static final UUID LAAG_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MIDDEN_ID = UUID.fromString("80000000-0000-4000-8000-000000000001");
    private static final UUID HOOG_ID = UUID.fromString("ffffffff-0000-4000-8000-000000000001");
    private static final UUID ID_1 = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID ID_2 = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID ID_3 = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID ID_4 = UUID.fromString("40000000-0000-4000-8000-000000000001");

    @Inject
    KekOpstartcontrole kekOpstartcontrole;

    @Inject
    Overgangsfunctie overgangsfunctie;

    @Inject
    NotificatieRepository notificatieRepository;

    @Inject
    EntityManager entityManager;

    @BeforeEach
    void setUp() {
        TestDatabase.leeg();
    }

    // Andere testklassen delen de database en mogen geen rij met een vreemde sleutel aantreffen.
    @AfterEach
    void ruimOp() {
        TestDatabase.leeg();
    }

    @Test
    void controleer_legeDatabase_slaagt() {
        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    @Test
    void controleer_sleutelsOnderElkeGeconfigureerdeVersie_slaagt() {
        opgeslagen(juisteKek(1));
        opgeslagen(juisteKek(2));
        opgeslagen(juisteKek(2));

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    // De test roept controleer() zelf aan; zonder deze annotatie draait hij bij het opstarten niet.
    @Test
    void controleer_draaitBijHetAanmakenVanDeBean() throws NoSuchMethodException {
        assertTrue(KekOpstartcontrole.class.getDeclaredMethod("controleer").isAnnotationPresent(PostConstruct.class));
    }

    @Test
    void controleer_gewisteSleutel_teltNietMee() {
        UUID id = opgeslagen(andereKek(2));
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.wisSleutel(id));

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    // Wissen zet ook de KEK-versie op leeg; hier blijft die staan, zodat alleen het filter op de sleutel
    // de rij buiten de controle houdt.
    @Test
    void controleer_rijMetKekVersieZonderSleutel_teltNietMee() {
        UUID id = opgeslagen(andereKek(2));
        QuarkusTransaction.requiringNew().run(() -> NotificatieFixtures.wisAlleenSleutel(entityManager, id));

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    // Versie 2 is in %test de huidige: met een verkeerde huidige KEK zou de pod sleutels bederven.
    @Test
    void controleer_enigeSleutelOnderHuidigeVersieGaatNietOpen_gooitIllegalStateException() {
        UUID id = opgeslagen(andereKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(
                fout.getMessage().startsWith("nmc.kek.versie.2 past niet bij de sleutel van notificatie " + id),
                fout.getMessage());
    }

    // Eén rij onder een oudere versie is niet van een verkeerde KEK te onderscheiden en raakt alleen die rij.
    @Test
    void controleer_enigeSleutelOnderOudereVersieGaatNietOpen_slaagt() {
        opgeslagen(andereKek(1));
        opgeslagen(juisteKek(2));

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    // De rij die niet opengaat heeft het laagste id, zodat de controle na een mislukte sleutel verder moet zoeken.
    @Test
    void controleer_eenVanDrieSleutelsGaatNietOpen_slaagt() {
        opgeslagenMetId(ID_1, andereKek(2));
        opgeslagenMetId(ID_2, juisteKek(2));
        opgeslagenMetId(ID_3, juisteKek(2));

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    // De laagste versie klopt niet, de hogere wel: de controle stopt niet bij de eerste versie die opengaat.
    // De rij onder versie 2 heeft het kleinste id, zodat een volgorde op alleen het id versie 1 overslaat.
    @Test
    void controleer_tweeSleutelsOnderOudereVersieGaanNietOpen_gooitIllegalStateException() {
        opgeslagenMetId(MIDDEN_ID, andereKek(1));
        opgeslagenMetId(HOOG_ID, andereKek(1));
        opgeslagenMetId(LAAG_ID, juisteKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(
                fout.getMessage()
                        .startsWith("nmc.kek.versie.1 past niet bij de sleutel van notificatie " + MIDDEN_ID + ", "
                                + HOOG_ID + ":"),
                fout.getMessage());
    }

    // De controle probeert per versie drie sleutels; de vierde, die wel opengaat, komt niet aan bod.
    @Test
    void controleer_drieSleutelsGaanNietOpen_gooitIllegalStateExceptionOokAlOpentDeVierde() {
        opgeslagenMetId(ID_1, andereKek(1));
        opgeslagenMetId(ID_2, andereKek(1));
        opgeslagenMetId(ID_3, andereKek(1));
        opgeslagenMetId(ID_4, juisteKek(1));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(fout.getMessage().contains(ID_3 + ":"), fout.getMessage());
    }

    // Van een notificatie met een eindstatus is de sleutel niet meer nodig; de verzendtaak zet een rij die niet
    // opengaat zelf op technisch-mislukt, zodat hij bij de volgende start niet meer meetelt.
    @Test
    void controleer_sleutelVanNotificatieMetEindstatus_teltNietMee() {
        opgeslagenMetId(ID_1, andereKek(2), NotificatieStatus.TECHNISCH_MISLUKT);
        opgeslagenMetId(ID_2, andereKek(2), NotificatieStatus.TECHNISCH_MISLUKT);

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    @Test
    void sleutelsVanVolgendeKekVersie_meerdereVersies_geeftPerAanroepDeSleutelsVanDeVolgendeVersie() {
        opgeslagenMetId(HOOG_ID, juisteKek(1));
        opgeslagenMetId(MIDDEN_ID, juisteKek(2));
        opgeslagenMetId(LAAG_ID, juisteKek(2));

        List<GewrapteSleutel> eerste = sleutelsBoven(0, 3);
        List<GewrapteSleutel> tweede = sleutelsBoven(1, 3);

        assertEquals(List.of(HOOG_ID), ids(eerste));
        assertEquals(1, eerste.getFirst().kekVersie());
        assertEquals(List.of(LAAG_ID, MIDDEN_ID), ids(tweede));
        assertEquals(2, tweede.getFirst().kekVersie());
        assertEquals(List.of(), sleutelsBoven(2, 3));
        assertEquals(List.of(LAAG_ID), ids(sleutelsBoven(1, 1)));
    }

    // Een rij met eindstatus onder versie 1 laat versie 1 niet meetellen, ook niet als laagste versie.
    @Test
    void sleutelsVanVolgendeKekVersie_versieMetAlleenEindstatussen_slaatDieVersieOver() {
        opgeslagenMetId(LAAG_ID, juisteKek(1), NotificatieStatus.VERLOPEN);
        opgeslagenMetId(HOOG_ID, juisteKek(2));

        List<GewrapteSleutel> sleutels = sleutelsBoven(0, 3);

        assertEquals(List.of(HOOG_ID), ids(sleutels));
        assertEquals(2, sleutels.getFirst().kekVersie());
    }

    @Test
    void controleer_hoogsteVersieGewraptMetAndereKek_gooitIllegalStateException() {
        opgeslagen(juisteKek(1));
        opgeslagen(andereKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(fout.getMessage().startsWith("nmc.kek.versie.2 "), fout.getMessage());
    }

    @Test
    void controleer_versieNietGeconfigureerd_gooitIllegalStateException() {
        opgeslagen(juisteKek(1));
        opgeslagen(juisteKek(2));
        opgeslagen(andereKek(3));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(fout.getMessage().startsWith("nmc.kek.versie.3 is niet geconfigureerd"), fout.getMessage());
    }

    // Een rij met een gekozen id: de applicatie deelt zelf willekeurige ids uit, en de volgorde doet er hier toe.
    private void opgeslagenMetId(UUID id, Sleutelbeheer beheer) {
        opgeslagenMetId(id, beheer, NotificatieStatus.AANGENOMEN);
    }

    private void opgeslagenMetId(UUID id, Sleutelbeheer beheer, NotificatieStatus status) {
        QuarkusTransaction.requiringNew().run(() -> {
            VersleuteldeGegevens gegevens = beheer.versleutel(id, ONTVANGER, Map.of());
            NotificatieFixtures.voegNotificatieToe(
                    entityManager, id, status, status.isEindstatus() ? OffsetDateTime.now() : null);
            notificatieRepository.zetSleutel(id, gegevens.sleutelGewrapt(), gegevens.kekVersie());
        });
    }

    private List<GewrapteSleutel> sleutelsBoven(int kekVersie, int maximum) {
        return QuarkusTransaction.requiringNew()
                .call(() -> notificatieRepository.sleutelsVanVolgendeKekVersie(
                        kekVersie, List.of(NotificatieStatus.AANGENOMEN), maximum));
    }

    private static List<UUID> ids(List<GewrapteSleutel> sleutels) {
        return sleutels.stream().map(GewrapteSleutel::notificatieId).toList();
    }

    private static Sleutelbeheer juisteKek(int versie) {
        return SleutelFixtures.sleutelbeheer(versie, Map.of(1, TEST_KEK_1, 2, TEST_KEK_2));
    }

    private static Sleutelbeheer andereKek(int versie) {
        return SleutelFixtures.sleutelbeheer(versie, Map.of(versie, SleutelFixtures.KEK_1));
    }

    private UUID opgeslagen(Sleutelbeheer beheer) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Notificatie notificatie =
                    new Notificatie(NotificatieFixtures.DV_ID, UUID.randomUUID(), OffsetDateTime.now());
            notificatie.bewaarVersleuteldeGegevens(
                    beheer.versleutel(notificatie.getId(), ONTVANGER, Map.of("naam", "Voorbeeld BV")));
            overgangsfunctie.neemAan(notificatie);

            return notificatie.getId();
        });
    }
}
