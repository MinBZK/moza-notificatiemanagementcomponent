package nl.rijksoverheid.moz.nmc.helper;

import jakarta.ws.rs.core.Response;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.api.model.NotificatieResponse;

public final class AannameResponse {

    private AannameResponse() {}

    /** 202 met de referentieId van de dienstverlener in de body; het interne id gaat niet naar buiten. */
    public static Response notificatieAangenomen(UUID referentieId) {
        return Response.accepted(new NotificatieResponse(referentieId)).build();
    }
}
