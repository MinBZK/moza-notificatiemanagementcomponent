package nl.rijksoverheid.moz.nmc.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class LogboekInstellingTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aan_geeftDeGeconfigureerdeWaarde(boolean geconfigureerd) {
        assertEquals(geconfigureerd, new LogboekInstelling(geconfigureerd).aan());
    }
}
