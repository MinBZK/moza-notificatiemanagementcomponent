package nl.rijksoverheid.moz.nmc;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;

/**
 * De NMC met het Logboek Dataverwerkingen aan, op de PostgreSQL-backend: een verwerking met {@code @Logboek}
 * schrijft een logregel in de database van het logboek.
 */
@QuarkusTest
@TestProfile(LdvIngeschakeldProfiel.class)
class LogboekdataverwerkingTest {

    @Test
    void eventsLezen_schrijftEenLogregelInHetLogboek() throws SQLException {
        given().when().get("/api/nmc/v1/notificaties/events").then().statusCode(200);

        List<Logregel> regels = logregels("eventsLezen");

        assertEquals(1, regels.size(), regels.toString());
        Logregel regel = regels.getFirst();
        assertFalse(
                regel.verwerkingsactiviteit() == null
                        || regel.verwerkingsactiviteit().isBlank(),
                regel.toString());
        // De feed hoort bij geen betrokkene; de controller zet daarvoor een vaste waarde.
        assertEquals("ONBEKEND", regel.betrokkeneType(), regel.toString());
    }

    private record Logregel(String verwerkingsactiviteit, String betrokkeneType) {}

    private static List<Logregel> logregels(String naam) throws SQLException {
        String url = ConfigProvider.getConfig().getValue(LdvIngeschakeldProfiel.URL, String.class);

        try (Connection verbinding = DriverManager.getConnection(url, "postgres", "postgres");
                var query = verbinding.prepareStatement("SELECT attributes ->> 'dpl.core.processing_activity_id', "
                        + "attributes ->> 'dpl.core.data_subject_id_type' FROM spans WHERE name = ?")) {
            query.setString(1, naam);
            List<Logregel> regels = new ArrayList<>();
            try (ResultSet rijen = query.executeQuery()) {
                while (rijen.next()) {
                    regels.add(new Logregel(rijen.getString(1), rijen.getString(2)));
                }
            }

            return regels;
        }
    }
}
