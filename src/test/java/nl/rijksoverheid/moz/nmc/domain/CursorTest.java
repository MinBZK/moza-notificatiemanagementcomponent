package nl.rijksoverheid.moz.nmc.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

// Het coderen en ondertekenen van de cursor staat in CursorondertekeningTest.
@Tag("unit")
class CursorTest {

    @Test
    void constructor_negatiefDeel_weigert() {
        assertThrows(IllegalArgumentException.class, () -> new Cursor(-1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Cursor(1, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Cursor(1, 1, -1));
    }

    @Test
    void constructor_nulInElkDeel_magWel() {
        assertEquals(0, new Cursor(0, 0, 0).eventId());
    }
}
