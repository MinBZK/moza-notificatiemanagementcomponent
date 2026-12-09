package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.verifyNoInteractions;

import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.config.HttpClientConfig;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.api.ProfielApi;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** De intake is een aanname: 202 na de commit, zonder aanroep van de Profielservice of NotifyNL. */
@QuarkusTest
class CentraleNotificatieControllerTest {

    private static final String PAD = "/api/nmc/v1/centraal/notificaties";

    @InjectMock
    @RestClient
    ProfielApi profielApi;

    @InjectMock
    @RestClient
    SendAMessageApi sendAMessageApi;

    @Inject
    Sleutelbeheer sleutelbeheer;

    @BeforeEach
    void setUp() {
        TestDatabase.leeg();
    }

    @Test
    void notificatieAannemen_happyFlow_retourneert202EnPlantDeVerzendtaak() {
        String id = given().contentType(ContentType.JSON)
                .body(aanvraag("Stuurgroep Agenda", "\"dienst\": \"Parkeervergunning\","))
                .when()
                .post(PAD)
                .then()
                .statusCode(202)
                .header("API-Version", ConfigProvider.getConfig().getValue("mp.openapi.info.version", String.class))
                .body("referentieId", notNullValue())
                .body("notificatieId", nullValue())
                .extract()
                .path("referentieId");

        // De referentie uit het antwoord is die uit de aanvraag: de notificatie staat eronder opgeslagen.
        Notificatie notificatie = LeesHelper.notificatieMetReferentie(UUID.fromString(id));
        assertEquals(NotificatieStatus.AANGENOMEN, notificatie.getStatus());
        assertNotEquals(UUID.fromString(id), notificatie.getId(), "het interne id gaat niet naar buiten");
        assertEquals(
                notificatie.getId(), LeesHelper.enigeTaak(TaakSoort.VERZENDEN).getNotificatieId());
        verifyNoInteractions(profielApi, sendAMessageApi);
    }

    // De controller vertaalt het type uit de aanvraag naar de soort ontvanger die versleuteld op de rij komt.
    @ParameterizedTest
    @CsvSource({"BSN, 123456782", "KVK, 12345678", "RSIN, 123456789"})
    void notificatieAannemen_elkIdentificatieType_bewaartDeOntvangerMetDieSoort(String type, String nummer) {
        String id = given().contentType(ContentType.JSON)
                .body(aanvraagMetIdentificatie(type, nummer))
                .when()
                .post(PAD)
                .then()
                .statusCode(202)
                .extract()
                .path("referentieId");

        Notificatie notificatie = LeesHelper.notificatieMetReferentie(UUID.fromString(id));
        assertEquals(
                new Ontvanger(Ontvanger.Soort.valueOf(type), nummer),
                sleutelbeheer.ontsleutelOntvanger(notificatie.getId(), notificatie.getVersleuteldeGegevens()));
    }

    @Test
    void notificatieAannemen_onbekendIdentificatieType_retourneert400() {
        given().contentType(ContentType.JSON)
                .body(aanvraagMetIdentificatie("PASPOORT", "12345678"))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    @Test
    void notificatieAannemen_zonderDienst_retourneert202() {
        given().contentType(ContentType.JSON)
                .body(aanvraag("Stuurgroep Agenda", ""))
                .when()
                .post(PAD)
                .then()
                .statusCode(202);
    }

    @Test
    void notificatieAannemen_leegIdentificatieNummer_retourneert400() {
        given().contentType(ContentType.JSON)
                .body("""
                        {
                          "referentieId": "%s",
                          "identificatieType": "KVK",
                          "identificatieNummer": " ",
                          "berichtType": "Stuurgroep Agenda"
                        }
                        """.formatted(UUID.randomUUID()))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);
    }

