package nl.rijksoverheid.moz.nmc.service.sleutel;

import static nl.rijksoverheid.moz.nmc.testhelper.SleutelFixtures.KEK_1;
import static nl.rijksoverheid.moz.nmc.testhelper.SleutelFixtures.KEK_2;
import static nl.rijksoverheid.moz.nmc.testhelper.SleutelFixtures.sleutelbeheer;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.testhelper.SleutelFixtures;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("unit")
class SleutelbeheerTest {

    private static final UUID ID = UUID.fromString("3f1a2b4c-0000-4000-8000-000000000001");

    private static final String ANDERE_KEK = "Hgud2BX0iUHDJV+H61LDJbcumEimJdYPbi4haW/3JFQ=";

    private final Sleutelbeheer sleutelbeheer = sleutelbeheer(1, Map.of(1, KEK_1));

    @Test
    void ontsleutelOntvanger_naVersleutelen_levertOorspronkelijkAdresOp() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertEquals(Ontvanger.email("burger@example.nl"), sleutelbeheer.ontsleutelOntvanger(ID, gegevens));
        assertEquals(1, gegevens.kekVersie());
    }

    static Stream<Arguments> personalisations() {
        return Stream.of(
                Arguments.of(Map.of()),
                Arguments.of(Map.of("naam", "Voorbeeld BV")),
                Arguments.of(Map.of("naam", "Voorbeeld BV", "zaak", "Parkeervergunning", "bedrag", "€ 12,50")));
    }

    @ParameterizedTest
    @MethodSource("personalisations")
    void ontsleutelPersonalisation_naVersleutelen_levertOorspronkelijkeMapOp(Map<String, String> personalisation) {
        VersleuteldeGegevens gegevens =
                sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), personalisation);

        assertEquals(personalisation, sleutelbeheer.ontsleutelPersonalisation(ID, gegevens));
    }

    @Test
    void ontsleutelPersonalisation_nullVersleuteld_levertLegeMapOp() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), null);

        assertEquals(Map.of(), sleutelbeheer.ontsleutelPersonalisation(ID, gegevens));
    }

    @Test
    void versleutel_tweeNotificaties_krijgenElkEenEigenSleutelEnIv() {
        VersleuteldeGegevens eerste =
                sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of("naam", "Voorbeeld BV"));
        VersleuteldeGegevens tweede =
                sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of("naam", "Voorbeeld BV"));

        assertFalse(Arrays.equals(
                sleutelbeheer.pakUit(ID, eerste).getEncoded(),
                sleutelbeheer.pakUit(ID, tweede).getEncoded()));
        assertFalse(Arrays.equals(iv(eerste.ontvangerVersleuteld()), iv(tweede.ontvangerVersleuteld())));
        assertFalse(Arrays.equals(iv(eerste.personalisationVersleuteld()), iv(tweede.personalisationVersleuteld())));
        assertFalse(Arrays.equals(eerste.ontvangerVersleuteld(), tweede.ontvangerVersleuteld()));
    }

    @Test
    void versleutel_ontvangerEnPersonalisation_krijgenElkEenEigenIv() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertFalse(Arrays.equals(iv(gegevens.ontvangerVersleuteld()), iv(gegevens.personalisationVersleuteld())));
    }

    @Test
    void versleutel_ontvangerNull_gooitNullPointerException() {
        assertThrows(NullPointerException.class, () -> sleutelbeheer.versleutel(ID, null, Map.of()));
    }

    @Test
    void ontsleutelOntvanger_gewijzigdeCiphertext_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        byte[] ciphertext = gegevens.ontvangerVersleuteld().clone();
        ciphertext[ciphertext.length - 1] ^= 1;

        OntsleutelenMisluktException fout = assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metOntvanger(gegevens, ciphertext)));
        assertFalse(fout instanceof SleutelGewistException);
    }

    @Test
    void ontsleutelOntvanger_gewijzigdeIv_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        byte[] ciphertext = gegevens.ontvangerVersleuteld().clone();
        ciphertext[0] ^= 1;

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metOntvanger(gegevens, ciphertext)));
    }

    @Test
    void ontsleutelOntvanger_verwisseldMetPersonalisation_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(
                        ID, metOntvanger(gegevens, gegevens.personalisationVersleuteld())));
    }

    @Test
    void ontsleutelOntvanger_ciphertextVanAndereNotificatie_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens eerste = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        VersleuteldeGegevens tweede = sleutelbeheer.versleutel(ID, Ontvanger.email("ander@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metOntvanger(eerste, tweede.ontvangerVersleuteld())));
    }

    @Test
    void ontsleutelOntvanger_teKorteOfOntbrekendeCiphertext_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metOntvanger(gegevens, new byte[27])));
        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metOntvanger(gegevens, null)));
    }

    @Test
    void ontsleutel_gewisteSleutel_gooitSleutelGewistException() {
        VersleuteldeGegevens gegevens =
                sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of("naam", "Voorbeeld BV"));
        VersleuteldeGegevens gewist = new VersleuteldeGegevens(
                gegevens.ontvangerVersleuteld(), gegevens.personalisationVersleuteld(), null, gegevens.kekVersie());

        assertThrows(SleutelGewistException.class, () -> sleutelbeheer.ontsleutelOntvanger(ID, gewist));
        assertThrows(SleutelGewistException.class, () -> sleutelbeheer.ontsleutelPersonalisation(ID, gewist));
    }

    @Test
    void ontsleutel_sleutelZonderKekVersie_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        VersleuteldeGegevens zonderVersie = new VersleuteldeGegevens(
                gegevens.ontvangerVersleuteld(),
                gegevens.personalisationVersleuteld(),
                gegevens.sleutelGewrapt(),
                null);

        assertThrows(OntsleutelenMisluktException.class, () -> sleutelbeheer.ontsleutelOntvanger(ID, zonderVersie));
    }

    @Test
    void ontsleutel_onbekendeKekVersie_gooitKekOntbreektException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        VersleuteldeGegevens versie7 = new VersleuteldeGegevens(
                gegevens.ontvangerVersleuteld(), gegevens.personalisationVersleuteld(), gegevens.sleutelGewrapt(), 7);

        KekOntbreektException fout =
                assertThrows(KekOntbreektException.class, () -> sleutelbeheer.ontsleutelOntvanger(ID, versie7));
        assertTrue(fout.getMessage().contains("7"));
    }

    @Test
    void ontsleutel_oudeKekVersieNietMeerGeconfigureerd_gooitKekOntbreektException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        Sleutelbeheer alleenVersie2 = sleutelbeheer(2, Map.of(2, KEK_2));

        assertThrows(KekOntbreektException.class, () -> alleenVersie2.ontsleutelOntvanger(ID, gegevens));
    }

    @Test
    void ontsleutel_sleutelGewraptMetAndereKek_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        Sleutelbeheer andereKek = sleutelbeheer(1, Map.of(1, ANDERE_KEK));

        OntsleutelenMisluktException fout =
                assertThrows(OntsleutelenMisluktException.class, () -> andereKek.ontsleutelOntvanger(ID, gegevens));
        assertNotNull(fout.getCause());
        assertFalse(fout instanceof KekOntbreektException, "de KEK is er wel, hij past alleen niet");
    }

    @Test
    void ontsleutel_naKekRotatie_ontsleuteltOudeEnNieuweVersie() {
        VersleuteldeGegevens oud =
                sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of("naam", "Oud BV"));
        Sleutelbeheer naRotatie = sleutelbeheer(2, Map.of(1, KEK_1, 2, KEK_2));
        VersleuteldeGegevens nieuw =
                naRotatie.versleutel(ID, Ontvanger.email("ander@example.nl"), Map.of("naam", "Nieuw BV"));

        assertEquals(2, nieuw.kekVersie());
        assertEquals(Ontvanger.email("burger@example.nl"), naRotatie.ontsleutelOntvanger(ID, oud));
        assertEquals(Map.of("naam", "Oud BV"), naRotatie.ontsleutelPersonalisation(ID, oud));
        assertEquals(Ontvanger.email("ander@example.nl"), naRotatie.ontsleutelOntvanger(ID, nieuw));
    }

    // Alleen de gewrapte sleutel verandert: dezelfde ciphertext gaat daarna open onder de nieuwe versie,
    // ook als de oude KEK inmiddels uit de configuratie is.
    @Test
    void herwrap_naKekRotatie_laatDeGegevensOngewijzigdEnOntsleutelbaarOnderDeNieuweVersie() {
        VersleuteldeGegevens oud =
                sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of("naam", "Oud BV"));
        Sleutelbeheer naRotatie = sleutelbeheer(2, Map.of(1, KEK_1, 2, KEK_2));

        byte[] herwrapt = naRotatie.herwrap(ID, oud.sleutelGewrapt(), oud.kekVersie());

        VersleuteldeGegevens nieuw = metSleutel(oud, herwrapt, naRotatie.huidigeKekVersie());
        Sleutelbeheer zonderOudeKek = sleutelbeheer(2, Map.of(2, KEK_2));
        assertEquals(2, naRotatie.huidigeKekVersie());
        assertFalse(Arrays.equals(oud.sleutelGewrapt(), herwrapt));
        assertEquals(Ontvanger.email("burger@example.nl"), zonderOudeKek.ontsleutelOntvanger(ID, nieuw));
        assertEquals(Map.of("naam", "Oud BV"), zonderOudeKek.ontsleutelPersonalisation(ID, nieuw));
    }

    @Test
    void herwrap_gewisteSleutel_gooitSleutelGewistException() {
        assertThrows(SleutelGewistException.class, () -> sleutelbeheer.herwrap(ID, null, 1));
    }

    @Test
    void herwrap_oudeKekNietGeconfigureerd_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens oud = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        Sleutelbeheer zonderOudeKek = sleutelbeheer(2, Map.of(2, KEK_2));

        assertThrows(KekOntbreektException.class, () -> zonderOudeKek.herwrap(ID, oud.sleutelGewrapt(), 1));
    }

    @Test
    void ontsleutelPersonalisation_geenGeldigeJson_gooitZonderDeTekstTeNoemen() {
        // Kan alleen ontstaan door een fout buiten Sleutelbeheer. De melding van Jackson citeert de
        // ontsleutelde tekst; die mag niet in de exception of zijn oorzaak belanden.
        Sleutelbeheer kapotSerialiserend = new Sleutelbeheer(kekProvider(), new ObjectMapper() {
            @Override
            public byte[] writeValueAsBytes(Object value) {
                return "geheim".getBytes(StandardCharsets.UTF_8);
            }
        });
        VersleuteldeGegevens gegevens =
                kapotSerialiserend.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        OntsleutelenMisluktException fout = assertThrows(
                OntsleutelenMisluktException.class, () -> sleutelbeheer.ontsleutelPersonalisation(ID, gegevens));
        assertNull(fout.getCause());
        assertFalse(fout.getMessage().contains("geheim"));
    }

    // Alle vier de kolommen van een andere rij overnemen levert geen geldige ontvanger op: de
    // notificatie-id zit in de associated data van elk veld en van de gewrapte sleutel.
    @Test
    void ontsleutel_gegevensVanEenAndereNotificatie_gooitOntsleutelenMisluktException() {
        UUID andereId = UUID.fromString("3f1a2b4c-0000-4000-8000-000000000002");
        VersleuteldeGegevens vanAndereRij =
                sleutelbeheer.versleutel(andereId, Ontvanger.email("ander@example.nl"), Map.of("naam", "Ander BV"));

        assertThrows(OntsleutelenMisluktException.class, () -> sleutelbeheer.ontsleutelOntvanger(ID, vanAndereRij));
        assertThrows(
                OntsleutelenMisluktException.class, () -> sleutelbeheer.ontsleutelPersonalisation(ID, vanAndereRij));
    }

    @Test
    void ontsleutelOntvanger_identificerendNummer_levertSoortEnNummerOp() {
        Ontvanger kvk = new Ontvanger(Ontvanger.Soort.KVK, "12345678");

        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, kvk, Map.of());

        assertEquals(kvk, sleutelbeheer.ontsleutelOntvanger(ID, gegevens));
    }

    @Test
    void versleutel_ontvanger_ciphertextBevatIvEnTag() throws Exception {
        Ontvanger ontvanger = Ontvanger.email("a@example.nl");
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, ontvanger, Map.of());

        // De ontvanger gaat als JSON de versleuteling in.
        assertEquals(
                12 + new ObjectMapper().writeValueAsBytes(ontvanger).length + 16,
                gegevens.ontvangerVersleuteld().length);
        assertEquals(12 + 32 + 16, gegevens.sleutelGewrapt().length);
    }

    @Test
    void wrap_zelfdeSleutelTweeKeer_levertVerschillendeWrapsDieBeideUitpakken() throws GeneralSecurityException {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey sleutel = generator.generateKey();

        byte[] eerste = sleutelbeheer.wrap(ID, sleutel, 1);
        byte[] tweede = sleutelbeheer.wrap(ID, sleutel, 1);

        assertFalse(Arrays.equals(eerste, tweede));
        assertArrayEquals(
                sleutel.getEncoded(),
                sleutelbeheer
                        .pakUit(ID, new VersleuteldeGegevens(null, null, eerste, 1))
                        .getEncoded());
        assertArrayEquals(
                sleutel.getEncoded(),
                sleutelbeheer
                        .pakUit(ID, new VersleuteldeGegevens(null, null, tweede, 1))
                        .getEncoded());
    }

    @Test
    void ontsleutel_gewijzigdeGewrapteSleutel_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        byte[] gewrapt = gegevens.sleutelGewrapt().clone();
        gewrapt[gewrapt.length - 1] ^= 1;

        OntsleutelenMisluktException fout = assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metSleutel(gegevens, gewrapt, 1)));
        assertFalse(fout instanceof SleutelGewistException);
    }

    @Test
    void ontsleutel_teKorteGewrapteSleutel_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metSleutel(gegevens, new byte[27], 1)));
    }

    @Test
    void ontsleutel_gewraptOnderVersie1AlsVersie2Aangeboden_gooitOntsleutelenMisluktException() {
        Sleutelbeheer tweeVersies = sleutelbeheer(1, Map.of(1, KEK_1, 2, KEK_2));
        VersleuteldeGegevens gegevens = tweeVersies.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> tweeVersies.ontsleutelOntvanger(ID, metSleutel(gegevens, gegevens.sleutelGewrapt(), 2)));
    }

    @Test
    void ontsleutel_zelfdeKekOnderAndereVersie_gooitOntsleutelenMisluktException() {
        Sleutelbeheer zelfdeKek = sleutelbeheer(1, Map.of(1, KEK_1, 2, KEK_1));
        VersleuteldeGegevens gegevens = zelfdeKek.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> zelfdeKek.ontsleutelOntvanger(ID, metSleutel(gegevens, gegevens.sleutelGewrapt(), 2)));
    }

    @Test
    void ontsleutel_gewrapteSleutelAlsVeldAangeboden_gooitOntsleutelenMisluktException() {
        VersleuteldeGegevens gegevens = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());

        assertThrows(
                OntsleutelenMisluktException.class,
                () -> sleutelbeheer.ontsleutelOntvanger(ID, metOntvanger(gegevens, gegevens.sleutelGewrapt())));
    }

    // ConfigKekProvider weigert een KEK van de verkeerde lengte bij het opstarten; een andere KekProvider
    // kan hem leveren, en dan faalt de cipher zelf.
    @Test
    void versleutel_kekVanVerkeerdeLengte_gooitIllegalStateException() {
        Sleutelbeheer ongeldig = new Sleutelbeheer(kekProviderMetOngeldigeVersie2(2), new ObjectMapper());

        IllegalStateException fout = assertThrows(
                IllegalStateException.class,
                () -> ongeldig.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of()));
        assertEquals("Versleutelen van notificatiegegevens mislukt", fout.getMessage());
        assertInstanceOf(InvalidKeyException.class, fout.getCause());
    }

    @Test
    void herwrap_huidigeKekVanVerkeerdeLengte_gooitIllegalStateException() {
        VersleuteldeGegevens oud = sleutelbeheer.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        Sleutelbeheer ongeldig = new Sleutelbeheer(kekProviderMetOngeldigeVersie2(2), new ObjectMapper());

        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> ongeldig.herwrap(ID, oud.sleutelGewrapt(), 1));
        assertEquals("Herwrappen van de sleutel mislukt", fout.getMessage());
        assertInstanceOf(InvalidKeyException.class, fout.getCause());
    }

    // Geen OntsleutelenMisluktException: de gegevens zijn in orde, de configuratie niet.
    @Test
    void ontsleutelOntvanger_kekVanVerkeerdeLengte_gooitIllegalStateException() {
        Sleutelbeheer tweeVersies = sleutelbeheer(2, Map.of(1, KEK_1, 2, KEK_2));
        VersleuteldeGegevens gegevens = tweeVersies.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of());
        Sleutelbeheer ongeldig = new Sleutelbeheer(kekProviderMetOngeldigeVersie2(1), new ObjectMapper());

        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> ongeldig.ontsleutelOntvanger(ID, gegevens));
        assertEquals(IllegalStateException.class, fout.getClass());
        assertEquals("Ontsleutelen mislukt", fout.getMessage());
        assertInstanceOf(InvalidKeyException.class, fout.getCause());
    }

    @Test
    void versleutel_ontvangerNietNaarJson_gooitZonderDeWaardeTeNoemen() {
        Sleutelbeheer kapotSerialiserend = new Sleutelbeheer(kekProvider(), new ObjectMapper() {
            @Override
            public byte[] writeValueAsBytes(Object value) throws JsonProcessingException {
                throw new JsonMappingException(null, "kan " + value + " niet schrijven");
            }
        });

        IllegalStateException fout = assertThrows(
                IllegalStateException.class,
                () -> kapotSerialiserend.versleutel(ID, Ontvanger.email("burger@example.nl"), Map.of()));
        assertNull(fout.getCause());
        assertFalse(fout.getMessage().contains("burger@example.nl"));
    }

    // Versie 1 is KEK_1, versie 2 een AES-sleutel van 5 bytes.
    private static KekProvider kekProviderMetOngeldigeVersie2(int huidigeVersie) {
        Map<Integer, SecretKey> keks = Map.of(
                1, new SecretKeySpec(Base64.getDecoder().decode(KEK_1), "AES"),
                2, new SecretKeySpec(new byte[5], "AES"));

        return new KekProvider() {
            @Override
            public int huidigeVersie() {
                return huidigeVersie;
            }

            @Override
            public Optional<SecretKey> kek(int versie) {
                return Optional.ofNullable(keks.get(versie));
            }
        };
    }

    private static KekProvider kekProvider() {
        return SleutelFixtures.kekProvider(Map.of("nmc.kek.huidige-versie", "1", "nmc.kek.versie.1", KEK_1));
    }

    private static byte[] iv(byte[] ciphertext) {
        return Arrays.copyOf(ciphertext, 12);
    }

    private static VersleuteldeGegevens metOntvanger(VersleuteldeGegevens gegevens, byte[] ontvanger) {
        return new VersleuteldeGegevens(
                ontvanger, gegevens.personalisationVersleuteld(), gegevens.sleutelGewrapt(), gegevens.kekVersie());
    }

    private static VersleuteldeGegevens metSleutel(VersleuteldeGegevens gegevens, byte[] gewrapt, int kekVersie) {
        return new VersleuteldeGegevens(
                gegevens.ontvangerVersleuteld(), gegevens.personalisationVersleuteld(), gewrapt, kekVersie);
    }
}
