package nl.rijksoverheid.moz.nmc.service.sleutel;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.interceptor.Interceptor;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.repository.GewrapteSleutel;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;

/**
 * Opstartcontrole die de geconfigureerde KEK's toetst aan de sleutels die al in de database staan. Een
 * KEK met een andere waarde onder een bestaand versienummer heeft een geldige vorm, maar opent geen
 * enkele sleutel die onder die versie is gewrapt.
 * <p>
 * Van elke KEK-versie die in {@code notificatie} voorkomt, wordt één gewrapte sleutel uitgepakt: een
 * query per versie. Gaat die niet open of is de versie niet geconfigureerd, dan start de applicatie
 * niet. Een versie zonder rijen valt niet te controleren.
 * <p>
 * De controle draait vóór de scheduler start (die op {@code StartupEvent} met prioriteit
 * {@link Interceptor.Priority#PLATFORM_BEFORE} begint). Anders kan de onderhoudstaak in de eerste seconden
 * al sleutels herwrappen met een verkeerde KEK, die daarna voor geen enkele pod meer open gaan. Flyway en
 * Hibernate zijn dan al gestart; die horen bij de runtime-init, vóór {@code StartupEvent}.
 */
@Startup(Interceptor.Priority.PLATFORM_BEFORE - 1)
@ApplicationScoped
public class KekOpstartcontrole {

    private final NotificatieRepository notificatieRepository;
    private final Sleutelbeheer sleutelbeheer;

    public KekOpstartcontrole(NotificatieRepository notificatieRepository, Sleutelbeheer sleutelbeheer) {
        this.notificatieRepository = notificatieRepository;
        this.sleutelbeheer = sleutelbeheer;
    }

    // Package-private zodat KekOpstartcontroleTest de controle kan herhalen op rijen die de test zelf plant.
    @PostConstruct
    void controleer() {
        int kekVersie = 0;

        while (true) {
            int boven = kekVersie;
            Optional<GewrapteSleutel> gevonden = QuarkusTransaction.requiringNew()
                    .call(() -> notificatieRepository.eersteSleutelBovenKekVersie(boven));

            if (gevonden.isEmpty()) {
                return;
            }

            kekVersie = gevonden.get().kekVersie();
            controleer(gevonden.get());
        }
    }

    private void controleer(GewrapteSleutel sleutel) {
        try {
            sleutelbeheer.pakUit(
                    sleutel.notificatieId(),
                    new VersleuteldeGegevens(null, null, sleutel.sleutelGewrapt(), sleutel.kekVersie()));
        } catch (KekOntbreektException e) {
            throw new IllegalStateException(
                    "nmc.kek.versie." + sleutel.kekVersie() + " is niet geconfigureerd, terwijl er notificaties"
                            + " met een sleutel onder die versie bestaan",
                    e);
        } catch (OntsleutelenMisluktException e) {
            throw new IllegalStateException(
                    "nmc.kek.versie." + sleutel.kekVersie() + " past niet bij de sleutel van notificatie "
                            + sleutel.notificatieId() + ": de KEK is een andere dan waarmee de sleutels onder deze"
                            + " versie zijn gewrapt, of de sleutel op deze rij is beschadigd",
                    e);
        }
    }
}
