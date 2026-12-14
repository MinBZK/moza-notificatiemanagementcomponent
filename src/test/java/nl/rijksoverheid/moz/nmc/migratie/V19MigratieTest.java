package nl.rijksoverheid.moz.nmc.migratie;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.junit.jupiter.api.Test;

/**
 * Draait V17 tot en met V19 over een database met notificaties van vóór de referentieId, en toetst de
 * trigger die een event zonder referentie aanvult. Eigen embedded PostgreSQL, omdat de database op V16
 * stilgezet moet worden.
 */
class V19MigratieTest extends MigratieTestBasis {

    private static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    // De unieke index komt op een gevulde tabel: rijen zonder referentie mogen elkaar niet in de weg zitten.
    @Test
    void v17TotV19_notificatiesZonderReferentie_blijvenStaanEnBotsenNiet() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "16");
        UUID eerste = UUID.randomUUID();
        UUID tweede = UUID.randomUUID();

        try (Connection verbinding = verbind(jdbcUrl)) {
            notificatie(verbinding, eerste, null);
            notificatie(verbinding, tweede, null);
        }

        migreerTot(jdbcUrl, "latest");

        try (Connection verbinding = verbind(jdbcUrl)) {
            assertNull(referentieVanNotificatie(verbinding, eerste));
            assertNull(referentieVanNotificatie(verbinding, tweede));
        }
    }

    // V18 zet de timeouts op de verbinding uit; die verbinding gaat na Flyway terug in de pool van de
    // applicatie. De rol krijgt zijn timeouts in V15, dus de verbinding die ze moet houden opent daarna.
    @Test
    void v17TotV19_verbindingVanFlyway_houdtDeTimeoutsVanDeRol() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "16");
        List<String> timeouts = new ArrayList<>();

        migreerTot(jdbcUrl, "latest", 0, naDeMigratie(timeouts));

        assertEquals(List.of("30s", "1min"), timeouts);
    }

    // Een pod met de code van vóór V17 schrijft een event zonder referentie; de trigger vult haar in.
    @Test
    void eventZonderReferentie_krijgtDeReferentieVanDeNotificatie() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "latest");
        UUID notificatieId = UUID.randomUUID();
        UUID referentieId = UUID.randomUUID();

        try (Connection verbinding = verbind(jdbcUrl)) {
            notificatie(verbinding, notificatieId, referentieId);

            assertEquals(referentieId, referentieVanEvent(verbinding, event(verbinding, notificatieId, null)));
        }
    }

    @Test
    void eventMetReferentie_houdtDeEigenReferentie() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "latest");
        UUID notificatieId = UUID.randomUUID();
        UUID eigen = UUID.randomUUID();

        try (Connection verbinding = verbind(jdbcUrl)) {
            notificatie(verbinding, notificatieId, UUID.randomUUID());

            assertEquals(eigen, referentieVanEvent(verbinding, event(verbinding, notificatieId, eigen)));
        }
    }

    // Zonder referentie op de notificatie, of zonder notificatie, valt er niets in te vullen.
    @Test
    void eventVanNotificatieZonderReferentieOfZonderNotificatie_blijftZonderReferentie() throws SQLException {
        String jdbcUrl = nieuweDatabase();
        migreerTot(jdbcUrl, "latest");
        UUID zonderReferentie = UUID.randomUUID();

        try (Connection verbinding = verbind(jdbcUrl)) {
            notificatie(verbinding, zonderReferentie, null);

            assertNull(referentieVanEvent(verbinding, event(verbinding, zonderReferentie, null)));
            assertNull(referentieVanEvent(verbinding, event(verbinding, UUID.randomUUID(), null)));
        }
    }

    /**
     * Leest na elke migratie de timeouts van de verbinding waarop Flyway haar draaide; de lijst houdt de
     * stand na de laatste. Na afloop van de hele run kijkt Flyway op een andere verbinding.
     */
    private static Callback naDeMigratie(List<String> timeouts) {
        return new Callback() {
            @Override
            public boolean supports(Event event, Context context) {
                return event == Event.AFTER_EACH_MIGRATE;
            }

            @Override
            public boolean canHandleInTransaction(Event event, Context context) {
                return true;
            }

            @Override
            public void handle(Event event, Context context) {
                timeouts.clear();

                try (var statement = context.getConnection().createStatement()) {
                    for (String instelling : List.of("statement_timeout", "transaction_timeout")) {
                        try (ResultSet rij = statement.executeQuery("SHOW " + instelling)) {
                            rij.next();
                            timeouts.add(rij.getString(1));
                        }
                    }
                } catch (SQLException e) {
                    throw new IllegalStateException("Kan de timeouts van de verbinding niet lezen", e);
                }
            }

            @Override
            public String getCallbackName() {
                return "timeouts-na-migratie";
            }
        };
    }

    // De trigger op de overgang eist een event bij een nieuwe versie; die staat hier los van en gaat uit.
    private static void notificatie(Connection verbinding, UUID id, UUID referentieId) throws SQLException {
        verbinding.setAutoCommit(false);

        try (var statement = verbinding.createStatement()) {
            statement.execute("SET LOCAL session_replication_role = replica");
        }

        String kolommen = referentieId == null ? "" : ", referentie_id";
        String waarden = referentieId == null ? "" : ", ?";

        try (PreparedStatement insert = verbinding.prepareStatement("INSERT INTO notificatie (id, dv_id, versie, "
                + "status, aangenomen_op" + kolommen + ") VALUES (?, ?, 0, 'AANGENOMEN', now()" + waarden + ")")) {
            insert.setObject(1, id);
            insert.setObject(2, DV_ID);

            if (referentieId != null) {
                insert.setObject(3, referentieId);
            }

            insert.executeUpdate();
        }

        verbinding.commit();
        verbinding.setAutoCommit(true);
    }

    /** Voegt een event toe zoals een schrijver dat doet, met of zonder referentie, en geeft zijn id terug. */
    private static long event(Connection verbinding, UUID notificatieId, UUID referentieId) throws SQLException {
        try (PreparedStatement insert = verbinding.prepareStatement(
                "INSERT INTO event (geregistreerd, dv_id, notificatie_id, cloudevent_id, volgnummer, naar, "
                        + "referentie_id) VALUES (now(), ?, ?, ?, 0, 'AANGENOMEN', ?) RETURNING id")) {
            insert.setObject(1, DV_ID);
            insert.setObject(2, notificatieId);
            insert.setObject(3, UUID.randomUUID());
            insert.setObject(4, referentieId, java.sql.Types.OTHER);

            try (ResultSet rij = insert.executeQuery()) {
                rij.next();

                return rij.getLong(1);
            }
        }
    }

    private static UUID referentieVanEvent(Connection verbinding, long eventId) throws SQLException {
        return referentie(verbinding, "SELECT referentie_id FROM event WHERE id = ?", eventId);
    }

    private static UUID referentieVanNotificatie(Connection verbinding, UUID id) throws SQLException {
        return referentie(verbinding, "SELECT referentie_id FROM notificatie WHERE id = ?", id);
    }

    private static UUID referentie(Connection verbinding, String sql, Object sleutel) throws SQLException {
        try (PreparedStatement select = verbinding.prepareStatement(sql)) {
            select.setObject(1, sleutel);

            try (ResultSet rij = select.executeQuery()) {
                rij.next();

                return rij.getObject(1, UUID.class);
            }
        }
    }
}
