package nl.rijksoverheid.moz.nmc;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Bewaakt dat de statuswaarden en redenen die een Dienstverlener in de feed en op de webhook kan krijgen
 * als echte enum in het gepubliceerde document staan, en wat er van de intakecontracten verdwenen is.
 * Bewaakt ook dat een afnemer het document zelf kan ophalen: als JSON, met CORS alleen op
 * {@code /q/openapi*} en met {@code API-Version}.
 * <p>
 * Toetst tegen {@code /q/openapi} en niet tegen {@code META-INF/openapi.yaml}: wat in de bron staat
 * zegt niets over wat een afnemer krijgt.
 */
@QuarkusTest
class GepubliceerdeSpecTest {

    private JsonPath spec;

    @BeforeEach
    void haalSpecOp() {
        spec = given().queryParam("format", "JSON")
                .when()
                .get("/q/openapi")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath();
    }

    // Gesorteerd vergeleken: alleen het lidmaatschap telt, niet de volgorde.
    @Test
    void notificatieStatusEnum_inGepubliceerdeSpec_dektElkeNotificatieStatus() {
        List<String> verwacht = Arrays.stream(NotificatieStatus.values())
                .map(NotificatieStatus::toApiValue)
                .sorted()
                .toList();

        assertEquals(verwacht, gepubliceerdeEnum("NotificatieStatus"));
    }

    @Test
    void redenEnum_inGepubliceerdeSpec_dektElkeReden() {
        List<String> verwacht =
                Arrays.stream(Reden.values()).map(Reden::toApiValue).sorted().toList();

        assertEquals(verwacht, gepubliceerdeEnum("Reden"));
    }

    // Het contactherstelcontract is een eigen bestand; zonder de samenvoeging ontbreekt het in Swagger UI.
    @Test
    void contactherstel_inGepubliceerdeSpec_staatNaastDeNotificaties() {
        Map<String, Object> paden = spec.getMap("paths");

        assertTrue(paden.containsKey("/api/nmc/v1/contactherstellen"), "POST contactherstellen ontbreekt");
        assertTrue(
                paden.containsKey("/api/nmc/v1/contactherstellen/{contactherstelId}"),
                "GET en PATCH contactherstellen/{contactherstelId} ontbreken");
        assertTrue(paden.containsKey("/api/nmc/v1/centraal/notificaties"), "de notificaties zijn verdrongen");
        assertEquals(
                List.of("gestart", "afgeleverd", "afgerond", "ingetrokken", "gefaald"),
                spec.getList("components.schemas.ContactherstelStatus.enum"));
        assertEquals("NotificatieManagementComponent API", spec.getString("info.title"));
    }

    // Elke operatie van contactherstel antwoordt 501 zolang dat niet gebouwd is.
    @Test
    void contactherstel_inGepubliceerdeSpec_beschrijftDe501() {
        String contactherstellen = "paths.'/api/nmc/v1/contactherstellen'";
        String contactherstel = "paths.'/api/nmc/v1/contactherstellen/{contactherstelId}'";

        for (String operatie :
                List.of(contactherstellen + ".post", contactherstel + ".get", contactherstel + ".patch")) {
            assertEquals(
                    "#/components/responses/NietGebouwd",
                    spec.getString(operatie + ".responses.'501'.'$ref'"),
                    operatie + " beschrijft geen 501");
        }

        assertNotNull(spec.get("components.responses.NietGebouwd"), "het antwoord NietGebouwd ontbreekt");
    }

    // Elk contract in META-INF wordt samengevoegd; het callbackcontract staat daarom in een andere map.
    @Test
    void notifynlCallback_staatNietInGepubliceerdeSpec() {
        Map<String, Object> paden = spec.getMap("paths");

        assertFalse(paden.containsKey("/api/nmc/v1/notifynl-callback"), "de NotifyNL-callback is gepubliceerd");
    }

