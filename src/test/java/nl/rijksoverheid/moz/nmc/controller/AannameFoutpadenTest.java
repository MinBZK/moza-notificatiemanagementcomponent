package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import java.util.Locale;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameService;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * De foutpaden die de centrale en de decentrale aanname elk apart dragen: een eigen catch in de
 * controller en eigen grenzen in het schema. Elke test draait daarom over beide paden.
 */
@QuarkusTest
class AannameFoutpadenTest {

    private static final String PROBLEM_JSON = "application/problem+json";
    // De versie uit het contract; ook een foutantwoord draagt hem.
    private static final String API_VERSIE =
            ConfigProvider.getConfig().getValue("mp.openapi.info.version", String.class);

    enum Intake {
        CENTRAAL("/api/nmc/v1/centraal/notificaties", "identificatieNummer", """
                "identificatieType": "KVK",
                "identificatieNummer": "12345678","""),
        DECENTRAAL("/api/nmc/v1/decentraal/notificaties", "emailAdres", """
                "emailAdres": "burger@example.nl",""");

        private final String pad;
        private final String verplichtVeld;
        private final String ontvangerVelden;

        Intake(String pad, String verplichtVeld, String ontvangerVelden) {
            this.pad = pad;
            this.verplichtVeld = verplichtVeld;
            this.ontvangerVelden = ontvangerVelden;
        }

        String aanvraag(String berichtType, String berichtgegevens) {
            return "{ \"referentieId\": \"%s\", %s \"berichtType\": \"%s\", \"berichtgegevens\": %s }"
                    .formatted(UUID.randomUUID(), ontvangerVelden, berichtType, berichtgegevens);
        }

        // De referentieId als ruwe JSON-waarde, zodat ook een ontbrekende of ongeldige waarde past.
        String aanvraagMetReferentieId(String referentieVeld) {
            return "{ %s %s \"berichtType\": \"Stuurgroep Agenda\", \"berichtgegevens\": { \"naam\": \"Voorbeeld BV\" } }"
                    .formatted(referentieVeld, ontvangerVelden);
        }

        String aanvraagMetReferentieId(UUID referentieId) {
            return aanvraagMetReferentieId("\"referentieId\": \"" + referentieId + "\",");
        }

        String aanvraag() {
            return aanvraag("Stuurgroep Agenda", "{ \"naam\": \"Voorbeeld BV\" }");
        }

        String aanvraagZonderVerplichtVeld() {
            return "{ \"referentieId\": \"%s\", \"identificatieType\": \"KVK\", \"berichtType\": \"Stuurgroep Agenda\" }"
                    .formatted(UUID.randomUUID());
        }
    }

    @InjectSpy
    AannameService aannameService;

    @BeforeEach
    void setUp() {
        TestDatabase.leeg();
    }

