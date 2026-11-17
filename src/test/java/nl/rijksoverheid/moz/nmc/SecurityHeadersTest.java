package nl.rijksoverheid.moz.nmc;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.config.HttpClientConfig;
import io.restassured.http.ContentType;
import io.restassured.http.Headers;
import io.restassured.response.Response;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Controleert de security headers uit de API Design Rules (transport security) op elk soort antwoord, ook op
 * foutantwoorden die Vert.x of RESTEasy zelf maakt.
 */
@QuarkusTest
class SecurityHeadersTest {

    private static final String CALLBACK = "/api/nmc/v1/notifynl-callback";
    private static final String JWKS = "/api/nmc/v1/.well-known/jwks.json";

    @Test
    void healthCheck_200_heeftSecurityHeaders() {
        controleer(given().get("/q/health/ready"), 200, "no-store");
    }

    @Test
    void openapi_200_heeftSecurityHeaders() {
        controleer(given().get("/q/openapi"), 200, "no-store");
    }

    @Test
    void callback_zonderToken_401MetSecurityHeaders() {
        controleer(given().contentType(ContentType.JSON).body("{}").post(CALLBACK), 401, "no-store");
    }

    @Test
    void callback_ongeldigeBody_400MetSecurityHeaders() {
        controleer(
                given().auth()
                        .oauth2("test-callback-token-niet-voor-productie")
                        .contentType(ContentType.JSON)
                        .body("{")
                        .post(CALLBACK),
                400,
                "no-store");
    }

    @Test
    void onbekendPad_404MetSecurityHeaders() {
        controleer(given().get("/api/nmc/v1/bestaat-niet"), 404, "no-store");
    }

    @Test
    void verkeerdeMethode_405MetSecurityHeaders() {
        controleer(given().put(JWKS), 405, "no-store");
    }

    // Expect: 100-continue, zodat de server weigert voordat de client de hele body stuurt.
    @Test
    void bodyGroterDan1MB_413MetSecurityHeaders() {
        Response antwoord = given().config(RestAssured.config()
                        .httpClient(
                                HttpClientConfig.httpClientConfig().setParam("http.protocol.expect-continue", true)))
                .contentType(ContentType.JSON)
                .body("x".repeat(1024 * 1024 + 1))
                .post("/api/nmc/v1/centraal/notificaties");

        controleer(antwoord, 413, "no-store");
    }

    // De JWKS mag een ontvanger bewaren; daar blijft de eigen Cache-Control staan, en alleen die.
    @Test
    void jwks_houdtEigenCacheControl() {
        controleer(given().get(JWKS), 200, "private, max-age=3600");
    }

    private static void controleer(Response antwoord, int status, String cacheControl) {
        Headers headers = antwoord.getHeaders();

        assertEquals(status, antwoord.getStatusCode());
        assertEquals(List.of("max-age=31536000; includeSubDomains"), headers.getValues("Strict-Transport-Security"));
        assertEquals(List.of("nosniff"), headers.getValues("X-Content-Type-Options"));
        assertEquals(List.of("DENY"), headers.getValues("X-Frame-Options"));
        assertEquals(List.of("frame-ancestors 'none'"), headers.getValues("Content-Security-Policy"));
        assertEquals(List.of("same-origin"), headers.getValues("Cross-Origin-Resource-Policy"));
        assertEquals(List.of(cacheControl), headers.getValues("Cache-Control"));
    }
}
