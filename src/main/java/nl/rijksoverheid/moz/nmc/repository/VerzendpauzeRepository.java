package nl.rijksoverheid.moz.nmc.repository;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import nl.rijksoverheid.moz.nmc.domain.VerzendpauzeStand;
import nl.rijksoverheid.moz.nmc.domain.VerzendpauzeStand_;

/** De stand van de verzendpauze per Notify-service; de rij komt uit de migratie. */
@ApplicationScoped
public class VerzendpauzeRepository implements PanacheRepositoryBase<VerzendpauzeStand, String> {

    /**
     * Vergrendelt de rij tot het einde van de transactie.
     *
     * @throws IllegalStateException als de rij ontbreekt; zonder die rij gaat er geen verzending of navraag
     */
    public VerzendpauzeStand vergrendel(String notifyService) {
        return findByIdOptional(notifyService, LockModeType.PESSIMISTIC_WRITE)
                .orElseThrow(() -> new IllegalStateException(
                        "Rij '" + notifyService + "' ontbreekt in tabel verzendpauze; voeg haar weer toe"));
    }

    public boolean isGepauzeerd(String notifyService) {
        return count(
                        VerzendpauzeStand_.NOTIFY_SERVICE + " = ?1 AND " + VerzendpauzeStand_.GEPAUZEERD_TOT
                                + " IS NOT NULL",
                        notifyService)
                == 1;
    }

    /**
     * Zet de teller op nul en heft de pauze op. Raakt en vergrendelt de rij niet als er niets te herstellen
     * is, zodat gewone verzendingen niet op elkaar wachten.
     *
     * @return false als er geen systeemfouten en geen pauze stonden
     */
    public boolean herstel(String notifyService) {
        return update(
                        VerzendpauzeStand_.SYSTEEMFOUTEN + " = 0, " + VerzendpauzeStand_.GEPAUZEERD_TOT
                                + " = NULL WHERE " + VerzendpauzeStand_.NOTIFY_SERVICE + " = ?1 AND ("
                                + VerzendpauzeStand_.SYSTEEMFOUTEN + " > 0 OR " + VerzendpauzeStand_.GEPAUZEERD_TOT
                                + " IS NOT NULL)",
                        notifyService)
                == 1;
    }

    /** Verzet het einde van de pauze naar {@code naar}, alleen als dat nog op {@code van} staat. */
    public void verzetPauze(String notifyService, OffsetDateTime van, OffsetDateTime naar) {
        update(
                VerzendpauzeStand_.GEPAUZEERD_TOT + " = ?1 WHERE " + VerzendpauzeStand_.NOTIFY_SERVICE + " = ?2 AND "
                        + VerzendpauzeStand_.GEPAUZEERD_TOT + " = ?3",
                naar,
                notifyService,
                van);
    }
}
