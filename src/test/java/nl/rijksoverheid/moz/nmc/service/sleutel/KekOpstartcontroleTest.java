package nl.rijksoverheid.moz.nmc.service.sleutel;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.testhelper.LogVanger;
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

    @Inject
    KekOpstartcontrole kekOpstartcontrole;

    @Inject
    Overgangsfunctie overgangsfunctie;

    @Inject
    NotificatieRepository notificatieRepository;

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

    @Test
    void controleer_gewisteSleutel_teltNietMee() {
        UUID id = opgeslagen(andereKek(2));
        QuarkusTransaction.requiringNew().run(() -> notificatieRepository.wisSleutel(id));

        assertDoesNotThrow(kekOpstartcontrole::controleer);
    }

    @Test
    void controleer_enigeVersieGewraptMetAndereKek_gooitIllegalStateException() {
        UUID id = opgeslagen(andereKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(
                fout.getMessage().startsWith("nmc.kek.versie.2 opent de sleutel van notificatie " + id),
                fout.getMessage());
    }

    // De laagste versie klopt niet, de hogere wel: de controle stopt niet bij de eerste versie die opengaat.
    @Test
    void controleer_laagsteVersieGewraptMetAndereKek_gooitIllegalStateException() {
        opgeslagen(andereKek(1));
        opgeslagen(juisteKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(fout.getMessage().startsWith("nmc.kek.versie.1 "), fout.getMessage());
    }

    @Test
    void controleer_hoogsteVersieGewraptMetAndereKek_gooitIllegalStateException() {
        opgeslagen(juisteKek(1));
        opgeslagen(andereKek(2));

        IllegalStateException fout = assertThrows(IllegalStateException.class, kekOpstartcontrole::controleer);

        assertTrue(fout.getMessage().startsWith("nmc.kek.versie.2 "), fout.getMessage());
    }

    // Tijdens de uitrol van een rotatie kent een oude pod de nieuwe versie niet; die moet kunnen herstarten.
    // Na een versie die niet is geconfigureerd gaat de controle door met de volgende.
    @Test
    void controleer_versiesNietGeconfigureerd_waarschuwtPerVersieEnSlaagt() {
        opgeslagen(juisteKek(2));
        opgeslagen(andereKek(3));
        opgeslagen(andereKek(3));
        opgeslagen(andereKek(5));

        try (LogVanger log = LogVanger.van(KekOpstartcontrole.class)) {
            assertDoesNotThrow(kekOpstartcontrole::controleer);

            assertEquals(
                    List.of(
                            "KEK-versie 3 is niet geconfigureerd, terwijl er notificaties met een sleutel onder die"
                                    + " versie bestaan",
                            "KEK-versie 5 is niet geconfigureerd, terwijl er notificaties met een sleutel onder die"
                                    + " versie bestaan"),
                    log.regelsOpNiveau(Level.WARNING));
        }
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
