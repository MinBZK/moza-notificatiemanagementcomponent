package nl.rijksoverheid.moz.nmc;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.eclipse.microprofile.config.ConfigProvider;

/**
 * Testprofiel met het Logboek Dataverwerkingen aan, op een eigen embedded PostgreSQL naast die van de NMC,
 * zoals het logboek ook in productie een eigen database heeft.
 */
public class LdvIngeschakeldProfiel implements QuarkusTestProfile {

    /** De configuratiesleutel waaronder de test de JDBC-url van het logboek vindt. */
    static final String URL = "logboekdataverwerking.postgresql.url";

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of("logboekdataverwerking.enabled", "true");
    }

    @Override
    public List<TestResourceEntry> testResources() {
        return List.of(new TestResourceEntry(LogboekResource.class));
    }

    /** Een verbinding met de database van het logboek, om logregels terug te lezen. */
    static Connection logboek() throws SQLException {
        String url = ConfigProvider.getConfig().getValue(URL, String.class);

        return DriverManager.getConnection(url, "postgres", "postgres");
    }

    static void voerUitInHetLogboek(String sql) throws SQLException {
        try (Connection verbinding = logboek();
                var statement = verbinding.createStatement()) {
            statement.execute(sql);
        }
    }

    /** Hetzelfde profiel onder een eigen naam, zodat Quarkus er opnieuw voor start, met een leeg logboek. */
    public static class Opstart extends LdvIngeschakeldProfiel {}

    /** Start de database van het logboek; de wrapper maakt de tabel bij het opstarten zelf aan. */
    public static class LogboekResource implements QuarkusTestResourceLifecycleManager {

        private EmbeddedPostgres postgres;

        @Override
        public Map<String, String> start() {
            try {
                postgres = EmbeddedPostgres.start();
            } catch (IOException e) {
                throw new UncheckedIOException("Embedded PostgreSQL voor het logboek kon niet starten", e);
            }

            return Map.of(
                    URL,
                    "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres",
                    "logboekdataverwerking.postgresql.username",
                    "postgres",
                    "logboekdataverwerking.postgresql.password",
                    "postgres");
        }

        @Override
        public void stop() {
            if (postgres == null) {
                return;
            }

            try {
                postgres.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