    // De referentieId is het id van de notificatie naar buiten; het interne id staat niet in het antwoord.
    @Test
    void deIntakecontractenEisenEenReferentieIdEnGevenAlleenDieTerug() {
        for (String schema : List.of("NotificatieAanvraagRequest", "DecentraleNotificatieAanvraagRequest")) {
            String pad = "components.schemas." + schema;
            assertTrue(spec.getList(pad + ".required").contains("referentieId"), schema + " eist geen referentieId");
            assertEquals("uuid", spec.getString(pad + ".properties.referentieId.format"));
            assertFalse(spec.getMap(pad + ".properties").containsKey("dvRef"), schema + " kent dvRef nog");
        }

        for (String pad : List.of("/api/nmc/v1/centraal/notificaties", "/api/nmc/v1/decentraal/notificaties")) {
            assertNotNull(spec.get("paths.'" + pad + "'.post.responses.'409'"), pad + " beschrijft de 409 niet");
        }

        assertEquals(
                Set.of("referentieId"),
                spec.getMap("components.schemas.NotificatieResponse.properties").keySet());
    }

    // De statusupdate gaat naar de webhook uit het register; een callbackUrl per aanvraag bestaat niet meer.
    @Test
    void deIntakecontractenKennenGeenCallbackUrlMeer() {
        for (String schema : List.of("NotificatieAanvraagRequest", "DecentraleNotificatieAanvraagRequest")) {
            Map<String, Object> velden = spec.getMap("components.schemas." + schema + ".properties");
            assertNotNull(velden, "het schema " + schema + " ontbreekt in /q/openapi");
            assertFalse(velden.containsKey("callbackUrl"), schema + " hoort geen callbackUrl te hebben");
        }

        for (String pad : List.of("/api/nmc/v1/centraal/notificaties", "/api/nmc/v1/decentraal/notificaties")) {
            assertNull(spec.get("paths.'" + pad + "'.post.callbacks"), pad + " hoort geen callback te beschrijven");
        }

        assertNotNull(spec.get("paths.'/api/nmc/v1/notificaties/events'.get.callbacks.webhook"));
        assertNotNull(spec.get("paths.'/api/nmc/v1/.well-known/jwks.json'.get"));
    }

    // Het filter eist het token op elke controller; het contract moet dat per operatie zeggen.
    @Test
    void elkeOperatieVanEenDienstverlener_vraagtHetFscToegangstoken() {
        Map<String, Map<String, Map<String, Object>>> paden = spec.getMap("paths");
        int operaties = 0;

        for (Map.Entry<String, Map<String, Map<String, Object>>> pad : paden.entrySet()) {
            for (Map.Entry<String, Map<String, Object>> operatie :
                    pad.getValue().entrySet()) {
                if (!HTTP_METHODES.contains(operatie.getKey())) {
                    continue;
                }

                String naam = operatie.getKey() + " " + pad.getKey();
                Object security = operatie.getValue().get("security");

                assertEquals(List.of(Map.of("fscToegangstoken", List.of())), security, naam);
                Map<?, ?> antwoorden = (Map<?, ?>) operatie.getValue().get("responses");
                assertTrue(
                        antwoorden.keySet().containsAll(List.of("401", "403", "503")),
                        naam + ": " + antwoorden.keySet());
                operaties++;
            }
        }

        assertEquals(8, operaties, "elke operatie van het notificatie- en het contactherstelcontract");
        assertEquals("Fsc-Authorization", spec.getString("components.securitySchemes.fscToegangstoken.name"));
    }

    private static final List<String> HTTP_METHODES = List.of("get", "post", "put", "patch", "delete");

    // quarkus-http-problem vult een foutantwoord zonder content aan met een verwijzing naar een schema; Swagger UI
    // toont een resolverfout als dat schema niet in het document staat.
    @Test
    void elkeSchemaverwijzing_inGepubliceerdeSpec_bestaat() {
        String document = spec.prettify();
        Map<String, Object> schemas = spec.getMap("components.schemas");
        List<String> verwijzingen = java.util.regex.Pattern.compile("\"#/components/schemas/([^\"]+)\"")
                .matcher(document)
                .results()
                .map(m -> m.group(1))
                .distinct()
                .toList();

        assertFalse(verwijzingen.isEmpty(), "geen enkele schemaverwijzing gevonden; de test kijkt verkeerd");
        List<String> ontbrekend =
                verwijzingen.stream().filter(s -> !schemas.containsKey(s)).toList();
        assertEquals(List.of(), ontbrekend, "verwijzingen naar schema's die niet in /q/openapi staan");
    }

