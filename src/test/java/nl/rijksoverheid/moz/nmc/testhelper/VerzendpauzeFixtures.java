package nl.rijksoverheid.moz.nmc.testhelper;

import io.quarkus.arc.Arc;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.persistence.EntityManager;
import java.time.OffsetDateTime;
import nl.rijksoverheid.moz.nmc.domain.VerzendpauzeStand;
import nl.rijksoverheid.moz.nmc.domain.VerzendpauzeStand_;

/** Leest en zet de ene rij van de verzendpauze, elk in een eigen transactie. */
public final class VerzendpauzeFixtures {

    private VerzendpauzeFixtures() {}

    public static int systeemfouten() {
        return stand().getSysteemfouten();
    }

    public static OffsetDateTime gepauzeerdTot() {
        return stand().getGepauzeerdTot();
    }

    public static void zet(int systeemfouten, OffsetDateTime gepauzeerdTot) {
        QuarkusTransaction.requiringNew()
                .run(() -> entityManager()
                        .createQuery("UPDATE VerzendpauzeStand SET " + VerzendpauzeStand_.SYSTEEMFOUTEN + " = :fouten, "
                                + VerzendpauzeStand_.GEPAUZEERD_TOT + " = :tot")
                        .setParameter("fouten", systeemfouten)
                        .setParameter("tot", gepauzeerdTot)
                        .executeUpdate());
    }

    private static VerzendpauzeStand stand() {
        return QuarkusTransaction.requiringNew()
                .call(() -> entityManager()
                        .createQuery("FROM VerzendpauzeStand", VerzendpauzeStand.class)
                        .getSingleResult());
    }

    private static EntityManager entityManager() {
        return Arc.container().instance(EntityManager.class).get();
    }
}
