package nl.rijksoverheid.moz.nmc.controller;

/**
 * De verwerkingsactiviteiten waaronder de NMC in het Logboek Dataverwerkingen registreert. Elke
 * waarde is de URN die als {@code dpl.core.processing_activity_id} in de logregel komt en staat met
 * haar omschrijving in het register van verwerkingsactiviteiten (ADR 0036). Een waarde verandert
 * niet van betekenis en wordt niet hergebruikt. Een nieuwe waarde of operatie komt eerst in de ADR.
 */
public final class Verwerkingsactiviteiten {

    // Het OIN is dat van Logius, de verwerkingsverantwoordelijke.
    private static final String NAMESPACE = "urn:nld:oin:00000001822477348000:systeem:nmc:verwerkingsactiviteit:";

    /** Een notificatie van een dienstverlener aannemen en naar de ontvanger verzenden. */
    public static final String NOTIFICATIE_VERSTUREN = NAMESPACE + "notificatie-versturen";

    /** De afleverstatus van een notificatie verwerken en aan de dienstverlener leveren. */
    public static final String AFLEVERSTATUS_TERUGKOPPELEN = NAMESPACE + "afleverstatus-terugkoppelen";

    /** Een contactherstel starten, opvragen en afronden of intrekken, en de terugmelding erover ontvangen. */
    public static final String CONTACTHERSTEL = NAMESPACE + "contactherstel";

    private Verwerkingsactiviteiten() {}
}
