package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import nl.rijksoverheid.moz.nmc.FscIngeschakeldProfiel;
import nl.rijksoverheid.moz.nmc.repository.BevestigingRepository;
import nl.rijksoverheid.moz.nmc.service.toegang.FscSleutelsOnbereikbaarException;
import nl.rijksoverheid.moz.nmc.service.toegang.FscTokenValidator;
import nl.rijksoverheid.moz.nmc.testhelper.FscManagerStub;
import nl.rijksoverheid.moz.nmc.testhelper.FscManagerStub.Sleutel;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.LogVanger;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** De controle van het FSC-toegangstoken op de echte paden, met twee dienstverleners in het register. */
@QuarkusTest
@TestProfile(FscIngeschakeldProfiel.class)
class FscToegangFilterTest {

    private static final String DECENTRAAL = "/api/nmc/v1/decentraal/notificaties";
    private static final String FEED = "/api/nmc/v1/notificaties/events";
    private static final String JWKS = "/api/nmc/v1/.well-known/jwks.json";
    private static final String CONTACTHERSTEL = "/api/nmc/v1/contactherstellen/" + UUID.randomUUID();

    private static final UUID DV_A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    private static final UUID DV_B = UUID.fromString("00000000-0000-4000-8000-00000000000b");
    private static final String OIN_A = "00000001111111111000";
    private static final String OIN_B = "00000002222222222000";
    private static final String OIN_ONBEKEND = "00000003333333333000";
    private static final String API_VERSIE =
            ConfigProvider.getConfig().getValue("mp.openapi.info.version", String.class);

    private static final String AANVRAAG = """
            {
              "referentieId": "%s",
              "emailAdres": "burger@example.nl",
              "berichtType": "Stuurgroep Agenda",
              "berichtgegevens": { "naam": "Voorbeeld BV" }
            }
            """;

    private static String aanvraag() {
        return aanvraag(UUID.randomUUID());
    }

    private static String aanvraag(UUID referentieId) {
        return AANVRAAG.formatted(referentieId);
    }

    @ConfigProperty(name = FscIngeschakeldProfiel.PRIVATE_SLEUTEL)
    String privateSleutel;

    @Inject
    EntityManager entityManager;

    @Inject
    BevestigingRepository bevestigingRepository;

    @InjectSpy
    FscTokenValidator validator;

    private Sleutel sleutel;

    @BeforeEach
    void setUp() {
        sleutel = Sleutel.rsaUitPrivaat(FscIngeschakeldProfiel.DUIM, privateSleutel);
        TestDatabase.leeg();
        QuarkusTransaction.requiringNew().run(() -> {
            TaakFixtures.voegDienstverlenerToe(entityManager, DV_A, OIN_A, "Dienstverlener A");
            TaakFixtures.voegDienstverlenerToe(entityManager, DV_B, OIN_B, "Dienstverlener B");
        });
    }

    @Test
    void aanname_metTokenVanEenDienstverlenerUitHetRegister_koppeltDeNotificatieAanDieDienstverlener() {
        UUID vanA = neemAan(OIN_A);
        UUID vanB = neemAan(OIN_B);

        assertEquals(DV_A, LeesHelper.notificatie(vanA).getDvId());
        assertEquals(DV_B, LeesHelper.notificatie(vanB).getDvId());
    }

    // De naam waarmee de Profielservice de voorkeur kiest, komt uit de rij van het OIN. Een aanvraag die het
    // vervallen veld dienstverlener nog meestuurt, wordt aangenomen, maar het veld telt niet mee.
    @Test
    void centraleAanname_neemtDeNaamUitHetRegisterVanHetOin_nietUitDeAanvraag() {
        String aanvraag = """
                {"referentieId": "%s", "identificatieType": "KVK", "identificatieNummer": "12345678",
                 "dienst": "Parkeervergunning", "berichtType": "Demo template"}""";
        String metVervallenVeld = aanvraag.replace("{", "{\"dienstverlener\": \"Dienstverlener A\", ");

        UUID vanA = neemAanCentraal(OIN_A, aanvraag.formatted(UUID.randomUUID()));
        UUID vanB = neemAanCentraal(OIN_B, metVervallenVeld.formatted(UUID.randomUUID()));

        assertEquals("Dienstverlener A", LeesHelper.notificatie(vanA).getDienstverlenerNaam());
        assertEquals("Dienstverlener B", LeesHelper.notificatie(vanB).getDienstverlenerNaam());
    }

