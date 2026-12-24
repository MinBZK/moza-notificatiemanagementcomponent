package nl.rijksoverheid.moz.nmc.service.toegang;

import jakarta.enterprise.context.RequestScoped;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;

/**
 * De dienstverlener van de lopende aanroep, zoals vastgesteld uit het FSC-toegangstoken. Leeg tot de
 * controle van het token hem zet.
 */
@RequestScoped
public class Aanroeper {

    private UUID dvId;
    private String oin;

    /** Legt de dienstverlener uit het register vast, met het OIN zoals het daar staat. */
    public void zet(Dienstverlener dienstverlener) {
        this.dvId = dienstverlener.getId();
        this.oin = dienstverlener.getOin();
    }

    public Optional<UUID> dvId() {
        return Optional.ofNullable(dvId);
    }

    public Optional<String> oin() {
        return Optional.ofNullable(oin);
    }
}
