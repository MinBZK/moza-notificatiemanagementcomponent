package nl.rijksoverheid.moz.nmc.testhelper;

import java.util.UUID;
import nl.rijksoverheid.moz.nmc.service.DvProvider;

/**
 * Een {@link DvProvider} die altijd dezelfde dienstverlener levert, voor tests en fuzzers zonder Quarkus.
 *
 * @param dvId het id van de dienstverlener
 * @param oin  zijn OIN
 */
public record VasteDvProvider(UUID dvId, String oin) implements DvProvider {

    /** De dienstverlener uit migratie V8, die onder {@code %test} voor elke aanroep geldt. */
    public static VasteDvProvider geconfigureerd() {
        return new VasteDvProvider(NotificatieFixtures.DV_ID, NotificatieFixtures.DV_OIN);
    }

    @Override
    public UUID huidigeDvId() {
        return dvId;
    }

    @Override
    public String huidigeOin() {
        return oin;
    }
}
