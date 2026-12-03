package nl.rijksoverheid.moz.nmc.service.toegang;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jose4j.http.Response;
import org.jose4j.http.SimpleResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class BegrensdeJwksGetTest {

    private static final Clock KLOK = Clock.fixed(Instant.parse("2026-11-26T10:00:00Z"), ZoneOffset.UTC);
    private static final String URL = "https://manager.example.nl/.well-known/jwks.json";
    private static final String JWKS = "{\"keys\":[]}";

    @Test
    void get_antwoordVanDeManager_geeftStatusBodyEnOverigeHeadersDoor() throws IOException {
        SimpleResponse antwoord = haalOp(Map.of(
                "Content-Type", List.of("application/json"),
                "Cache-Control", List.of("max-age=86400"),
                "Expires", List.of("Thu, 26 Nov 2026 22:00:00 GMT")));

        assertEquals(200, antwoord.getStatusCode());
        assertEquals("OK", antwoord.getStatusMessage());
        assertEquals(JWKS, antwoord.getBody());
        assertEquals(
                List.of("content-type"),
                antwoord.getHeaderNames().stream()
                        .map(naam -> naam.toLowerCase(Locale.ROOT))
                        .toList());
        assertEquals(List.of("application/json"), antwoord.getHeaderValues("Content-Type"));
    }

    // jose4j vraagt de headers op naam op; de schrijfwijze van de Manager of van jose4j mag niet uitmaken.
    @ParameterizedTest
    @ValueSource(strings = {"Cache-Control", "cache-control", "Expires", "EXPIRES"})
    void get_headerMetEenBewaartijd_wordtNietDoorgegeven(String naam) throws IOException {
        SimpleResponse antwoord = haalOp(
                Map.of("Cache-Control", List.of("max-age=86400"), "Expires", List.of("Thu, 26 Nov 2026 22:00:00 GMT")));

        assertEquals(List.of(), antwoord.getHeaderValues(naam));
        assertEquals(List.of(), List.copyOf(antwoord.getHeaderNames()));
    }

    private static SimpleResponse haalOp(Map<String, List<String>> headers) throws IOException {
        BegrensdeJwksGet ophaler = new BegrensdeJwksGet(url -> new Response(200, "OK", headers, JWKS), KLOK, 0);

        return ophaler.get(URL);
    }
}