    @AfterEach
    void quotumWeg() {
        TaakFixtures.zetQuotumPerDag(null);
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_quotumBereikt_retourneert429MetEigenType(Intake intake) {
        TaakFixtures.zetQuotumPerDag(1);
        given().contentType(ContentType.JSON)
                .body(intake.aanvraag())
                .when()
                .post(intake.pad)
                .then()
                .statusCode(202);

        given().contentType(ContentType.JSON)
                .body(intake.aanvraag())
                .when()
                .post(intake.pad)
                .then()
                .statusCode(429)
                .header("API-Version", API_VERSIE)
                .contentType(PROBLEM_JSON)
                .body("type", equalTo("https://mijnoverheidzakelijk.nl/nmc/problemen/quotum-overschreden"));

        assertEquals(1, LeesHelper.aantalNotificaties());
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_meerDan50Berichtgegevens_retourneert400OpBerichtgegevens(Intake intake) {
        StringBuilder gegevens = new StringBuilder("{");
        for (int i = 1; i <= 51; i++) {
            gegevens.append(i > 1 ? ", " : "").append("\"v").append(i).append("\": \"x\"");
        }
        gegevens.append("}");

        weigertOpVeld(intake, intake.aanvraag("Stuurgroep Agenda", gegevens.toString()), "berichtgegevens");
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_berichtgegevenLangerDan2000Tekens_retourneert400OpBerichtgegevens(Intake intake) {
        String gegevens = "{ \"naam\": \"" + "x".repeat(2001) + "\" }";

        weigertOpVeld(intake, intake.aanvraag("Stuurgroep Agenda", gegevens), "berichtgegevens");
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_naamVanBerichtgegevenLangerDan100Tekens_retourneert400OpBerichtgegevens(Intake intake) {
        String gegevens = "{ \"" + "n".repeat(101) + "\": \"Voorbeeld BV\" }";

        weigertOpVeld(intake, intake.aanvraag("Stuurgroep Agenda", gegevens), "berichtgegevens");
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_verplichtVeldVanDeOntvangerOntbreekt_retourneert400OpDatVeld(Intake intake) {
        given().contentType(ContentType.JSON)
                .body(intake.aanvraagZonderVerplichtVeld())
                .when()
                .post(intake.pad)
                .then()
                .statusCode(400)
                .contentType(PROBLEM_JSON)
                .body("field", equalTo(intake.verplichtVeld));

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_onbekendBerichtType_retourneert400AlsProblem(Intake intake) {
        given().contentType(ContentType.JSON)
                .body(intake.aanvraag("Bestaat Niet", "{}"))
                .when()
                .post(intake.pad)
                .then()
                .statusCode(400)
                .contentType(PROBLEM_JSON)
                .body("title", equalTo("Notificatie niet aangenomen."))
                .body("detail", containsString("Bestaat Niet"));

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    // Een herhaling na een antwoord dat niet aankwam: de 409 zegt dat de eerste aanvraag is aangenomen.
    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_zelfdeReferentieIdOpnieuw_retourneert409MetEigenTypeEnMaaktNietsAan(Intake intake) {
        UUID referentieId = UUID.randomUUID();
        given().contentType(ContentType.JSON)
                .body(intake.aanvraagMetReferentieId(referentieId))
                .when()
                .post(intake.pad)
                .then()
                .statusCode(202)
                .body("referentieId", equalTo(referentieId.toString()));

        given().contentType(ContentType.JSON)
                .body(intake.aanvraagMetReferentieId(referentieId))
                .when()
                .post(intake.pad)
                .then()
                .statusCode(409)
                .header("API-Version", API_VERSIE)
                .contentType(PROBLEM_JSON)
                .body("type", equalTo("https://mijnoverheidzakelijk.nl/nmc/problemen/referentie-id-bestaat-al"))
                .body("title", equalTo("ReferentieId bestaat al"))
                .body(
                        "detail",
                        equalTo("Er is al een notificatie aangenomen met referentieId " + referentieId
                                + ". Elke notificatie moet een unieke referentieId hebben."));

        assertEquals(1, LeesHelper.aantalNotificaties());
        assertEquals(1, LeesHelper.aantalTaken());
    }

    // De 409 telt niet voor het quotum: na de herhaling past er nog precies één nieuwe notificatie in.
    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_herhaaldeReferentieId_teltNietMeeVoorHetQuotum(Intake intake) {
        TaakFixtures.zetQuotumPerDag(2);
        UUID referentieId = UUID.randomUUID();

        for (int verwacht : new int[] {202, 409, 409}) {
            given().contentType(ContentType.JSON)
                    .body(intake.aanvraagMetReferentieId(referentieId))
                    .when()
                    .post(intake.pad)
                    .then()
                    .statusCode(verwacht);
        }

        given().contentType(ContentType.JSON)
                .body(intake.aanvraag())
                .when()
                .post(intake.pad)
                .then()
                .statusCode(202);
        assertEquals(2, LeesHelper.aantalNotificaties());
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_zonderReferentieId_retourneert400OpReferentieId(Intake intake) {
        given().contentType(ContentType.JSON)
                .body(intake.aanvraagMetReferentieId(""))
                .when()
                .post(intake.pad)
                .then()
                .log()
                .ifValidationFails()
                .statusCode(400)
                .contentType(PROBLEM_JSON)
                .body("field", equalTo("referentieId"));

        weigertOpVeld(intake, intake.aanvraagMetReferentieId("\"referentieId\": null,"), "referentieId");
    }

    // Hoofd- en kleine letters zijn dezelfde UUID: het antwoord is de vorm in kleine letters, en dezelfde
    // referentie in een andere schrijfwijze is een herhaling.
    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_referentieIdInHoofdletters_geeftKleineLettersTerugEnIsDezelfdeReferentie(Intake intake) {
        UUID referentieId = UUID.randomUUID();
        String hoofdletters = "\"referentieId\": \"" + referentieId.toString().toUpperCase(Locale.ROOT) + "\",";

        given().contentType(ContentType.JSON)
                .body(intake.aanvraagMetReferentieId(hoofdletters))
                .when()
                .post(intake.pad)
                .then()
                .statusCode(202)
                .body("referentieId", equalTo(referentieId.toString()));

        given().contentType(ContentType.JSON)
                .body(intake.aanvraagMetReferentieId(referentieId))
                .when()
                .post(intake.pad)
                .then()
                .statusCode(409);
        assertEquals(1, LeesHelper.aantalNotificaties());
    }

    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_referentieIdGeenUuid_retourneert400(Intake intake) {
        // De laatste twee leest Jackson zelf wel als UUID: 24 tekens base64 en 32 tekens zonder streepjes.
        for (String waarde : new String[] {
            "\"order-1\"",
            "\"\"",
            "\"3f1a2b4c-5d6e-4f70-8a9b\"",
            "12345",
            "\"AAAAAAAAAAAAAAAAAAAAAA==\"",
            "\"3f1a2b4c5d6e4f708a9b0c1d2e3f4a5b\""
        }) {
            given().contentType(ContentType.JSON)
                    .body(intake.aanvraagMetReferentieId("\"referentieId\": " + waarde + ","))
                    .when()
                    .post(intake.pad)
                    .then()
                    .statusCode(400);
        }

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    // De melding van de oorzaak kan gegevens uit de aanvraag of de database bevatten en gaat niet mee.
    @ParameterizedTest
    @EnumSource(Intake.class)
    void aanname_onverwachteFout_retourneert500ZonderDeOorzaakTeNoemen(Intake intake) {
        doThrow(new IllegalStateException("verbinding met db-host-1 verbroken"))
                .when(aannameService)
                .neemAan(any());

        given().contentType(ContentType.JSON)
                .body(intake.aanvraag())
                .when()
                .post(intake.pad)
                .then()
                .statusCode(500)
                .header("API-Version", API_VERSIE)
                .contentType(PROBLEM_JSON)
                .body("title", equalTo("Aannamefout"))
                .body("detail", equalTo("Er kan momenteel geen notificatie worden aangenomen"))
                .body(not(containsString("db-host-1")));
    }

    private static void weigertOpVeld(Intake intake, String aanvraag, String veld) {
        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(intake.pad)
                .then()
                .statusCode(400)
                .contentType(PROBLEM_JSON)
                .body("violations.field", hasItem(containsString(veld)));

        assertEquals(0, LeesHelper.aantalNotificaties());
    }
}
