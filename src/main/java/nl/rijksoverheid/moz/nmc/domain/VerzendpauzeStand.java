package nl.rijksoverheid.moz.nmc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * De stand van de pauze op één Notify-service: het aantal systeemfouten op rij en tot wanneer de
 * aanroepen gepauzeerd zijn. {@code gepauzeerdTot} blijft na het verstrijken staan tot NotifyNL een
 * verzending verwerkt, ook als het die weigert: een verstreken tijdstip betekent dat één taak als proef
 * door mag. Wijzig alleen een rij die met een rijlock is gelezen.
 */
@Entity
@Table(name = "verzendpauze")
public class VerzendpauzeStand {

    @Id
    @Column(name = "notify_service", length = 64)
    private String notifyService;

    @Column(nullable = false)
    private int systeemfouten;

    @Column(name = "gepauzeerd_tot")
    private OffsetDateTime gepauzeerdTot;

    protected VerzendpauzeStand() {
        // Voor JPA
    }

    public int getSysteemfouten() {
        return systeemfouten;
    }

    /** Tot wanneer de aanroepen gepauzeerd zijn; null als er geen pauze is. */
    public OffsetDateTime getGepauzeerdTot() {
        return gepauzeerdTot;
    }

    public void pauzeerTot(OffsetDateTime tot) {
        this.gepauzeerdTot = tot;
    }

    /** Telt een systeemfout bij de reeks op en geeft de nieuwe lengte van de reeks terug. */
    public int telSysteemfout() {
        return ++systeemfouten;
    }
}
