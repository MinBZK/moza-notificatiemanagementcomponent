package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;

import io.quarkus.test.junit.QuarkusTest;
import nl.rijksoverheid.moz.nmc.WebhookSleutelTestResource;
import org.junit.jupiter.api.Test;

@QuarkusTest
class SleutelsControllerTest {

    @Test
    void jwks_publiceertAlleenDePubliekeRsaSleutel() {
        given().when()
                .get("/api/nmc/v1/.well-known/jwks.json")
                .then()
                .statusCode(200)
                .contentType("application/json")
                .header("Cache-Control", "private, max-age=3600")
                .body("keys", hasSize(1))
                .body("keys[0].kty", equalTo("RSA"))
                .body("keys[0].use", equalTo("sig"))
                .body("keys[0].alg", equalTo("RS256"))
                .body("keys[0].kid", equalTo(WebhookSleutelTestResource.KEY_ID))
                .body("keys[0].e", equalTo("AQAB"))
                .body("keys[0].n", not(emptyString()))
                .body("keys[0].d", equalTo(null));
    }
}
