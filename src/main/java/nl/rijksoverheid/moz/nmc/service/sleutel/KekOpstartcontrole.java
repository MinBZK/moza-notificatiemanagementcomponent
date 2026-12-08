package nl.rijksoverheid.moz.nmc.service.sleutel;

import io.quarkus.logging.Log;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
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
 * query per versie. Gaat die niet open, dan start de applicatie niet. Een versie zonder rijen valt niet
 * te controleren. Een versie die hier niet is geconfigureerd, houdt het opstarten niet tegen en geeft
 * alleen een waarschuwing: tijdens de uitrol van een rotatie kent een oude pod de nieuwe versie nog niet.
 */
@Startup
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
            Log.warnf(
                    "KEK-versie %d is niet geconfigureerd, terwijl er notificaties met een sleutel onder die"
                            + " versie bestaan",
                    sleutel.kekVersie());
        } catch (OntsleutelenMisluktException e) {
            throw new IllegalStateException(
                    "nmc.kek.versie." + sleutel.kekVersie() + " opent de sleutel van notificatie "
                            + sleutel.notificatieId() + " niet: de KEK van deze versie is een andere dan waarmee"
                            + " de bestaande sleutels zijn gewrapt",
                    e);
        }
    }
}
