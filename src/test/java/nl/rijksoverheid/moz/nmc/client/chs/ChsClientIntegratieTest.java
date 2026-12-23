package nl.rijksoverheid.moz.nmc.client.chs;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.Organisatie;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;

/**
 * De echte gegenereerde CHS-client tegen een HTTP-endpoint. De andere tests vervangen de client
 * door een mock en zien dus niet of url, token en serialisatie bij de CHS aankomen.
 */
@QuarkusTest
@QuarkusTestResource(value = ChsClientIntegratieTest.NepChs.class, restrictToAnnotatedClass = true)
class ChsClientIntegratieTest {

    private static final String TOKEN = "nep-chs-token-niet-voor-productie";
    private static final String CONTACTHERSTEL_ID = "a11009e4-0000-4000-8000-000000000001";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Inject
    ChsAdapter adapter;

    @ConfigProperty(name = "nmc.chs.url")
    String chsUrl;

    @Test
    void start_stuurtTokenEnAanvraagNaarDeChs() throws IOException {
        UUID notificatieId = UUID.randomUUID();

        StartContactherstelResponse antwoord = adapter.start(verzoek("ontvanger@example.nl", notificatieId));

        assertEquals(UUID.fromString(CONTACTHERSTEL_ID), antwoord.getContactherstelId());
        assertFalse(antwoord.getAlLopend());
        JsonNode aanroep = laatsteAanroepBijDeChs();
        assertEquals("Bearer " + TOKEN, aanroep.get("autorisatie").asText());
        assertEquals(MAPPER.readTree("""
                        {
                          "identificatieType": "KVK",
                          "identificatieNummer": "12345678",
                          "emailAdres": "ontvanger@example.nl",
                          "notificatieId": "%s",
                          "berichtsoort": "kennisgeving",
                          "notificatieStatus": "niet-bezorgbaar",
                          "organisatie": {
                            "oin": "00000000000000000000",
                            "naam": "Dienstverlener",
                            "link": "https://mijnoverheidzakelijk.example.nl/contactgegevens"
                          }
                        }
                        """.formatted(notificatieId)), aanroep.get("body"));
    }

    @Test
    void start_chsVindtGeenProfiel_gooitChsProfielNietGevondenException() {
        StartContactherstelRequest verzoek = verzoek("ontvanger+starten-niet-gevonden@example.nl", UUID.randomUUID());

        assertThrows(ChsProfielNietGevondenException.class, () -> adapter.start(verzoek));
    }

    @Test
    void start_404ZonderProbleem_gooitChsException() {
        StartContactherstelRequest verzoek = verzoek("ontvanger+starten-onbekend-pad@example.nl", UUID.randomUUID());

        ChsException fout = assertThrows(ChsException.class, () -> adapter.start(verzoek));
        assertEquals("De CHS gaf status 404 terug", fout.getMessage());
    }

    // De echte client gooit op een onleesbare Content-Type; de adapter mag die fout niet doorlaten.
    @Test
    void start_404MetOnleesbareContentType_gooitChsException() {
        StartContactherstelRequest verzoek = verzoek("ontvanger+starten-onleesbaar-type@example.nl", UUID.randomUUID());

        ChsException fout = assertThrows(ChsException.class, () -> adapter.start(verzoek));
        assertEquals("De CHS gaf status 404 terug", fout.getMessage());
    }

    @Test
    void start_antwoordZonderContactherstelId_gooitChsException() {
        StartContactherstelRequest verzoek = verzoek("ontvanger+starten-zonder-id@example.nl", UUID.randomUUID());

        ChsException fout = assertThrows(ChsException.class, () -> adapter.start(verzoek));
        assertEquals("De CHS gaf een antwoord zonder contactherstelId of alLopend terug", fout.getMessage());
    }

    @Test
    void start_antwoordZonderBody_gooitChsException() {
        StartContactherstelRequest verzoek = verzoek("ontvanger+starten-zonder-body@example.nl", UUID.randomUUID());

        ChsException fout = assertThrows(ChsException.class, () -> adapter.start(verzoek));
        assertEquals("De CHS gaf een antwoord zonder contactherstelId of alLopend terug", fout.getMessage());
    }

