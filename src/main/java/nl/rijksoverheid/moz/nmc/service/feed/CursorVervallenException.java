package nl.rijksoverheid.moz.nmc.service.feed;

/**
 * De cursor komt uit een ander cluster-epoch, wijst onder het oudste beschikbare event of boven de jongste
 * transactie, of is een cursor zonder handtekening van vóór de ondertekening; de Dienstverlener leest
 * opnieuw zonder cursor.
 */
public class CursorVervallenException extends RuntimeException {

    public CursorVervallenException(String message) {
        super(message);
    }
}
