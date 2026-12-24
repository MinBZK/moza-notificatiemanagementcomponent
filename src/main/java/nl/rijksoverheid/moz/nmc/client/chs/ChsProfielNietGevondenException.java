package nl.rijksoverheid.moz.nmc.client.chs;

/**
 * De CHS gaf een 404 terug: voor de opgegeven identificatie heeft zij geen profiel.
 */
public class ChsProfielNietGevondenException extends RuntimeException {

    public ChsProfielNietGevondenException() {
        super("De CHS vond geen profiel voor de opgegeven identificatie");
    }
}
