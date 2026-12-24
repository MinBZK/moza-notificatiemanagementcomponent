package nl.rijksoverheid.moz.nmc;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * Met het Logboek Dataverwerkingen aan zet de wrapper zich bij het opstarten op, niet pas bij de eerste verwerking:
 * dan houdt een ontbrekende waarde of een onbereikbaar logboek het opstarten tegen. Een eigen profiel, zodat geen
 * andere test in deze Quarkus een verwerking doet voordat deze test kijkt.
 */
@QuarkusTest
@TestProfile(LdvIngeschakeldProfiel.Opstart.class)
class LogboekOpstartTest {

    @Test
    void opstarten_maaktDeTabelVanHetLogboekAanInHetEigenSchemaZonderVerwerking() throws SQLException {
        try (Connection verbinding = LdvIngeschakeldProfiel.logboek();
                var query = verbinding.createStatement();
                ResultSet rij = query.executeQuery("SELECT to_regclass('" + LdvIngeschakeldProfiel.SCHEMA
                        + ".spans') IS NOT NULL, to_regclass('public.spans') IS NULL")) {
            rij.next();

            assertTrue(rij.getBoolean(1), "de tabel staat niet in het schema van het logboek");
            assertTrue(rij.getBoolean(2), "de tabel staat in public");
        }
    }
}
