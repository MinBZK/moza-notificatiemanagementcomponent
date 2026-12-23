package nl.rijksoverheid.moz.nmc.service.feed;

import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import nl.rijksoverheid.moz.nmc.config.FeedConfig;
import nl.rijksoverheid.moz.nmc.domain.Cursor;

/**
 * De ondertekening van de cursor van de eventfeed en de webhook: zet een {@link Cursor} om in de tekst die
 * de Dienstverlener krijgt, en terug. De tekst is {@code base64url(epoch:transactieId:eventId)}, een punt en
 * {@code base64url(HMAC-SHA-256)}. De HMAC gaat over het OIN van de dienstverlener en de drie getallen, met
 * de sleutel uit {@code nmc.feed.cursor-sleutel}. Zo accepteert het NMC alleen een cursor die het zelf heeft
 * uitgegeven, en alleen van de dienstverlener die hem kreeg.
 * <p>
 * De handtekening wordt gecontroleerd vóór de getallen gelezen worden. Een verzonnen cursor met handtekening
 * krijgt dus een {@link OngeldigeCursorException}, nooit het verschil tussen een geldige en een vervallen
 * positie, waaruit de stand van het eventlog af te leiden is.
 * <p>
 * Een cursor zonder handtekening die verder de vorm van vóór de ondertekening heeft, geeft altijd een
 * {@link CursorVervallenException}, welke getallen er ook in staan: de Dienstverlener leest dan opnieuw
 * zonder cursor, zoals na een vervallen cursor. Een Dienstverlener kan zo'n cursor zelf bewaren tot de
 * events waar hij naar wijst zijn opgeruimd, dus langer dan {@code nmc.feed.max-cursorleeftijd}. De
 * uitzondering kan pas weg als het oudste event in het eventlog van na de uitrol is; in de praktijk na de
 * bewaartermijn van het afleverbewijs.
 * <p>
 * Eager bij het opstarten, zodat een ontbrekende of ongeldige sleutel de applicatie niet laat starten. Elke
 * pod moet dezelfde sleutel hebben, anders weigert de ene pod de cursors van de andere; dat is bij het
 * opstarten niet te controleren.
 */
@Startup
@ApplicationScoped
public class Cursorondertekening {

    private static final String SLEUTEL = "nmc.feed.cursor-sleutel";
    private static final int SLEUTEL_LENGTE_BYTES = 32;
    private static final String HMAC_ALGORITME = "HmacSHA256";
    private static final Pattern CURSOR_PATROON = Pattern.compile("([0-9]{1,10}):([0-9]{1,19}):([0-9]{1,19})");

    private final SecretKeySpec sleutel;

    @Inject
    public Cursorondertekening(FeedConfig feed) {
        this(feed.cursorSleutel());
    }

    // Package-private: de test geeft de sleutel mee zonder de configuratie.
    Cursorondertekening(Optional<String> sleutel) {
        this.sleutel = leesSleutel(sleutel.filter(s -> !s.isBlank())
                .orElseThrow(() -> new IllegalStateException(SLEUTEL + " is niet geconfigureerd")));
    }

    /** De ondertekende tekst van {@code cursor} voor de dienstverlener met dit OIN. */
    public String codeer(Cursor cursor, String oin) {
        byte[] delen = (cursor.epoch() + ":" + cursor.transactieId() + ":" + cursor.eventId())
                .getBytes(StandardCharsets.UTF_8);

        return base64(delen) + "." + base64(handtekening(oin, delen));
    }

    /**
     * De cursor uit een tekst van {@link #codeer}, als die voor de dienstverlener met dit OIN is uitgegeven.
     *
     * @throws OngeldigeCursorException als de tekst geen door het NMC voor deze dienstverlener uitgegeven
     *     cursor is
     * @throws CursorVervallenException als de tekst een cursor zonder handtekening van vóór de ondertekening is
     */
    public Cursor decodeer(String tekst, String oin) {
        int punt = tekst.indexOf('.');

        if (punt < 0) {
            leesDelen(debase64(tekst));
            throw new CursorVervallenException("cursor zonder handtekening, van vóór de ondertekening");
        }

        byte[] delen = debase64(tekst.substring(0, punt));
        byte[] handtekening = debase64(tekst.substring(punt + 1));

        if (!MessageDigest.isEqual(handtekening, handtekening(oin, delen))) {
            throw new OngeldigeCursorException("de handtekening van de cursor klopt niet");
        }

        return leesDelen(delen);
    }

    private byte[] handtekening(String oin, byte[] delen) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITME);
            mac.init(sleutel);
            mac.update(oin.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) ':');

            return mac.doFinal(delen);
        } catch (GeneralSecurityException e) { // onbereikbaar: elke JVM levert HmacSHA256 en de sleutel is nooit leeg
            throw new IllegalStateException("HmacSHA256 kon niet worden geïnitialiseerd", e);
        }
    }

    private static Cursor leesDelen(byte[] delen) {
        var match = CURSOR_PATROON.matcher(new String(delen, StandardCharsets.UTF_8));

        if (!match.matches()) {
            throw new OngeldigeCursorException("de cursor heeft niet de vorm epoch:transactieId:eventId");
        }

        try {
            return new Cursor(
                    Integer.parseInt(match.group(1)), Long.parseLong(match.group(2)), Long.parseLong(match.group(3)));
        } catch (NumberFormatException e) {
            throw new OngeldigeCursorException("de cursor bevat een getal buiten bereik");
        }
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] debase64(String tekst) {
        try {
            return Base64.getUrlDecoder().decode(tekst);
        } catch (IllegalArgumentException e) {
            throw new OngeldigeCursorException("de cursor is geen geldige base64url-tekst");
        }
    }

    /** De sleutel uit de configuratie; de foutmeldingen noemen nooit de waarde zelf, want die is geheim. */
    private static SecretKeySpec leesSleutel(String waarde) {
        byte[] bytes;

        try {
            bytes = Base64.getDecoder().decode(waarde.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(SLEUTEL + " is geen geldige base64");
        }

        if (bytes.length != SLEUTEL_LENGTE_BYTES) {
            throw new IllegalStateException(SLEUTEL + " moet " + SLEUTEL_LENGTE_BYTES + " bytes (256 bits) zijn, is "
                    + bytes.length + " bytes");
        }

        return new SecretKeySpec(bytes, HMAC_ALGORITME);
    }
}
