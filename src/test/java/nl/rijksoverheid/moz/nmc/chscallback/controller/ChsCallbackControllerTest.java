package nl.rijksoverheid.moz.nmc.chscallback.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class ChsCallbackControllerTest {

    private static final String PAD = "/api/nmc/v1/chs-callback";

    @ParameterizedTest
    @ValueSource(strings = {"gestart", "afgeleverd", "afgerond", "ingetrokken", "gefaald"})
    void verwerkTerugmelding_geldigeTerugmelding_geeft501(String status) {
        given().contentType(ContentType.JSON)
                .body(Map.of("contactherstelId", UUID.randomUUID().toString(), "status", status))
                .when()
                .post(PAD)
                .then()
                .statusCode(501)
                .contentType("application/problem+json")
                .body("status", equalTo(501))
                .body("detail", equalTo("Het verwerken van een terugmelding van de CHS is nog niet geïmplementeerd"));
    }

    @Test
    void verwerkTerugmelding_statusBuitenDeEnum_geeft400() {
        given().contentType(ContentType.JSON)
                .body(Map.of("contactherstelId", UUID.randomUUID().toString(), "status", "bezorgd"))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);
    }

    @Test
    void verwerkTerugmelding_zonderContactherstelId_geeft400() {
        given().contentType(ContentType.JSON)
                .body(Map.of("status", "afgerond"))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);
    }
}
