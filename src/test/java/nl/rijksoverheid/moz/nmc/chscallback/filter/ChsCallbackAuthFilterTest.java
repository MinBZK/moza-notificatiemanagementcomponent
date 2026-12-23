package nl.rijksoverheid.moz.nmc.chscallback.filter;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.quarkiverse.httpproblem.HttpProblem;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.HttpHeaders;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class ChsCallbackAuthFilterTest {

    private final ChsCallbackAuthFilter filter = new ChsCallbackAuthFilter(Optional.of("geheim-token"));

    // Het schema is niet hoofdlettergevoelig, het token wel.
    @ParameterizedTest
    @ValueSource(strings = {"Bearer geheim-token", "bearer geheim-token", "BEARER geheim-token"})
    void filter_juistBearerToken_laatDoor(String authorization) {
        assertDoesNotThrow(() -> filter.filter(verzoekMet(authorization)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                "geheim-token",
                "Basic geheim-token",
                "Bearergeheim-token",
                "bearer GEHEIM-TOKEN",
                "Bearer ander-token",
                "Bearer geheim-token-langer",
                "Bearer "
            })
    void filter_ontbrekendOfOngeldigToken_weigertMet401(String authorization) {
        HttpProblem fout = assertThrows(HttpProblem.class, () -> filter.filter(verzoekMet(authorization)));

        assertEquals(401, fout.getStatusCode());
    }

    // Een leeg ingesteld token mag niet "Bearer " met een leeg token doorlaten.
    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void filter_zonderIngesteldToken_weigertElkeTerugmelding(String token) {
        for (ChsCallbackAuthFilter zonderToken : new ChsCallbackAuthFilter[] {
            new ChsCallbackAuthFilter(Optional.empty()), new ChsCallbackAuthFilter(Optional.of(token))
        }) {
            assertThrows(HttpProblem.class, () -> zonderToken.filter(verzoekMet("Bearer " + token)));
            assertThrows(HttpProblem.class, () -> zonderToken.filter(verzoekMet("Bearer geheim-token")));
        }
    }

    private static ContainerRequestContext verzoekMet(String authorization) {
        ContainerRequestContext verzoek = mock(ContainerRequestContext.class);
        when(verzoek.getHeaderString(HttpHeaders.AUTHORIZATION)).thenReturn(authorization);

        return verzoek;
    }
}
