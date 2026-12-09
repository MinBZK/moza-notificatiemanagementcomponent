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
import java.util.Map;
import java.util.Optional;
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

    @Test
    void controleer_enigeVersieGewraptMetAndereKek_gooitIllegalStateException() {
        UUID id = opgeslagen(andereKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(
                fout.getMessage().startsWith("nmc.kek.versie.2 past niet bij de sleutel van notificatie " + id),
                fout.getMessage());
    }

    // De laagste versie klopt niet, de hogere wel: de controle stopt niet bij de eerste versie die opengaat.
    // De rij onder versie 2 heeft het kleinste id, zodat een volgorde op alleen het id versie 1 overslaat.
    @Test
    void controleer_laagsteVersieGewraptMetAndereKek_gooitIllegalStateException() {
        opgeslagenMetId(HOOG_ID, andereKek(1));
        opgeslagenMetId(LAAG_ID, juisteKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(
                fout.getMessage().startsWith("nmc.kek.versie.1 past niet bij de sleutel van notificatie " + HOOG_ID),
                fout.getMessage());
    }

    @Test
    void eersteSleutelBovenKekVersie_meerdereVersies_geeftPerAanroepDeVolgendeVersie() {
        opgeslagenMetId(HOOG_ID, juisteKek(1));
        opgeslagenMetId(MIDDEN_ID, juisteKek(2));
        opgeslagenMetId(LAAG_ID, juisteKek(2));

        GewrapteSleutel eerste = eersteSleutelBoven(0).orElseThrow();
        GewrapteSleutel tweede = eersteSleutelBoven(1).orElseThrow();

        assertEquals(1, eerste.kekVersie());
        assertEquals(HOOG_ID, eerste.notificatieId());
        assertEquals(2, tweede.kekVersie());
        assertEquals(LAAG_ID, tweede.notificatieId());
        assertTrue(eersteSleutelBoven(2).isEmpty());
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
        QuarkusTransaction.requiringNew().run(() -> {
            VersleuteldeGegevens gegevens = beheer.versleutel(id, ONTVANGER, Map.of());
            NotificatieFixtures.voegNotificatieToe(entityManager, id, NotificatieStatus.AANGENOMEN, null);
            notificatieRepository.zetSleutel(id, gegevens.sleutelGewrapt(), gegevens.kekVersie());
        });
    }

    private Optional<GewrapteSleutel> eersteSleutelBoven(int kekVersie) {
        return QuarkusTransaction.requiringNew()
                .call(() -> notificatieRepository.eersteSleutelBovenKekVersie(kekVersie));
    }

    private static Sleutelbeheer juisteKek(int versie) {
        return SleutelFixtures.sleutelbeheer(versie, Map.of(1, TEST_KEK_1, 2, TEST_KEK_2));
    }

    private static Sleutelbeheer andereKek(int versie) {
        return SleutelFixtures.sleutelbeheer(versie, Map.of(versie, SleutelFixtures.KEK_1));
    }

    private UUID opgeslagen(Sleutelbeheer beheer) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Notificatie notificatie = new Notificatie(NotificatieFixtures.DV_ID, OffsetDateTime.now());
            notificatie.bewaarVersleuteldeGegevens(
                    beheer.versleutel(notificatie.getId(), ONTVANGER, Map.of("naam", "Voorbeeld BV")));
            overgangsfunctie.neemAan(notificatie);

            return notificatie.getId();
        });
    }
}
