package nl.rijksoverheid.moz.nmc.service.verzending;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.Map;
import nl.rijksoverheid.moz.nmc.client.profielservice.GeenEmailadresGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijIdentificatie;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceAdapter;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceException;
import nl.rijksoverheid.moz.nmc.controller.IdentificatieType;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;

/**
 * Bepaalt de ontvanger en het adres van een verzending: het ontsleutelen van de gegevens op de rij en, bij
 * centrale regie, het opzoeken van het e-mailadres bij de Profielservice. Wat een fout daarbij betekent,
 * beslist {@link Aflevering}.
 */
@ApplicationScoped
class Adresbepaling {

    private final Sleutelbeheer sleutelbeheer;
    private final ProfielServiceAdapter profielServiceAdapter;

    Adresbepaling(Sleutelbeheer sleutelbeheer, ProfielServiceAdapter profielServiceAdapter) {
        this.sleutelbeheer = sleutelbeheer;
        this.profielServiceAdapter = profielServiceAdapter;
    }

    /**
     * Ontsleutelt de ontvanger en de personalisatie, in de transactie van de aanroeper: gaat dat mis, dan rolt
     * die transactie terug.
     *
     * @throws nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException als de gegevens niet
     *     opengaan, ook als de KEK-versie ontbreekt of de sleutel gewist is
     */
    Gegevens ontsleutel(Notificatie notificatie) {
        Ontvanger ontvanger =
                sleutelbeheer.ontsleutelOntvanger(notificatie.getId(), notificatie.getVersleuteldeGegevens());
        Map<String, String> personalisation =
                sleutelbeheer.ontsleutelPersonalisation(notificatie.getId(), notificatie.getVersleuteldeGegevens());

        return new Gegevens(ontvanger, personalisation);
    }

    /**
     * Het e-mailadres van de ontvanger: bij decentrale regie dat van de aanroeper, bij centrale regie dat uit
     * de Profielservice. Het adres uit de Profielservice wordt alleen gebruikt en niet opgeslagen.
     *
     * @throws PartijNietGevondenException     als de Profielservice de partij niet kent
     * @throws GeenEmailadresGevondenException als de partij geen e-mailadres heeft
     * @throws ProfielServiceException         bij een andere fout van de Profielservice
     */
    String emailAdres(Verzending verzending) {
        if (verzending.regie() == Regie.DECENTRAAL) {
            return verzending.ontvanger().waarde();
        }

        return profielServiceAdapter.zoekEmailAdres(new PartijIdentificatie(
                IdentificatieType.valueOf(verzending.ontvanger().soort().name()),
                verzending.ontvanger().waarde(),
                verzending.dienstverlener(),
                verzending.dienst()));
    }

    /**
     * De ontsleutelde gegevens van een notificatie.
     *
     * @param ontvanger       wie de notificatie krijgt
     * @param personalisation de variabelen voor het template
     */
    record Gegevens(Ontvanger ontvanger, Map<String, String> personalisation) {}
}
