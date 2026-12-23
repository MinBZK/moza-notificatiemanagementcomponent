package nl.rijksoverheid.moz.nmc.domain;

/**
 * Positie in de eventfeed: het cluster-epoch, de transactie-id en het event-id van het laatst
 * gelezen event. Voor de Dienstverlener een ondoorzichtige, ondertekende tekst; die maakt en leest
 * {@code Cursorondertekening}.
 *
 * @param epoch        het cluster-epoch waarin de cursor is uitgegeven; beheer verhoogt het bij herstel
 *                     uit back-up, waarna oudere cursors vervallen
 * @param transactieId de transactie-id van het event, als getal
 * @param eventId      het id van het event
 */
public record Cursor(int epoch, long transactieId, long eventId) {

    /** Cursor hernoemen naar EventfeedPositie, met deze changes is het geen echt cursor object meer maar alleen een positie, kan in latere story
    */
    public Cursor {
        if (epoch < 0 || transactieId < 0 || eventId < 0) {
            throw new IllegalArgumentException(
                    "Een cursor heeft geen negatieve delen: " + epoch + ":" + transactieId + ":" + eventId);
        }
    }
}
