package nl.rijksoverheid.moz.nmc;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nl.rijksoverheid.moz.nmc.controller.Verwerkingsactiviteiten;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * De NMC met het Logboek Dataverwerkingen aan, op de PostgreSQL-backend: een verwerking met {@code @Logboek}
 * schrijft een logregel in de database van het logboek, met de gehashte betrokkene, en faalt als dat niet lukt.
 */
@QuarkusTest
@TestProfile(LdvIngeschakeldProfiel.class)
class LogboekdataverwerkingTest {

    @Inject
    HashHelper hashHelper;

    @BeforeEach
    void setUp() throws SQLException {
        TestDatabase.leeg();
        LdvIngeschakeldProfiel.voerUitInHetLogboek("TRUNCATE spans");
    }

    @Test
    void eventsLezen_legePagina_schrijftEenLogregelMetOnbekend() throws SQLException {
        given().when().get("/api/nmc/v1/notificaties/events").then().statusCode(200);

        // Een lege pagina heeft geen betrokkene; de controller zet daarvoor een vaste waarde.
        assertEquals(
                List.of(new Logregel(Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN, "onbekend", "ONBEKEND")),
                logregels("eventsLezen"));
    }

    /** De actie zelf krijgt een regel zonder betrokkene; elke ontvanger op de pagina een eigen regel eronder. */
    @Test
    void eventsLezen_meerdereOntvangers_schrijftEenLogregelPerBetrokkene() throws SQLException {
        given().contentType(ContentType.JSON)
                .body(centraleAanvraag("12345678"))
                .when()
                .post("/api/nmc/v1/centraal/notificaties")
                .then()
                .statusCode(202);
        given().contentType(ContentType.JSON)
                .body(decentraleAanvraag("burger@example.nl"))
                .when()
                .post("/api/nmc/v1/decentraal/notificaties")
                .then()
                .statusCode(202);

        given().when().get("/api/nmc/v1/notificaties/events").then().statusCode(200);

        List<Logregel> regels = logregels("eventsLezen");
        assertEquals(3, regels.size());
        assertEquals(
                Set.of(
                        new Logregel(Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN, null, null),
                        new Logregel(
                                Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN,
                                hashHelper.hashIdentifier("12345678"),
                                "KVK"),
                        new Logregel(
                                Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN,
                                hashHelper.hashIdentifier("burger@example.nl"),
                                "EMAIL")),
                Set.copyOf(regels));
    }

    @Test
    void aanname_centraalEnDecentraal_schrijftDeGehashteBetrokkene() throws SQLException {
        given().contentType(ContentType.JSON)
                .body(centraleAanvraag("12345678"))
                .when()
                .post("/api/nmc/v1/centraal/notificaties")
                .then()
                .statusCode(202);
        given().contentType(ContentType.JSON)
                .body(decentraleAanvraag("burger@example.nl"))
                .when()
                .post("/api/nmc/v1/decentraal/notificaties")
                .then()
                .statusCode(202);

        assertEquals(
                List.of(new Logregel(
                        Verwerkingsactiviteiten.NOTIFICATIE_VERSTUREN, hashHelper.hashIdentifier("12345678"), "KVK")),
                logregels("notificatieAannemen"));
        assertEquals(
                List.of(new Logregel(
                        Verwerkingsactiviteiten.NOTIFICATIE_VERSTUREN,
                        hashHelper.hashIdentifier("burger@example.nl"),
                        "EMAIL")),
                logregels("decentraleNotificatieAannemen"));
    }

    // De aanname is al gecommit als de logregel wordt geschreven: de aanroeper krijgt een fout voor een
    // notificatie die er wel is.
    @Test
    void aanname_logboekWeigertDeLogregel_geeft500EnDeNotificatieBestaat() throws SQLException {
        LdvIngeschakeldProfiel.voerUitInHetLogboek("ALTER TABLE spans RENAME TO spans_weg");

        try {
            given().contentType(ContentType.JSON)
                    .body(decentraleAanvraag("burger@example.nl"))
                    .when()
                    .post("/api/nmc/v1/decentraal/notificaties")
                    .then()
                    .statusCode(500)
                    .contentType("application/problem+json");
        } finally {
            LdvIngeschakeldProfiel.voerUitInHetLogboek("ALTER TABLE spans_weg RENAME TO spans");
        }

        assertEquals(1, LeesHelper.aantalNotificaties());
    }

    private record Logregel(String verwerkingsactiviteit, String betrokkene, String betrokkeneType) {}

    private static String centraleAanvraag(String kvkNummer) {
        return """
                {
                  "identificatieType": "KVK",
                  "identificatieNummer": "%s",
                  "berichtType": "Stuurgroep Agenda",
                  "berichtgegevens": { "naam": "Voorbeeld BV" }
                }
                """.formatted(kvkNummer);
    }

    private static String decentraleAanvraag(String emailAdres) {
        return """
                {
                  "emailAdres": "%s",
                  "berichtType": "Stuurgroep Agenda",
                  "berichtgegevens": { "naam": "Voorbeeld BV" }
                }
                """.formatted(emailAdres);
    }

    private static List<Logregel> logregels(String naam) throws SQLException {
        try (Connection verbinding = LdvIngeschakeldProfiel.logboek();
                var query = verbinding.prepareStatement("SELECT attributes ->> 'dpl.core.processing_activity_id', "
                        + "attributes ->> 'dpl.core.data_subject_id', "
                        + "attributes ->> 'dpl.core.data_subject_id_type' FROM spans WHERE name = ?")) {
            query.setString(1, naam);
            List<Logregel> regels = new ArrayList<>();
            try (ResultSet rijen = query.executeQuery()) {
                while (rijen.next()) {
                    regels.add(new Logregel(rijen.getString(1), rijen.getString(2), rijen.getString(3)));
                }
            }

            return regels;
        }
    }
}
