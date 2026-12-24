package nl.rijksoverheid.moz.nmc.service.feed;

/**
 * De meegegeven cursor is niet door de NMC aan deze Dienstverlener uitgegeven: aangepast, verzonnen, van een
 * andere Dienstverlener, of ondertekend met een eerdere sleutel of een eerder OIN.
 */
public class OngeldigeCursorException extends RuntimeException {

    public OngeldigeCursorException(String message) {
        super(message);
    }
}