    // De server weigert een te grote body voordat de applicatie hem ziet, met een lege body.
    @Test
    void teGroteAanvraag_inGepubliceerdeSpec_heeftGeenBody() {
        for (String pad : List.of("/api/nmc/v1/centraal/notificaties", "/api/nmc/v1/decentraal/notificaties")) {
            String antwoord = "paths.'" + pad + "'.post.responses.'413'";
            assertNotNull(spec.get(antwoord), pad + " beschrijft geen 413");
            Map<String, Object> content = spec.getMap(antwoord + ".content");
            assertTrue(content == null || content.isEmpty(), pad + " beschrijft een body bij 413: " + content);
        }
    }

    // Een foutantwoord met eigen content houdt het schema uit het contract.
    @Test
    void foutantwoordMetContent_inGepubliceerdeSpec_verwijstNaarProblem() {
        assertEquals(
                "#/components/schemas/Problem",
                spec.getString("paths.'/api/nmc/v1/centraal/notificaties'.post.responses.'400'.content."
                        + "'application/problem+json'.schema.$ref"));
    }

    // De API Design Rules vragen het document in JSON; een client vraagt het op drie manieren.
    @ParameterizedTest
    @ValueSource(strings = {"/q/openapi?format=json", "/q/openapi.json"})
    void openapi_alsJsonGevraagd_isJson(String pad) {
        given().when().get(pad).then().statusCode(200).contentType(ContentType.JSON);
    }

    @Test
    void openapi_metAcceptJson_isJson() {
        given().accept(ContentType.JSON)
                .when()
                .get("/q/openapi")
                .then()
                .statusCode(200)
                .contentType(ContentType.JSON);
    }

    // Swagger UI of ReDoc op een ander domein leest het document vanuit de browser.
    @ParameterizedTest
    @ValueSource(strings = {"/q/openapi", "/q/openapi?format=json", "/q/openapi.json", "/q/openapi.yaml"})
    void openapi_vanEenAnderDomein_staatElkeOriginToe(String pad) {
        Response antwoord =
                given().header("Origin", "https://voorbeeld.example").get(pad);

        assertEquals(200, antwoord.getStatusCode());
        assertEquals(List.of("*"), antwoord.getHeaders().getValues("Access-Control-Allow-Origin"));
    }

    // Het document hoort bij de API: het draagt dezelfde versie als de antwoorden van de API, precies één keer.
    @ParameterizedTest
    @ValueSource(strings = {"/q/openapi", "/q/openapi?format=json", "/q/openapi.json", "/q/openapi.yaml"})
    void openapi_draagtDeVersieVanHetContract(String pad) {
        Response antwoord = given().get(pad);

        assertEquals(200, antwoord.getStatusCode());
        assertEquals(
                List.of(spec.getString("info.version")), antwoord.getHeaders().getValues("API-Version"));
    }

    // Een antwoord van de API krijgt de versie van ApiVersionFilter; de header van het document mag er niet
    // als tweede bij komen.
    @Test
    void api_draagtDeVersieEenKeer() {
        Response antwoord = given().get("/api/nmc/v1/notificaties/events");

        assertEquals(200, antwoord.getStatusCode());
        assertEquals(
                List.of(spec.getString("info.version")), antwoord.getHeaders().getValues("API-Version"));
    }

    // De CORS-header hoort alleen bij het document: de API en Swagger UI blijven same-origin.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/nmc/v1/notificaties/events",
                "/api/nmc/v1/.well-known/jwks.json",
                "/q/swagger-ui",
                "/q/health/ready"
            })
    void buitenHetOpenapiDocument_vanEenAnderDomein_geenCorsHeader(String pad) {
        Response antwoord =
                given().header("Origin", "https://voorbeeld.example").get(pad);

        assertEquals(200, antwoord.getStatusCode());
        assertEquals(List.of(), antwoord.getHeaders().getValues("Access-Control-Allow-Origin"));
    }

    private List<String> gepubliceerdeEnum(String schema) {
        List<Object> ruw = spec.getList("components.schemas." + schema + ".enum");
        assertNotNull(ruw, "het schema " + schema + " of zijn enum ontbreekt in /q/openapi");

        return ruw.stream().map(String::valueOf).sorted().toList();
    }
}
