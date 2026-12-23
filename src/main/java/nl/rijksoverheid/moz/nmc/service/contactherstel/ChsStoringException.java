package nl.rijksoverheid.moz.nmc.service.contactherstel;

/**
 * De CHS was niet bereikbaar of gaf een andere fout dan "geen profiel"; het contactherstel is niet
 * gestart.
 */
public class ChsStoringException extends RuntimeException {

    public ChsStoringException(Throwable cause) {
        super("Contactherstel niet gestart: " + cause.getMessage(), cause);
    }
}
