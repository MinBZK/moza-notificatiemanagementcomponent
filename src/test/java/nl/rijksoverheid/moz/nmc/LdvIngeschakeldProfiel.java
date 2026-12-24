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
 * Testprofiel met het Logboek Dataverwerkingen aan, met het logboek in een eigen schema, zoals in productie. Het
 * schema staat op een eigen embedded PostgreSQL naast die van de NMC.
 */
public class LdvIngeschakeldProfiel implements QuarkusTestProfile {

    /** De configuratiesleutel waaronder de test de JDBC-url van het logboek vindt. */
    static final String URL = "logboekdataverwerking.postgresql.url";

    /** Het schema van het logboek; de test controleert dat de tabel daarin komt. */
    static final String SCHEMA = "logboek";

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

    /**
     * Start de database van het logboek en maakt het schema aan; de wrapper maakt alleen de tabel aan, bij het
     * opstarten.
     */
    public static class LogboekResource implements QuarkusTestResourceLifecycleManager {

        private EmbeddedPostgres postgres;

        @Override
        public Map<String, String> start() {
            try {
                postgres = EmbeddedPostgres.start();
            } catch (IOException e) {
                throw new UncheckedIOException("Embedded PostgreSQL voor het logboek kon niet starten", e);
            }

            String database = "jdbc:postgresql://localhost:" + postgres.getPort() + "/postgres";

            try (Connection verbinding = DriverManager.getConnection(database, "postgres", "postgres");
                    var statement = verbinding.createStatement()) {
                statement.execute("CREATE SCHEMA " + SCHEMA);
            } catch (SQLException e) {
                throw new IllegalStateException("Het schema van het logboek kon niet worden aangemaakt", e);
            }

            return Map.of(
                    URL,
                    database + "?currentSchema=" + SCHEMA,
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
