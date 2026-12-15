package nl.rijksoverheid.moz.nmc.client.notifynl;

import jakarta.ws.rs.WebApplicationException;
import java.util.Optional;

/**
 * NotifyNL zelf gaf een fout terug, was niet bereikbaar, of gaf een onbruikbare respons (geen of een
 * ongeldig notificatie-ID, of geen status).
 */
public class NotifyNLVerzendException extends Exception {

    private final boolean adresAfgewezen;
    private final boolean onbruikbaarAntwoord;
    private final boolean configuratiefout;

    public NotifyNLVerzendException(String message, Throwable cause) {
        this(message, cause, false, false, false);
    }

    private NotifyNLVerzendException(
            String message,
            Throwable cause,
            boolean adresAfgewezen,
            boolean onbruikbaarAntwoord,
            boolean configuratiefout) {
        super(message, cause);
        this.adresAfgewezen = adresAfgewezen;
        this.onbruikbaarAntwoord = onbruikbaarAntwoord;
        this.configuratiefout = configuratiefout;
    }

    /** NotifyNL antwoordde, maar zonder bruikbaar notificatie-ID of status; geen systeemfout. */
    public static NotifyNLVerzendException onbruikbaarAntwoord(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, false, true, false);
    }

    /** NotifyNL keurde het e-mailadres af. */
    public static NotifyNLVerzendException adresAfgewezen(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, true, false, false);
    }

    /** NotifyNL weigerde het verzoek om iets dat het NMC zelf moet herstellen. */
    public static NotifyNLVerzendException configuratiefout(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, false, false, true);
    }

    /** NotifyNL keurde het e-mailadres af; een uitkomst van de poging, geen storing. */
    public boolean isAdresAfgewezen() {
        return adresAfgewezen;
    }

    /**
     * Of de 400 aan de configuratie van het NMC bij NotifyNL ligt: de API-key, de service of het template.
     * Is dat hersteld, dan slaagt hetzelfde verzoek.
     */
    public boolean isConfiguratiefout() {
        return configuratiefout;
    }

    /**
     * Of de fout over de aansluiting op NotifyNL gaat en niet over deze notificatie: geen antwoord, een
     * 401, 403, 429 of 5xx, of een status onder de 400 waar de client een fout van maakte.
     */
    public boolean isSysteemfout() {
        return status().map(s -> s < 400 || s == 401 || s == 403 || s == 429 || s >= 500)
                .orElse(!onbruikbaarAntwoord);
    }

    /** NotifyNL gaf een antwoord zonder bruikbaar notificatie-ID of status. */
    public boolean isOnbruikbaarAntwoord() {
        return onbruikbaarAntwoord;
    }

    /** De HTTP-status van NotifyNL, als er een antwoord was; leeg bij een verbindingsfout of time-out. */
    public Optional<Integer> status() {
        return getCause() instanceof WebApplicationException e
                ? Optional.of(e.getResponse().getStatus())
                : Optional.empty();
    }
}
