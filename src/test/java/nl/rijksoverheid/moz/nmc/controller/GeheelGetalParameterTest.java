package nl.rijksoverheid.moz.nmc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ext.ParamConverter;
import java.lang.annotation.Annotation;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class GeheelGetalParameterTest {

    private final ParamConverter<Integer> omzetter =
            new GeheelGetalParameter().getConverter(Integer.class, Integer.class, new Annotation[0]);

    @Test
    void fromString_geheelGetal_geeftHetGetal() {
        assertEquals(25, omzetter.fromString("25"));
        assertEquals(-1, omzetter.fromString("-1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.5", "99999999999", "", " 1"})
    void fromString_geenGeheelGetalVan32Bits_geeft400(String waarde) {
        BadRequestException fout = assertThrows(BadRequestException.class, () -> omzetter.fromString(waarde));

        assertEquals("De parameter is geen geheel getal van 32 bits", fout.getMessage());
    }

    // Een parameter die ontbreekt is geen fout van de vorm.
    @Test
    void fromString_zonderWaarde_blijftLeeg() {
        assertNull(omzetter.fromString(null));
    }

    @Test
    void toString_geeftHetGetalAlsTekst() {
        assertEquals("25", omzetter.toString(25));
    }

    // Andere types houden de omzetting van Quarkus REST.
    @Test
    void getConverter_anderTypeDanInteger_geeftGeenOmzetter() {
        assertNull(new GeheelGetalParameter().getConverter(String.class, String.class, new Annotation[0]));
        assertNull(new GeheelGetalParameter().getConverter(Long.class, Long.class, new Annotation[0]));
    }
}
