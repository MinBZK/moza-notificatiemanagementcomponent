package nl.rijksoverheid.moz.nmc.service.contactherstel;

/**
 * De CHS heeft geen profiel bij de identificatie uit de aanvraag, en start dus geen contactherstel.
 */
public class ProfielNietGevondenException extends RuntimeException {

    public ProfielNietGevondenException(Throwable cause) {
        super("De CHS vond geen profiel voor de opgegeven identificatie", cause);
    }
}
