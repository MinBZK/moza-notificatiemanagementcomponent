package nl.rijksoverheid.moz.nmc.service.contactherstel;

/**
 * De CHS heeft de aanvraag afgewezen en start geen contactherstel; opnieuw proberen helpt niet. De
 * reden staat in de oorzaak. Nu is dat alleen een identificatie waar de CHS geen profiel bij heeft.
 */
public class ChsAfwijzingException extends RuntimeException {

    public ChsAfwijzingException(Throwable cause) {
        super("De CHS heeft de aanvraag afgewezen: " + cause.getMessage(), cause);
    }
}