    @Test
    void aanname_tokenMetBearerVooraf_wordtAangenomen() {
        given().header(FscToegangFilter.HEADER, "Bearer " + token(OIN_A))
                .contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(202);
    }

    @ParameterizedTest
    @ValueSource(strings = {DECENTRAAL, "/api/nmc/v1/centraal/notificaties", "/api/nmc/v1/contactherstellen"})
    void aanname_zonderToken_geeft401EnSlaatNietsOp(String pad) {
        given().contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(pad)
                .then()
                .statusCode(401)
                .contentType("application/problem+json")
                .header("WWW-Authenticate", "Bearer")
                .header("API-Version", API_VERSIE);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    @ParameterizedTest
    @ValueSource(strings = {FEED, JWKS, "/api/nmc/v1/contactherstellen/3f0e7a52-6f0b-4d0e-9d8c-1c2b3a4d5e6f"})
    void lezen_zonderToken_geeft401(String pad) {
        given().when().get(pad).then().statusCode(401);
    }

    // Het OpenAPI-document is geen controller: een client als Swagger UI of ReDoc leest het zonder token.
    @ParameterizedTest
    @ValueSource(strings = {"/q/openapi", "/q/openapi?format=json", "/q/openapi.json"})
    void openapi_zonderToken_isBereikbaar(String pad) {
        given().when().get(pad).then().statusCode(200).body(containsString("NotificatieManagementComponent API"));
    }

    // Quarkus beantwoordt OPTIONS zelf, vóór het filter: het antwoord noemt de methodes van het pad en
    // heeft geen inhoud.
    @Test
    void options_zonderToken_geeftDeMethodesZonderInhoud() {
        given().when()
                .options(DECENTRAAL)
                .then()
                .statusCode(200)
                .header("Allow", containsString("POST"))
                .body(emptyString());
    }

    @Test
    void bevestigen_zonderToken_geeft401() {
        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"x\"}")
                .when()
                .put(FEED + "/bevestiging")
                .then()
                .statusCode(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "geen-token", "Bearer ", "Bearer geen-token"})
    void aanname_headerZonderBruikbaarToken_geeft401(String header) {
        given().header(FscToegangFilter.HEADER, header)
                .contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(401);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    @Test
    void aanname_tokenVanEenAndereSleutel_geeft401ZonderDeRedenTeNoemen() {
        String vervalst = sleutel.vervalsing().token(FscManagerStub.claims(OIN_A, Instant.now()));

        given().header(FscToegangFilter.HEADER, vervalst)
                .contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(401)
                .body("detail", not(containsString("handtekening")));

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    @Test
    void aanname_verlopenToken_geeft401() {
        JwtClaims claims = FscManagerStub.claims(OIN_A, Instant.now().minusSeconds(3600));

        given().header(FscToegangFilter.HEADER, sleutel.token(claims))
                .contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(401);
    }

    @Test
    void aanname_oinDatNietInHetRegisterStaat_geeft403EnSlaatNietsOp() {
        metToken(OIN_ONBEKEND)
                .contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .header("API-Version", API_VERSIE);

        assertEquals(0, LeesHelper.aantalNotificaties());
    }

    // De dienstverlener uit nmc.dienstverlener.id is er alleen voor een omgeving zonder tokencontrole.
    @Test
    void aanname_oinVanDeGeconfigureerdeDienstverlener_telt_alsElkAnderOin() {
        UUID id = neemAan("00000000000000000000");

        assertEquals(NotificatieFixtures.DV_ID, LeesHelper.notificatie(id).getDvId());
    }

    @Test
    void eventfeed_toontAlleenDeEventsVanDeEigenDienstverlener() {
        neemAan(OIN_A);

        metToken(OIN_A).when().get(FEED).then().statusCode(200).body("events", hasSize(1));
        metToken(OIN_B).when().get(FEED).then().statusCode(200).body("events", hasSize(0));
    }

    // Een referentieId is uniek over alle dienstverleners: dezelfde referentie van een ander krijgt een 409.
    @Test
    void aanname_tweeDienstverlenersMetDezelfdeReferentieId_alleenDeEersteWordtAangenomen() {
        UUID referentieId = UUID.randomUUID();

        UUID vanA = neemAan(OIN_A, referentieId);

        metToken(OIN_B)
                .contentType(ContentType.JSON)
                .body(aanvraag(referentieId))
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(409);

        assertEquals(DV_A, LeesHelper.notificatie(vanA).getDvId());
        assertEquals(1, LeesHelper.aantalNotificaties());
    }

    // Elke dienstverlener ziet in zijn events zijn eigen referentieId als subject, niet het interne id.
    @Test
    void eventfeed_subjectIsDeReferentieIdVanDeDienstverlener() {
        UUID referentieId = UUID.randomUUID();
        neemAan(OIN_A, referentieId);

        metToken(OIN_A)
                .when()
                .get(FEED)
                .then()
                .statusCode(200)
                .body("events", hasSize(1))
                .body("events[0].subject", equalTo(referentieId.toString()));
    }

    @Test
    void aanname_quotumVanEenDienstverlenerBereikt_weigertAlleenDieDienstverlener() {
        QuarkusTransaction.requiringNew().run(() -> TaakFixtures.zetQuotumPerDag(entityManager, DV_A, 1));
        neemAan(OIN_A);

        metToken(OIN_A)
                .contentType(ContentType.JSON)
                .body(aanvraag())
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(429);
        UUID vanB = neemAan(OIN_B);

        assertEquals(DV_B, LeesHelper.notificatie(vanB).getDvId());
        assertEquals(2, LeesHelper.aantalNotificaties());
    }

    @Test
    void aanname_quotumVanEenDienstverlener_teltDeNotificatiesVanEenAnderNietMee() {
        QuarkusTransaction.requiringNew().run(() -> TaakFixtures.zetQuotumPerDag(entityManager, DV_A, 1));
        neemAan(OIN_B);
        neemAan(OIN_B);

        UUID vanA = neemAan(OIN_A);

        assertEquals(DV_A, LeesHelper.notificatie(vanA).getDvId());
    }

    @Test
    void bevestiging_schrijftAlleenDePositieVanDeEigenDienstverlener() {
        neemAan(OIN_A);
        neemAan(OIN_B);
        String cursor = metToken(OIN_A)
                .when()
                .get(FEED)
                .then()
                .statusCode(200)
                .extract()
                .path("cursor");

        metToken(OIN_A)
                .contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + cursor + "\"}")
                .when()
                .put(FEED + "/bevestiging")
                .then()
                .statusCode(204);

        assertEquals(cursor, bevestigdeCursor(DV_A).orElseThrow());
        assertEquals(Optional.empty(), bevestigdeCursor(DV_B));
    }

    @Test
    void contactherstel_metToken_bereiktDeController() {
        metToken(OIN_A).when().get(CONTACTHERSTEL).then().statusCode(501);
    }

    @Test
    void aanname_jwksNietOpTeHalen_geeft503EnLogtDeOorzaak() {
        doThrow(new FscSleutelsOnbereikbaarException("storing", new IOException("geen verbinding")))
                .when(validator)
                .valideer(anyString());

        assertEquals(
                List.of("Het FSC-toegangstoken is niet te controleren: storing"
                        + " (java.io.IOException: geen verbinding)"),
                foutenBijAanname503());
    }

    // Weigert de validator na de storingstolerantie zonder zelf op te halen, dan is er geen oorzaak; de
    // logregel krijgt dan geen "(null)".
    @Test
    void aanname_sleutelsOnbereikbaarZonderOorzaak_geeft503ZonderOorzaakInDeLog() {
        doThrow(new FscSleutelsOnbereikbaarException("storing")).when(validator).valideer(anyString());

        assertEquals(List.of("Het FSC-toegangstoken is niet te controleren: storing"), foutenBijAanname503());
    }

    private List<String> foutenBijAanname503() {
        try (LogVanger vanger = LogVanger.van(FscToegangFilter.class)) {
            metToken(OIN_A)
                    .contentType(ContentType.JSON)
                    .body(aanvraag())
                    .when()
                    .post(DECENTRAAL)
                    .then()
                    .statusCode(503)
                    .contentType("application/problem+json")
                    .header("API-Version", API_VERSIE);

            assertEquals(0, LeesHelper.aantalNotificaties());

            return vanger.regelsOpNiveau(Level.SEVERE);
        }
    }

    @Test
    void jwksVanDeWebhook_metToken_geeftDeSleutels() {
        metToken(OIN_A).when().get(JWKS).then().statusCode(200).body("keys", hasSize(1));
    }

    @Test
    void jwksVanDeWebhook_oinDatNietInHetRegisterStaat_geeft403() {
        metToken(OIN_ONBEKEND).when().get(JWKS).then().statusCode(403);
    }

    // NotifyNL roept de callback aan vanaf internet, met het eigen bearer-token en zonder FSC.
    @Test
    void notifyNLCallback_zonderFscToken_wordtAlleenOpHetEigenTokenGetoetst() {
        String receipt = "{\"id\": \"" + UUID.randomUUID() + "\", \"status\": \"delivered\"}";

        given().contentType(ContentType.JSON)
                .body(receipt)
                .header("Authorization", "Bearer test-callback-token-niet-voor-productie")
                .when()
                .post("/api/nmc/v1/notifynl-callback")
                .then()
                .statusCode(204);
        given().contentType(ContentType.JSON)
                .body(receipt)
                .when()
                .post("/api/nmc/v1/notifynl-callback")
                .then()
                .statusCode(401)
                .body("detail", equalTo("Geldig bearer token vereist"));
    }

    private UUID neemAan(String oin) {
        return neemAan(oin, UUID.randomUUID());
    }

    /** Neemt een notificatie aan en geeft haar interne id terug. */
    private UUID neemAan(String oin, UUID referentieId) {
        metToken(oin)
                .contentType(ContentType.JSON)
                .body(aanvraag(referentieId))
                .when()
                .post(DECENTRAAL)
                .then()
                .statusCode(202)
                .body("referentieId", equalTo(referentieId.toString()));

        return interneId(oin, referentieId);
    }

    private static UUID interneId(String oin, UUID referentieId) {
        UUID dvId = Map.of(OIN_A, DV_A, OIN_B, DV_B).getOrDefault(oin, NotificatieFixtures.DV_ID);

        return LeesHelper.notificatiesMetReferentie(referentieId).stream()
                .filter(notificatie -> notificatie.getDvId().equals(dvId))
                .findFirst()
                .orElseThrow()
                .getId();
    }

    private UUID neemAanCentraal(String oin, String aanvraag) {
        String referentieId = metToken(oin)
                .contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post("/api/nmc/v1/centraal/notificaties")
                .then()
                .statusCode(202)
                .extract()
                .path("referentieId");

        return interneId(oin, UUID.fromString(referentieId));
    }

    private Optional<String> bevestigdeCursor(UUID dvId) {
        return QuarkusTransaction.requiringNew()
                .call(() -> bevestigingRepository.findByIdOptional(dvId))
                .map(bevestiging -> bevestiging.getCursor().codeer());
    }

    private RequestSpecification metToken(String oin) {
        return given().header(FscToegangFilter.HEADER, token(oin));
    }

    private String token(String oin) {
        return sleutel.token(FscManagerStub.claims(oin, Instant.now()));
    }
}