    // Een KVK-nummer is 8 cijfers, een BSN 8 of 9 en een RSIN 9; al het andere is geen nummer.
    @ParameterizedTest
    @ValueSource(strings = {"1234567", "1234567890", "1234567a", "12.345.678", " 12345678", "12345678 ", "１２３４５６７８"})
    void notificatieAannemen_identificatieNummerGeen8Of9Cijfers_retourneert400(String nummer) {
        given().contentType(ContentType.JSON)
                .body(aanvraagMetNummer(nummer))
                .when()
                .post(PAD)
                .then()
                .statusCode(400);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345678", "123456789", "012345678"})
    void notificatieAannemen_identificatieNummerVan8Of9Cijfers_retourneert202(String nummer) {
        given().contentType(ContentType.JSON)
                .body(aanvraagMetNummer(nummer))
                .when()
                .post(PAD)
                .then()
                .statusCode(202);
    }

    // De Profielservice wijst deze waarden met een 400 af; de intake weigert ze daarom zelf.
    @ParameterizedTest
    @ValueSource(strings = {"\"dienst\": \" \"", "\"dienst\": \"Parkeer\\nvergunning\""})
    void notificatieAannemen_dienstBlancoOfMetRegeleinde_retourneert400(String velden) {
        given().contentType(ContentType.JSON)
                .body("{\"referentieId\": \"" + UUID.randomUUID()
                        + "\", \"identificatieType\": \"KVK\", \"identificatieNummer\": \"12345678\", " + velden
                        + ", \"berichtType\": \"Stuurgroep Agenda\"}")
                .when()
                .post(PAD)
                .then()
                .statusCode(400);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    // Boven de grens van quarkus.http.limits.max-body-size leest de server de body niet in. Met
    // Expect: 100-continue wacht de client op het antwoord voordat hij de body stuurt; zonder dat
    // verbreekt de server de verbinding terwijl de client nog aan het sturen is.
    @Test
    void notificatieAannemen_bodyGroterDan1MB_retourneert413() {
        given().config(RestAssured.config()
                        .httpClient(
                                HttpClientConfig.httpClientConfig().setParam("http.protocol.expect-continue", true)))
                .contentType(ContentType.JSON)
                .body(aanvraagMetBerichtgegevens("{ \"naam\": \"" + "x".repeat(1024 * 1024) + "\" }"))
                .when()
                .post(PAD)
                .then()
                .statusCode(413);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    // De grootste geldige aanvraag blijft ruim onder de grens op de body.
    @Test
    void notificatieAannemen_grootsteGeldigeBerichtgegevens_retourneert202() {
        String berichtgegevens = IntStream.range(0, 50)
                .mapToObj(i -> "\"" + "n".repeat(98) + "%02d".formatted(i) + "\": \"" + "x".repeat(2000) + "\"")
                .collect(Collectors.joining(", ", "{ ", " }"));

        given().contentType(ContentType.JSON)
                .body(aanvraagMetBerichtgegevens(berichtgegevens))
                .when()
                .post(PAD)
                .then()
                .statusCode(202);
    }

    @Test
    void notificatieAannemen_naamEnWaardeVanBerichtgegevenOpDeGrens_retourneert202() {
        given().contentType(ContentType.JSON)
                .body(aanvraagMetBerichtgegevens("{ \"" + "n".repeat(100) + "\": \"" + "x".repeat(2000) + "\" }"))
                .when()
                .post(PAD)
                .then()
                .statusCode(202);
    }

    private static String aanvraagMetBerichtgegevens(String berichtgegevens) {
        return """
                {
                  "referentieId": "%s",
                  "identificatieType": "KVK",
                  "identificatieNummer": "12345678",
                  "berichtType": "Stuurgroep Agenda",
                  "berichtgegevens": %s
                }
                """.formatted(UUID.randomUUID(), berichtgegevens);
    }

    private static String aanvraag(String berichtType, String extraVeld) {
        return """
                {
                  "referentieId": "%s",
                  "identificatieType": "KVK",
                  "identificatieNummer": "12345678",
                  %s
                  "berichtType": "%s",
                  "berichtgegevens": { "naam": "Voorbeeld BV" }
                }
                """.formatted(UUID.randomUUID(), extraVeld, berichtType);
    }

    private static String aanvraagMetNummer(String identificatieNummer) {
        return aanvraagMetIdentificatie("KVK", identificatieNummer);
    }

    private static String aanvraagMetIdentificatie(String identificatieType, String identificatieNummer) {
        return """
                {
                  "referentieId": "%s",
                  "identificatieType": "%s",
                  "identificatieNummer": "%s",
                  "berichtType": "Stuurgroep Agenda"
                }
                """.formatted(UUID.randomUUID(), identificatieType, identificatieNummer);
    }
}
