package nl.rijksoverheid.moz.nmc.migratie;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Draait V17 over een database met notificaties en events van vóór de referentieId. Eigen embedded
 * PostgreSQL, omdat de database op V16 stilgezet moet worden.
 */
class V17MigratieTest extends MigratieTestBasis {

    private static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String EVENT_SQL =
            "INSERT INTO event (notificatie_id, dv_id, geregistreerd, cloudevent_id, volgnummer, naar) "
                    + "VALUES (?, ?, now(), gen_random_uuid(), 0, 'AANGENOMEN')";
    private static final String NOT_NULL_VIOLATION = "23502";
    private static final String UNIQUE_VIOLATION = "23505";

    @Test
    void v17_bestaandeRijen_krijgenHetNotificatieIdAlsReferentie() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "16");
        UUID eerste = UUID.randomUUID();
        UUID tweede = UUID.randomUUID();
        // Een event kan langer bestaan dan zijn notificatie.
        UUID verwijderd = UUID.randomUUID();

        try (Connection verbinding = verbind(jdbcUrl)) {
            voegToe(verbinding, notificatieSql("", ""), eerste, DV_ID);
            voegToe(verbinding, notificatieSql("", ""), tweede, DV_ID);
            voegToe(verbinding, EVENT_SQL, eerste, DV_ID);
            voegToe(verbinding, EVENT_SQL, verwijderd, DV_ID);
        }

        migreerTot(jdbcUrl, "latest");

        try (Connection verbinding = verbind(jdbcUrl)) {
            assertEquals(eerste, referentie(verbinding, "SELECT referentie_id FROM notificatie WHERE id = ?", eerste));
            assertEquals(tweede, referentie(verbinding, "SELECT referentie_id FROM notificatie WHERE id = ?", tweede));
            assertEquals(
                    eerste, referentie(verbinding, "SELECT referentie_id FROM event WHERE notificatie_id = ?", eerste));
            assertEquals(
                    verwijderd,
                    referentie(verbinding, "SELECT referentie_id FROM event WHERE notificatie_id = ?", verwijderd));
        }
    }

    @Test
    void v17_nieuweRijZonderReferentie_wordtGeweigerd() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "latest");

        try (Connection verbinding = verbind(jdbcUrl)) {
            assertGeweigerd(
                    NOT_NULL_VIOLATION, () -> voegToe(verbinding, notificatieSql("", ""), UUID.randomUUID(), DV_ID));
            assertGeweigerd(NOT_NULL_VIOLATION, () -> voegToe(verbinding, EVENT_SQL, UUID.randomUUID(), DV_ID));
        }
    }

    @Test
    void v17_zelfdeReferentie_botstOokBijEenAndereDienstverlener() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "latest");
        UUID referentieId = UUID.randomUUID();
        UUID andereDv = UUID.randomUUID();
        String sql = notificatieSql(", referentie_id", ", ?");

        try (Connection verbinding = verbind(jdbcUrl)) {
            voegToe(verbinding, sql, UUID.randomUUID(), DV_ID, referentieId);

            assertGeweigerd(UNIQUE_VIOLATION, () -> voegToe(verbinding, sql, UUID.randomUUID(), DV_ID, referentieId));
            assertGeweigerd(
                    UNIQUE_VIOLATION, () -> voegToe(verbinding, sql, UUID.randomUUID(), andereDv, referentieId));
        }
    }

    private static String notificatieSql(String kolom, String waarde) {
        return "INSERT INTO notificatie (id, dv_id, versie, status, aangenomen_op" + kolom
                + ") VALUES (?, ?, 0, 'AANGENOMEN', now()" + waarde + ")";
    }

    // De trigger op de overgang en de foreign key naar het register staan hier los van en gaan uit.
    private static void voegToe(Connection verbinding, String sql, UUID... waarden) throws SQLException {
        try (var statement = verbinding.createStatement()) {
            statement.execute("SET session_replication_role = replica");
        }

        try (PreparedStatement insert = verbinding.prepareStatement(sql)) {
            for (int i = 0; i < waarden.length; i++) {
                insert.setObject(i + 1, waarden[i]);
            }

            insert.executeUpdate();
        }
    }

    private static void assertGeweigerd(String sqlState, Executable insert) {
        assertEquals(sqlState, assertThrows(SQLException.class, insert).getSQLState());
    }

    private static UUID referentie(Connection verbinding, String sql, UUID sleutel) throws SQLException {
        try (PreparedStatement select = verbinding.prepareStatement(sql)) {
            select.setObject(1, sleutel);

            try (ResultSet rij = select.executeQuery()) {
                rij.next();

                return rij.getObject(1, UUID.class);
            }
        }
    }
}
