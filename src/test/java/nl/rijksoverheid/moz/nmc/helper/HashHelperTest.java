package nl.rijksoverheid.moz.nmc.helper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class HashHelperTest {

    private HashHelper hashHelper;

    @BeforeEach
    void setUp() {
        hashHelper = new HashHelper(Optional.of("test-pepper"));
    }

    @Test
    void hashIdentifier_null_retourneertNull() {
        assertNull(hashHelper.hashIdentifier(null));
    }

    @Test
    void hashIdentifier_zelfdeInput_levertZelfdeHashOp() {
        assertEquals(hashHelper.hashIdentifier("12345678"), hashHelper.hashIdentifier("12345678"));
    }

    @Test
    void hashIdentifier_verschillendeInput_levertVerschillendeHashOp() {
        assertNotEquals(hashHelper.hashIdentifier("12345678"), hashHelper.hashIdentifier("87654321"));
    }

    @Test
    void hashIdentifier_zelfdeInput_andereSecretPepper_levertAndereHashOp() {
        HashHelper anderePepper = new HashHelper(Optional.of("ander-pepper"));

        assertNotEquals(hashHelper.hashIdentifier("12345678"), anderePepper.hashIdentifier("12345678"));
    }

    @Test
    void hmac_zelfdeDoelEnWaarde_levertDezelfde32Bytes() {
        assertArrayEquals(hashHelper.hmac("doel-a", "waarde"), hashHelper.hmac("doel-a", "waarde"));
        assertEquals(32, hashHelper.hmac("doel-a", "waarde").length);
    }

    // Een HMAC voor het ene doel mag niet te koppelen zijn aan die voor een ander doel.
    @Test
    void hmac_anderDoelAndereWaardeOfAnderePepper_levertIetsAnders() {
        byte[] hmac = hashHelper.hmac("doel-a", "waarde");

        assertFalse(Arrays.equals(hmac, hashHelper.hmac("doel-b", "waarde")), "ander doel");
        assertFalse(Arrays.equals(hmac, hashHelper.hmac("doel-a", "andere waarde")), "andere waarde");
        assertFalse(
                Arrays.equals(hmac, new HashHelper(Optional.of("ander-pepper")).hmac("doel-a", "waarde")),
                "andere pepper");
    }

    // Bewaarde HMAC's en logboekpseudoniemen moeten na een wijziging van de code dezelfde blijven; de
    // verwachte waarden zijn los berekend: HMAC-SHA-256 met de pepper, en voor hmac eerst een sleutel
    // per doel als HMAC van het doel met de pepper.
    @Test
    void hashIdentifier_bekendeInvoer_levertDeVastgelegdeWaarde() {
        assertEquals("1wPfxm2cLHNansGB3r9cp2c/elXjd8v0OJDKq+n3F2U=", hashHelper.hashIdentifier("12345678"));
    }

    @Test
    void hmac_bekendeInvoer_levertDeVastgelegdeWaarde() {
        assertEquals(
                "0507503d17e19e3e7c79f91a8e1581c7c55f1bce4cdf0b77fe54b67c3dfcf197",
                HexFormat.of().formatHex(hashHelper.hmac("doel-a", "waarde")));
    }

    @Test
    void constructor_ontbrekendePepper_gooitIllegalStateException() {
        assertThrows(IllegalStateException.class, () -> new HashHelper(Optional.empty()));
    }

    @Test
    void constructor_blankePepper_gooitIllegalStateException() {
        assertThrows(IllegalStateException.class, () -> new HashHelper(Optional.of("  ")));
    }
}
