package nl.rijksoverheid.moz.nmc.service.feed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import nl.rijksoverheid.moz.nmc.domain.Cursor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class CursorondertekeningTest {

    private static final byte[] SLEUTEL = "test-cursor-niet-voor-productie!".getBytes(StandardCharsets.UTF_8);
    private static final String OIN = "00000000000000110000";
    private static final String ANDER_OIN = "00000000000000120000";
    private static final Cursor CURSOR = new Cursor(3, 9_876_543_210L, 42L);

    private final Cursorondertekening ondertekening = metSleutel(SLEUTEL);

    @Test
    void codeerEnDecodeer_gevenDezelfdeCursorTerug() {
        assertEquals(CURSOR, ondertekening.decodeer(ondertekening.codeer(CURSOR, OIN), OIN));
    }

    // Legt het formaat vast: HMAC-SHA-256 over "OIN:epoch:transactieId:eventId", buiten de klasse uitgerekend.
    // Verandert de volgorde, het scheidingsteken of de codering, dan is elke uitgegeven cursor ongeldig.
    @Test
    void codeerEnDecodeer_vasteSleutelEnOin_gevenDeVerwachteTekst() {
        String verwacht = "MToyOjM.QWz6xBsJx2EfN5HWJ43XRTiCf5mnQWBrRpu1pD9XLR4";

        assertEquals(verwacht, ondertekening.codeer(new Cursor(1, 2, 3), OIN));
        assertEquals(new Cursor(1, 2, 3), ondertekening.decodeer(verwacht, OIN));
    }

    @Test
    void codeerEnDecodeer_grootsteWaarden_gevenDezelfdeCursorTerug() {
        Cursor grootste = new Cursor(Integer.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);

        assertEquals(grootste, ondertekening.decodeer(ondertekening.codeer(grootste, OIN), OIN));
    }

    // De cursor past zonder escaping in een query-parameter en binnen de maxLength van 200 uit het contract.
    @Test
    void codeer_isUrlVeiligZonderOpvullingEnKorterDan200Tekens() {
        String tekst = ondertekening.codeer(new Cursor(Integer.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE), OIN);

        assertFalse(tekst.contains("=") || tekst.contains("+") || tekst.contains("/"), tekst);
        assertFalse(tekst.length() > 200, tekst);
    }

    @Test
    void codeer_anderOin_geeftEenAndereHandtekening() {
        assertNotEquals(ondertekening.codeer(CURSOR, OIN), ondertekening.codeer(CURSOR, ANDER_OIN));
    }

    @Test
    void decodeer_cursorVanEenAndereDienstverlener_gooitOngeldigeCursor() {
        String tekst = ondertekening.codeer(CURSOR, ANDER_OIN);

        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    @Test
    void decodeer_cursorMetEenAndereSleutel_gooitOngeldigeCursor() {
        byte[] andereSleutel = "andere-cursor-sleutel-van-32-tek".getBytes(StandardCharsets.UTF_8);
        String tekst = metSleutel(andereSleutel).codeer(CURSOR, OIN);

        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    // Andere getallen met de handtekening van de oorspronkelijke cursor: precies wat een verzonnen cursor doet.
    @Test
    void decodeer_aangepasteGetallen_gooitOngeldigeCursor() {
        String handtekening = ondertekening.codeer(CURSOR, OIN).split("\\.")[1];
        String tekst = base64("3:9876543211:42") + "." + handtekening;

        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    @Test
    void decodeer_aangepasteHandtekening_gooitOngeldigeCursor() {
        String[] delen = ondertekening.codeer(CURSOR, OIN).split("\\.");
        byte[] handtekening = Base64.getUrlDecoder().decode(delen[1]);
        handtekening[0] ^= 1;
        String tekst = delen[0] + "." + base64(handtekening);

        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    @Test
    void decodeer_ingekorteHandtekening_gooitOngeldigeCursor() {
        String tekst = ondertekening.codeer(CURSOR, OIN);

        assertThrows(
                OngeldigeCursorException.class,
                () -> ondertekening.decodeer(tekst.substring(0, tekst.length() - 1), OIN));
        assertThrows(
                OngeldigeCursorException.class,
                () -> ondertekening.decodeer(tekst.substring(0, tekst.indexOf('.') + 1), OIN));
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "geen base64 !.abc", "MzozOjM.geen base64 !", "MzozOjM.abc.def", "a.b"})
    void decodeer_geenGeldigeVorm_gooitOngeldigeCursor(String tekst) {
        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    // Een cursor van vóór de ondertekening: de Dienstverlener leest opnieuw zonder cursor, zoals na een 410.
    @Test
    void decodeer_cursorZonderHandtekeningInDeOudeVorm_gooitCursorVervallen() {
        String oud = base64("1:42:1042");

        assertThrows(CursorVervallenException.class, () -> ondertekening.decodeer(oud, OIN));
    }

    // De oude vorm geeft 410 ongeacht de getallen, dus het verschil tussen 200 en 410 blijft onzichtbaar.
    @Test
    void decodeer_cursorZonderHandtekeningMetVerzonnenGetallen_gooitOokCursorVervallen() {
        String verzonnen = base64("1:999999999999:1");

        assertThrows(CursorVervallenException.class, () -> ondertekening.decodeer(verzonnen, OIN));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "geen base64 !", "YWJj", "MTo6Mg", "LTE6Mjoz"})
    void decodeer_zonderHandtekeningEnNietDeOudeVorm_gooitOngeldigeCursor(String tekst) {
        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    @Test
    void decodeer_zonderHandtekeningMetGetalBuitenBereik_gooitOngeldigeCursor() {
        String teGroot = base64("1:9999999999999999999:1");

        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(teGroot, OIN));
    }

    // Na een geldige handtekening kloppen de getallen altijd, tenzij de sleutel is uitgelekt; ook dan geen 500.
    @ParameterizedTest
    @ValueSource(strings = {"abc", "1:2", "1:9999999999999999999:1", "9999999999:1:1"})
    void decodeer_geldigeHandtekeningOverOngeldigeGetallen_gooitOngeldigeCursor(String delen) {
        String tekst = base64(delen) + "." + base64(handtekening(OIN, delen));

        assertThrows(OngeldigeCursorException.class, () -> ondertekening.decodeer(tekst, OIN));
    }

    @Test
    void constructor_geenSleutel_weigertTeStarten() {
        assertThrows(IllegalStateException.class, () -> new Cursorondertekening(Optional.empty()));
        assertThrows(IllegalStateException.class, () -> new Cursorondertekening(Optional.of("  ")));
    }

    @Test
    void constructor_sleutelGeenBase64_weigertTeStartenZonderDeWaardeTeNoemen() {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class, () -> new Cursorondertekening(Optional.of("geheim!geen*base64")));

        assertFalse(fout.getMessage().contains("geheim"), fout.getMessage());
    }

    @Test
    void constructor_sleutelVanVerkeerdeLengte_weigertTeStarten() {
        String kort = Base64.getEncoder().encodeToString(new byte[31]);
        String lang = Base64.getEncoder().encodeToString(new byte[33]);

        assertThrows(IllegalStateException.class, () -> new Cursorondertekening(Optional.of(kort)));
        assertThrows(IllegalStateException.class, () -> new Cursorondertekening(Optional.of(lang)));
    }

    @Test
    void constructor_sleutelMetWitruimte_wordtGelezen() {
        String sleutel = " " + Base64.getEncoder().encodeToString(SLEUTEL) + "\n";

        assertEquals(
                CURSOR, new Cursorondertekening(Optional.of(sleutel)).decodeer(ondertekening.codeer(CURSOR, OIN), OIN));
    }

    private static Cursorondertekening metSleutel(byte[] sleutel) {
        return new Cursorondertekening(Optional.of(Base64.getEncoder().encodeToString(sleutel)));
    }

    private static String base64(String tekst) {
        return base64(tekst.getBytes(StandardCharsets.UTF_8));
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // Rekent de handtekening zelf uit, zodat de test ook getallen kan ondertekenen die codeer nooit maakt.
    private static byte[] handtekening(String oin, String delen) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SLEUTEL, "HmacSHA256"));
            mac.update((oin + ":").getBytes(StandardCharsets.UTF_8));

            return mac.doFinal(delen.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
