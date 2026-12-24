package nl.rijksoverheid.moz.nmc.chscallback.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.Mockito.verify;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class ChsCallbackControllerTest {

    private static final String PAD = "/api/nmc/v1/chs-callback";
    private static final String TOKEN = "Bearer test-chs-callback-token-niet-voor-productie";

    @InjectSpy
    LogboekContext logboekContext;

    @ParameterizedTest
    @ValueSource(strings = {"gestart", "afgeleverd", "afgerond", "ingetrokken", "gefaald"})
    void verwerkTerugmelding_geldigeTerugmelding_geeft501(String status) {
        given().contentType(ContentType.JSON)
                .header("Authorization", TOKEN)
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
    void verwerkTerugmelding_registreertBetrokkeneOnbekend() {
        given().contentType(ContentType.JSON)
                .header("Authorization", TOKEN)
                .body(Map.of("contactherstelId", UUID.randomUUID().toString(), "status", "afgerond"))
                .when()
                .post(PAD)
                .then()
                .statusCode(501);

        verify(logboekContext).setDataSubjectId("onbekend");
        verify(logboekContext).setDataSubjectType("ONBEKEND");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer test-callback-token-niet-voor-productie"})
    void verwerkTerugmelding_zonderHetTokenVanDeChs_geeft401(String authorization) {
        given().contentType(ContentType.JSON)
                .header("Authorization", authorization)
                .body(Map.of("contactherstelId", UUID.randomUUID().toString(), "status", "afgerond"))
                .when()
                .post(PAD)
                .then()
                .statusCode(401)
                .body("detail", equalTo("Geldig bearer token vereist"));
    }

    @Test
    void verwerkTerugmelding_statusBuitenDeEnum_geeft400() {
        given().contentType(ContentType.JSON)
                .header("Authorization", TOKEN)
                .body(Map.of("contactherstelId", UUID.randomUUID().toString(), "status", "bezorgd"))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);
    }

    @Test
    void verwerkTerugmelding_zonderContactherstelId_geeft400() {
        given().contentType(ContentType.JSON)
                .header("Authorization", TOKEN)
                .body(Map.of("status", "afgerond"))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);
    }
}
