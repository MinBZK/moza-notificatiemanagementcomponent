package nl.rijksoverheid.moz.nmc.service.aanname;

import java.util.UUID;

/** De dienstverlener heeft al een notificatie met deze referentieId; er is niets aangemaakt. */
public class ReferentieIdBestaatAlException extends RuntimeException {

    public ReferentieIdBestaatAlException(UUID referentieId) {
        super("Er is al een notificatie aangenomen met referentieId " + referentieId
                + ". Elke notificatie moet een unieke referentieId hebben.");
    }
}
