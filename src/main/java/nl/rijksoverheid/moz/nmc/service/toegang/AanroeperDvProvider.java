package nl.rijksoverheid.moz.nmc.service.toegang;

import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.config.FscConfig;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Levert de dienstverlener uit het FSC-toegangstoken van de lopende aanroep. Staat de controle van
 * het token uit, dan is het de vaste dienstverlener uit {@code nmc.dienstverlener.id}; de rij ervoor
 * komt uit de migratie, en zijn OIN wordt bij elke vraag in het register opgezocht. Eager bij het
 * opstarten, zodat een ongeldige waarde de applicatie niet laat starten.
 */
@Startup
@ApplicationScoped
public class AanroeperDvProvider implements DvProvider {

    private static final String GEEN_DIENSTVERLENER = "Voor deze aanroep is geen dienstverlener vastgesteld";

    private final boolean uitToken;
    private final Aanroeper aanroeper;
    private final DienstverlenerRepository dienstverlenerRepository;
    private final UUID geconfigureerdeDvId;

    public AanroeperDvProvider(
            FscConfig fsc,
            Aanroeper aanroeper,
            DienstverlenerRepository dienstverlenerRepository,
            @ConfigProperty(name = "nmc.dienstverlener.id") String dvId) {
        this.uitToken = fsc.ingeschakeld();
        this.aanroeper = aanroeper;
        this.dienstverlenerRepository = dienstverlenerRepository;

        try {
            this.geconfigureerdeDvId = UUID.fromString(dvId.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("nmc.dienstverlener.id is geen UUID: " + dvId);
        }
    }

    /**
     * @throws IllegalStateException als de controle van het token aan staat en er voor deze aanroep geen
     *                               dienstverlener is vastgesteld
     */
    @Override
    public UUID huidigeDvId() {
        if (!uitToken) {
            return geconfigureerdeDvId;
        }

        return aanroeper.dvId().orElseThrow(() -> new IllegalStateException(GEEN_DIENSTVERLENER));
    }

    /**
     * @throws IllegalStateException als de controle van het token aan staat en er voor deze aanroep geen
     *                               dienstverlener is vastgesteld, of als de vaste dienstverlener niet in
     *                               het register staat
     */
    @Override
    public String huidigeOin() {
        if (!uitToken) {
            return dienstverlenerRepository
                    .findByIdOptional(geconfigureerdeDvId)
                    .map(Dienstverlener::getOin)
                    .orElseThrow(() -> new IllegalStateException(
                            "nmc.dienstverlener.id " + geconfigureerdeDvId + " staat niet in het register"));
        }

        return aanroeper.oin().orElseThrow(() -> new IllegalStateException(GEEN_DIENSTVERLENER));
    }
}
