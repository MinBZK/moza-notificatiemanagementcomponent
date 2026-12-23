package nl.rijksoverheid.moz.nmc.service.sleutel;

import io.quarkus.logging.Log;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.interceptor.Interceptor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.repository.GewrapteSleutel;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;

/**
 * Opstartcontrole die de geconfigureerde KEK's toetst aan de sleutels die al in de database staan. Een
 * KEK met een andere waarde onder een bestaand versienummer heeft een geldige vorm, maar opent geen
 * enkele sleutel die onder die versie is gewrapt.
 * <p>
 * Per KEK-versie die in {@code notificatie} voorkomt, worden tot {@value #PROEVEN_PER_VERSIE} gewrapte sleutels
 * uitgepakt (een query per versie), alleen van notificaties zonder eindstatus: van de andere is de sleutel niet
 * meer nodig. Gaat er één open, dan klopt de KEK; de sleutels die niet opengingen zijn een defect van hun rij, en
 * een verzendtaak die zo'n notificatie oppakt, zet haar op {@code technisch-mislukt}, of op
 * {@code bezorgstatus-onbekend} als er al een poging gepland is. De applicatie start niet als:
 * <ul>
 *   <li>een versie niet geconfigureerd is;
 *   <li>van twee of meer geprobeerde sleutels er geen opengaat;
 *   <li>de enige sleutel onder de huidige versie niet opengaat. Met een verkeerde huidige KEK zou deze pod nieuwe
 *       sleutels wrappen en oude herwrappen die geen andere pod kan openen.
 * </ul>
 * De enige sleutel onder een oudere versie die niet opengaat, houdt het opstarten niet tegen: een defecte rij
 * valt dan niet van een verkeerde KEK te onderscheiden, en in beide gevallen raakt het alleen die notificatie.
 * <p>
 * Een versie zonder zulke rijen valt niet te controleren. Krijgt die versie later rijen van een pod met een
 * andere waarde voor dezelfde versie, dan gaan die op deze pod niet open en krijgen ze op dezelfde manier een
 * eindstatus.
 * <p>
 * De controle draait vóór de scheduler start (die op {@code StartupEvent} met prioriteit
 * {@link Interceptor.Priority#PLATFORM_BEFORE} begint). Anders kan de onderhoudstaak in de eerste seconden
 * al sleutels herwrappen met een verkeerde KEK, die daarna voor geen enkele pod meer open gaan. Flyway en
 * Hibernate zijn dan al gestart; die horen bij de runtime-init, vóór {@code StartupEvent}.
 */
@Startup(Interceptor.Priority.PLATFORM_BEFORE - 1)
@ApplicationScoped
public class KekOpstartcontrole {

    static final int PROEVEN_PER_VERSIE = 3;

    private static final List<NotificatieStatus> OPEN_STATUSSEN = Arrays.stream(NotificatieStatus.values())
            .filter(status -> !status.isEindstatus())
            .toList();

    private final NotificatieRepository notificatieRepository;
    private final Sleutelbeheer sleutelbeheer;

    public KekOpstartcontrole(NotificatieRepository notificatieRepository, Sleutelbeheer sleutelbeheer) {
        this.notificatieRepository = notificatieRepository;
        this.sleutelbeheer = sleutelbeheer;
    }

    /**
     * Voert de controle uit bij het aanmaken van de bean. Package-private zodat KekOpstartcontroleTest de
     * controle kan herhalen op rijen die de test zelf plant.
     */
    @PostConstruct
    void controleer() {
        int kekVersie = 0;

        while (true) {
            int boven = kekVersie;
            List<GewrapteSleutel> sleutels = QuarkusTransaction.requiringNew()
                    .call(() -> notificatieRepository.sleutelsVanVolgendeKekVersie(
                            boven, OPEN_STATUSSEN, PROEVEN_PER_VERSIE));

            if (sleutels.isEmpty()) {
                return;
            }

            kekVersie = sleutels.getFirst().kekVersie();
            controleer(kekVersie, sleutels);
        }
    }

    private void controleer(int kekVersie, List<GewrapteSleutel> sleutels) {
        List<UUID> nietOpen = new ArrayList<>();
        OntsleutelenMisluktException laatste = null;

        for (GewrapteSleutel sleutel : sleutels) {
            try {
                sleutelbeheer.pakUit(
                        sleutel.notificatieId(),
                        new VersleuteldeGegevens(null, null, sleutel.sleutelGewrapt(), sleutel.kekVersie()));
                waarschuwVoor(kekVersie, nietOpen);

                return;
            } catch (KekOntbreektException e) {
                throw new IllegalStateException(
                        "nmc.kek.versie." + kekVersie + " is niet geconfigureerd, terwijl er notificaties"
                                + " met een sleutel onder die versie bestaan",
                        e);
            } catch (OntsleutelenMisluktException e) {
                nietOpen.add(sleutel.notificatieId());
                laatste = e;
            }
        }

        if (nietOpen.size() == 1 && kekVersie != sleutelbeheer.huidigeKekVersie()) {
            waarschuwVoor(kekVersie, nietOpen);

            return;
        }

        throw new IllegalStateException(
                "nmc.kek.versie." + kekVersie + " past niet bij de sleutel van notificatie "
                        + String.join(
                                ", ", nietOpen.stream().map(UUID::toString).toList())
                        + ": de KEK is een andere dan waarmee de sleutels onder deze versie zijn gewrapt, of de"
                        + " sleutel op deze rij is beschadigd",
                laatste);
    }

    private static void waarschuwVoor(int kekVersie, List<UUID> nietOpen) {
        if (!nietOpen.isEmpty()) {
            Log.warnf(
                    "nmc.kek.versie.%d opent de sleutel van notificatie %s niet; een verzendtaak die zo'n"
                            + " notificatie oppakt, geeft haar een eindstatus",
                    kekVersie, nietOpen);
        }
    }
}
