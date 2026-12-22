package nl.rijksoverheid.moz.nmc.service.aanname;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.service.Regie;

/**
 * Een notificatieverzoek zoals de controller het aan de aanname geeft. De dienstverlener staat er niet in:
 * die volgt uit de aanroep.
 *
 * @param referentieId    de referentie waaronder de dienstverlener de notificatie kent
 * @param regie           centrale of decentrale regie
 * @param ontvanger       bij decentrale regie het e-mailadres, bij centrale regie het identificerend nummer
 * @param dienst          naam van de dienst voor de scope van de voorkeur; mag leeg zijn
 * @param berichtType     het soort bericht dat wordt verstuurd
 * @param berichtgegevens de variabelen voor het bericht, op naam
 */
public record AannameOpdracht(
        UUID referentieId,
        Regie regie,
        Ontvanger ontvanger,
        String dienst,
        BerichtType berichtType,
        Map<String, String> berichtgegevens) {

    public AannameOpdracht {
        Objects.requireNonNull(referentieId, "referentieId is verplicht");
        Objects.requireNonNull(regie, "regie is verplicht");
        Objects.requireNonNull(ontvanger, "ontvanger is verplicht");
        Objects.requireNonNull(berichtType, "berichtType is verplicht");
    }
}
