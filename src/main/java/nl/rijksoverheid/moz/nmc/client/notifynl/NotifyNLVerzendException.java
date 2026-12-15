package nl.rijksoverheid.moz.nmc.client.notifynl;

import jakarta.ws.rs.WebApplicationException;
import java.util.Optional;

/**
 * NotifyNL zelf gaf een fout terug, was niet bereikbaar, of gaf een onbruikbare respons (geen of een
 * ongeldig notificatie-ID, of geen status).
 */
public class NotifyNLVerzendException extends Exception {

    private enum Soort {
        SYSTEEMFOUT,
        ADRES_AFGEWEZEN,
        CONFIGURATIEFOUT,
        AFGEWEZEN,
        ONBRUIKBAAR_ANTWOORD
    }

    private final Soort soort;

    private NotifyNLVerzendException(String message, Throwable cause, Soort soort) {
        super(message, cause);
        this.soort = soort;
    }

    /** De aansluiting op NotifyNL faalt; zegt niets over deze notificatie. */
    public static NotifyNLVerzendException systeemfout(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, Soort.SYSTEEMFOUT);
    }

    /** NotifyNL keurde het e-mailadres af. */
    public static NotifyNLVerzendException adresAfgewezen(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, Soort.ADRES_AFGEWEZEN);
    }

    /** NotifyNL weigerde het verzoek om iets dat het NMC zelf moet herstellen. */
    public static NotifyNLVerzendException configuratiefout(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, Soort.CONFIGURATIEFOUT);
    }

    /** NotifyNL wees het verzoek om een andere reden af. */
    public static NotifyNLVerzendException afgewezen(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, Soort.AFGEWEZEN);
    }

    /** NotifyNL antwoordde, maar zonder bruikbaar notificatie-ID of status; geen systeemfout. */
    public static NotifyNLVerzendException onbruikbaarAntwoord(String message, Throwable cause) {
        return new NotifyNLVerzendException(message, cause, Soort.ONBRUIKBAAR_ANTWOORD);
    }

    /**
     * Of de fout over de aansluiting op NotifyNL gaat en niet over deze notificatie: geen antwoord, een
     * 401, 403, 429 of 5xx, of een andere foutstatus zonder het foutformaat van NotifyNL, die dus van een
     * gateway ervoor komt.
     */
    public boolean isSysteemfout() {
        return soort == Soort.SYSTEEMFOUT;
    }

    /** NotifyNL keurde het e-mailadres af; een uitkomst van de poging, geen storing. */
    public boolean isAdresAfgewezen() {
        return soort == Soort.ADRES_AFGEWEZEN;
    }

    /**
     * Of de 400 aan de configuratie van het NMC bij NotifyNL ligt: de API-key, de service of het template.
     * Is dat hersteld, dan slaagt hetzelfde verzoek.
     */
    public boolean isConfiguratiefout() {
        return soort == Soort.CONFIGURATIEFOUT;
    }

    /** NotifyNL zelf wees het verzoek af met een 4xx; hetzelfde verzoek geeft weer dezelfde fout. */
    public boolean isAfgewezen() {
        return soort == Soort.AFGEWEZEN;
    }

    /** NotifyNL gaf een antwoord zonder bruikbaar notificatie-ID of status. */
    public boolean isOnbruikbaarAntwoord() {
        return soort == Soort.ONBRUIKBAAR_ANTWOORD;
    }

    /** De HTTP-status van NotifyNL, als er een antwoord was; leeg bij een verbindingsfout of time-out. */
    public Optional<Integer> status() {
        return getCause() instanceof WebApplicationException e
                ? Optional.of(e.getResponse().getStatus())
                : Optional.empty();
    }
}
