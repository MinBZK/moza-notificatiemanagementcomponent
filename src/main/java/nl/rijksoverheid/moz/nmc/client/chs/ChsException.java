package nl.rijksoverheid.moz.nmc.client.chs;

/**
 * De CHS gaf een foutstatus terug die niet over de ontvanger gaat, of was niet bereikbaar.
 */
public class ChsException extends RuntimeException {

    public ChsException(String message, Throwable cause) {
        super(message, cause);
    }
}
