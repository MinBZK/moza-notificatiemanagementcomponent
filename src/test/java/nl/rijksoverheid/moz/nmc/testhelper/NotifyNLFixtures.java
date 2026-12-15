package nl.rijksoverheid.moz.nmc.testhelper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLJwtFactory;

/** Antwoorden van NotifyNL en de stub voor zijn JWT, voor tests die de NotifyNL-client mocken. */
public final class NotifyNLFixtures {

    /** De body waarmee NotifyNL een e-mailadres afwijst: de notificatie is dan niet bezorgbaar. */
    public static final String ADRES_AFGEWEZEN = "{\"errors\":[{\"error\":\"ValidationError\","
            + "\"message\":\"email_address Not a valid email address\"}],\"status_code\":400}";

    /** Een 400 van NotifyNL die aan de configuratie van het NMC ligt. */
    public static final String TEAM_KEY_FOUT = "{\"errors\":[{\"error\":\"BadRequestError\","
            + "\"message\":\"Can't send to this recipient using a team-only API key\"}],\"status_code\":400}";

    /** Een 400 op de gegevens van de notificatie zelf. */
    public static final String PERSONALISATION_ONTBREEKT = badRequest("Missing personalisation: naam");

    /** De body van de 404 waarmee NotifyNL zegt dat het een verzending niet kent. */
    public static final String VERZENDING_ONBEKEND =
            "{\"errors\":[{\"error\":\"NoResultFound\",\"message\":\"No result found\"}],\"status_code\":404}";

    private NotifyNLFixtures() {}

    /** De body van een 400 met deze melding, zoals NotifyNL die geeft. */
    public static String badRequest(String melding) {
        return "{\"errors\":[{\"error\":\"BadRequestError\",\"message\":\"" + melding + "\"}],\"status_code\":400}";
    }

    /** Laat de gemockte factory een vaste header geven, zodat de adapter geen echte API-key nodig heeft. */
    public static void stubJwt(NotifyNLJwtFactory notifyNLJwtFactory) {
        when(notifyNLJwtFactory.authorizationHeader(any())).thenReturn("Bearer test-token");
    }
}
