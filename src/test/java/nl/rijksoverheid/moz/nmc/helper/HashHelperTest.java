package nl.rijksoverheid.moz.nmc.helper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    // Logboekpseudoniemen moeten na een wijziging van de code dezelfde blijven; de verwachte waarde is los
    // berekend: HMAC-SHA-256 met de pepper.
    @Test
    void hashIdentifier_bekendeInvoer_levertDeVastgelegdeWaarde() {
        assertEquals("1wPfxm2cLHNansGB3r9cp2c/elXjd8v0OJDKq+n3F2U=", hashHelper.hashIdentifier("12345678"));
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
