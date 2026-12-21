package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.ChsNietIngesteldProfiel;
import org.junit.jupiter.api.Test;

/**
 * Het starten zonder ingestelde CHS, zoals de applicatie standaard draait. Zonder mock van de client:
 * de test toetst ook dat de applicatie start met een lege {@code quarkus.rest-client.chs.url}.
 */
@QuarkusTest
@TestProfile(ChsNietIngesteldProfiel.class)
class ContactherstelZonderChsOpstartTest {

    @Test
    void contactherstelStarten_zonderChs_geeft501() {
        Map<String, Object> aanvraag = Map.of(
                "identificatieType", "KVK",
                "identificatieNummer", "12345678",
                "emailAdres", "ontvanger@example.nl",
                "notificatieId", UUID.randomUUID().toString(),
                "berichtsoort", "kennisgeving",
                "notificatieStatus", "niet-bezorgbaar");

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post("/api/nmc/v1/contactherstellen")
                .then()
                .statusCode(501)
                .body("detail", equalTo("Contactherstel starten is nog niet geïmplementeerd"));
    }
}