    @Test
    void start_chsStoring_gooitChsException() {
        StartContactherstelRequest verzoek = verzoek("ontvanger+starten-serverfout@example.nl", UUID.randomUUID());

        ChsException fout = assertThrows(ChsException.class, () -> adapter.start(verzoek));
        assertEquals("De CHS gaf status 500 terug", fout.getMessage());
    }

    private static StartContactherstelRequest verzoek(String emailAdres, UUID notificatieId) {
        return new StartContactherstelRequest()
                .identificatieType(StartContactherstelRequest.IdentificatieTypeEnum.KVK)
                .identificatieNummer("12345678")
                .emailAdres(emailAdres)
                .notificatieId(notificatieId)
                .berichtsoort(StartContactherstelRequest.BerichtsoortEnum.KENNISGEVING)
                .notificatieStatus(StartContactherstelRequest.NotificatieStatusEnum.NIET_MINUS_BEZORGBAAR)
                .organisatie(new Organisatie()
                        .oin("00000000000000000000")
                        .naam("Dienstverlener")
                        .link(URI.create("https://mijnoverheidzakelijk.example.nl/contactgegevens")));
    }

    // De testresource en de test delen geen statische velden; de aanroep komt dus over HTTP terug.
    private JsonNode laatsteAanroepBijDeChs() throws IOException {
        return MAPPER.readTree(given().get(chsUrl + "/nep/laatste-aanroep")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    }

    /**
     * Nep-CHS op een vrije poort van de eigen machine. Kiest zijn antwoord aan het e-mailadres, zoals
     * de CHS-mock in moza-mock, en legt de laatste aanroep vast. Publiek, omdat Quarkus de
     * testresource zelf aanmaakt.
     */
    public static class NepChs implements QuarkusTestResourceLifecycleManager {

        private HttpServer server;
        private volatile String autorisatie;
        private volatile String body = "null";

        @Override
        public Map<String, String> start() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }

            server.createContext("/api/v2/contactherstellen", this::starten);
            server.createContext("/nep/laatste-aanroep", this::laatsteAanroep);
            server.start();

            return Map.of(
                    "nmc.chs.url", "http://127.0.0.1:" + server.getAddress().getPort(), "nmc.chs.bearer-token", TOKEN);
        }

        private void starten(HttpExchange exchange) throws IOException {
            autorisatie = exchange.getRequestHeaders().getFirst("Authorization");
            body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

            if (body.contains("starten-niet-gevonden")) {
                antwoord(
                        exchange,
                        404,
                        "application/problem+json",
                        "{\"status\":404,\"title\":\"Profiel niet gevonden\"}");
            } else if (body.contains("starten-onleesbaar-type")) {
                exchange.getResponseHeaders().add("Content-Type", "garbage");
                exchange.sendResponseHeaders(404, -1);
            } else if (body.contains("starten-onbekend-pad")) {
                exchange.sendResponseHeaders(404, -1);
            } else if (body.contains("starten-zonder-id")) {
                antwoord(exchange, 202, "{\"alLopend\":false}");
            } else if (body.contains("starten-zonder-body")) {
                exchange.sendResponseHeaders(202, -1);
            } else if (body.contains("starten-serverfout")) {
                exchange.sendResponseHeaders(500, -1);
            } else {
                antwoord(exchange, 202, "{\"contactherstelId\":\"" + CONTACTHERSTEL_ID + "\",\"alLopend\":false}");
            }

            exchange.close();
        }

        private void laatsteAanroep(HttpExchange exchange) throws IOException {
            ObjectNode aanroep = MAPPER.createObjectNode().put("autorisatie", autorisatie);
            aanroep.set("body", MAPPER.readTree(body));
            antwoord(exchange, 200, MAPPER.writeValueAsString(aanroep));
            exchange.close();
        }

        private static void antwoord(HttpExchange exchange, int status, String json) throws IOException {
            antwoord(exchange, status, "application/json", json);
        }

        private static void antwoord(HttpExchange exchange, int status, String contentType, String json)
                throws IOException {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        @Override
        public void stop() {
            if (server != null) {
                server.stop(0);
            }
        }
    }
}
