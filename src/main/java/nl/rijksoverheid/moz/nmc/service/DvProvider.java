package nl.rijksoverheid.moz.nmc.service;

import java.util.UUID;

/**
 * Levert de dienstverlener namens wie een aanroep wordt gedaan.
 */
public interface DvProvider {

    UUID huidigeDvId();

    /** Het OIN van die dienstverlener, zoals het in het register staat. */
    String huidigeOin();
}
