package nl.rijksoverheid.moz.nmc.service.contactherstel;

/**
 * Er is geen Contactherstelservice ingesteld ({@code nmc.chs.url}), dus het NMC kan geen contactherstel
 * starten.
 */
public class ContactherstelNietBeschikbaarException extends RuntimeException {

    public ContactherstelNietBeschikbaarException() {
        super("Er is geen Contactherstelservice ingesteld");
    }
}
