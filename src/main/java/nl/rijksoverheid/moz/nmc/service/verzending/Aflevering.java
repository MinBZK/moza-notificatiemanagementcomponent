package nl.rijksoverheid.moz.nmc.service.verzending;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLConfiguratieException;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendAdapter;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendException;
import nl.rijksoverheid.moz.nmc.client.profielservice.GeenEmailadresGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceException;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.sleutel.SleutelGewistException;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;

/**
 * De aflevering van een verzending bij NotifyNL en de indeling van elke fout daarbij: welke fout uitstelt,
 * welke een poging kost en welke de notificatie een eindstatus geeft. {@link VerzendTaakHandler} roept haar
 * buiten een transactie aan en voert de uitkomst uit.
 * <p>
 * Bij een herclaim na een verlopen lease zoekt de aflevering eerst op {@code reference}, zodat een al
 * aangeboden e-mail niet nog eens gaat. Daarna: na {@code geldig_tot} geen verzending meer, anders het adres
 * en de aanroep van NotifyNL.
 * <p>
 * Een fout over het adres of de partij leidt tot een eindstatus ({@code niet-bezorgbaar}): een partij die
 * de Profielservice niet kent (404 of 422) of die geen e-mailadres heeft, of een {@code ValidationError}
 * van NotifyNL op {@code email_address}. Een andere 4xx van NotifyNL, behalve 401, 403 en 429, en een
 * antwoord zonder bruikbaar notificatie-ID liggen aan het verzoek van het NMC en kosten de taak een
 * poging; na {@code nmc.taak.max-pogingen} eindigt de notificatie in {@code technisch-mislukt}. Een
 * 401, 403, 429, 5xx of verbindingsfout bij NotifyNL, een ongeldige NotifyNL-configuratie, elke andere
 * fout van de Profielservice (ook een 400) en een KEK-versie die op deze pod niet geconfigureerd is, stellen de
 * taak uit zonder dat het een taakpoging kost. Is {@code geldig_tot} dan voorbij, dan eindigt de notificatie bij
 * een volgende claim in {@code verlopen}. Bij een herclaim komt die controle pas na het ontsleutelen en
 * het opzoeken bij NotifyNL, dus daar loopt het uitstel door zolang de KEK-versie ontbreekt of NotifyNL faalt.
 * Is de sleutel van de notificatie gewist, of gaan sleutel of gegevens met de geconfigureerde KEK niet open, dan
 * eindigt ze direct in {@code technisch-mislukt}, zodat de Dienstverlener het hoort. Een verkeerde KEK onder een
 * bestaande versie houdt {@link nl.rijksoverheid.moz.nmc.service.sleutel.KekOpstartcontrole} bij het opstarten
 * tegen; zie daar wat die controle niet ziet.
 */
@ApplicationScoped
class Aflevering {

    private final Adresbepaling adresbepaling;
    private final NotifyNLVerzendAdapter verzendAdapter;

    Aflevering(Adresbepaling adresbepaling, NotifyNLVerzendAdapter verzendAdapter) {
        this.adresbepaling = adresbepaling;
        this.verzendAdapter = verzendAdapter;
    }

    /** Wat de aflevering oplevert. */
    sealed interface Uitkomst {}

    /** Wat een fout bij het ontsleutelen betekent. */
    sealed interface Ontsleutelgevolg {}

    /** NotifyNL heeft de e-mail aangenomen, nu of bij een eerdere claim. */
    record Aangeboden(UUID notifyId) implements Uitkomst {}

    /** De notificatie krijgt een eindstatus, als er intussen geen receipt voorging. */
    record Eindstatus(NotificatieStatus naar, Reden reden) implements Uitkomst {}

    /** De taak wordt uitgesteld, en telt als poging als de fout aan het verzoek van het NMC ligt. */
    record Uitstel(boolean kostPoging) implements Uitkomst, Ontsleutelgevolg {}

    /** De fout komt met herhalen niet terug: de notificatie wordt afgehandeld als bij een uitgeputte taak. */
    record NietMeerTeVerzenden() implements Ontsleutelgevolg {}

    /**
     * Levert de verzending af bij NotifyNL, of vindt een eerdere aflevering terug.
     *
     * @param verzending wat de eerste transactie klaarzette
     * @param lease      de lease van de verzendtaak, verlengd vóór de aanroep van NotifyNL
     * @throws nl.rijksoverheid.moz.nmc.service.taak.TaakVerlorenException als de taak intussen bij een andere
     *     worker ligt
     */
    Uitkomst lever(Verzending verzending, TaakHandler.Lease lease) {
        try {
            Optional<UUID> alAangeboden = verzending.herclaim()
                    ? verzendAdapter.zoekOpReference(verzending.pogingId().toString())
                    : Optional.empty();

            if (alAangeboden.isPresent()) {
                return new Aangeboden(alAangeboden.get());
            }

            if (verzending.verlopen()) {
                // Het uitstel na een storing liep voorbij geldig_tot, en de poging ligt niet bij NotifyNL.
                return new Eindstatus(NotificatieStatus.VERLOPEN, Reden.VERLOPEN);
            }

            String emailAdres = adresbepaling.emailAdres(verzending);
            lease.verleng();

            return new Aangeboden(verzendAdapter.verstuurEmail(
                    emailAdres,
                    verzending.templateId(),
                    verzending.personalisation(),
                    verzending.pogingId().toString()));
        } catch (PartijNietGevondenException | GeenEmailadresGevondenException e) {
            Log.infof("Geen contactgegevens voor notificatie %s: %s", verzending.notificatieId(), e.getMessage());

            return new Eindstatus(NotificatieStatus.NIET_BEZORGBAAR, Reden.GEEN_CONTACTGEGEVENS);
        } catch (ProfielServiceException e) {
            // Een 400, 401 of 403 ligt aan de aanroep van het NMC, niet aan de poging: elke notificatie
            // zou anders in de tijd dat het verzoek of de toegang niet klopt op een eindstatus eindigen.
            // Het wachten wordt alleen door geldig_tot begrensd.
            if (e.status().filter(s -> s == 400 || s == 401 || s == 403).isPresent()) {
                Log.errorf(
                        e,
                        "Profielservice weigert de aanroep voor notificatie %s; verzendtaak uitgesteld",
                        verzending.notificatieId());

                return new Uitstel(false);
            }

            Log.warnf(
                    e,
                    "Profielservice niet beschikbaar voor notificatie %s; verzendtaak uitgesteld",
                    verzending.notificatieId());

            return new Uitstel(false);
        } catch (NotifyNLConfiguratieException e) {
            // Een configuratiefout raakt elke notificatie tegelijk en kost daarom geen poging.
            Log.errorf(
                    e,
                    "NotifyNL-configuratie ongeldig; verzendtaak voor notificatie %s uitgesteld",
                    verzending.notificatieId());

            return new Uitstel(false);
        } catch (NotifyNLVerzendException e) {
            return bijNotifyNLFout(e, verzending.notificatieId());
        }
    }

    /**
     * Wat een fout bij het ontsleutelen in de eerste transactie betekent.
     *
     * @param e             de fout
     * @param notificatieId de notificatie, voor de log
     */
    static Ontsleutelgevolg bijOntsleutelfout(OntsleutelenMisluktException e, UUID notificatieId) {
        return switch (e) {
            case KekOntbreektException k -> {
                // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie nog niet. Dat raakt elke notificatie
                // onder die versie en ligt niet aan de notificatie, dus het kost geen poging.
                Log.errorf("%s; verzendtaak voor notificatie %s uitgesteld", k.getMessage(), notificatieId);

                yield new Uitstel(false);
            }
            case SleutelGewistException g -> {
                Log.warnf("%s; notificatie %s is niet meer te verzenden", g.getMessage(), notificatieId);

                yield new NietMeerTeVerzenden();
            }
            default -> {
                // KekOpstartcontrole laat een pod alleen starten als zijn KEK's de sleutels in de database openen;
                // wat hier niet opengaat, is een defect van deze rij en komt met herhalen niet terug.
                Log.errorf("%s; notificatie %s is niet meer te verzenden", e.getMessage(), notificatieId);

                yield new NietMeerTeVerzenden();
            }
        };
    }

    private static Uitkomst bijNotifyNLFout(NotifyNLVerzendException e, UUID notificatieId) {
        if (e.isAdresAfgewezen()) {
            Log.warnf("NotifyNL weigert het adres van notificatie %s (%s)", notificatieId, e.getMessage());

            return new Eindstatus(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR);
        }

        // Een andere 4xx ligt aan het verzoek van het NMC en kost een poging, zodat de notificatie na
        // het maximum op technisch-mislukt eindigt; zo ook een antwoord zonder bruikbaar notificatie-ID,
        // dat zich bij elke herhaling herhaalt. 401, 403, 429, 5xx en een verbindingsfout betreffen de
        // aanroep, niet de poging, en kosten geen poging: een haperende key of toegang zou anders elke
        // notificatie van dat moment op technisch-mislukt zetten.
        if (e.isOnbruikbaarAntwoord()
                || e.status().filter(Aflevering::isFoutVanHetNmc).isPresent()) {
            Log.errorf(e, "NotifyNL weigert het verzoek voor notificatie %s; verzendtaak uitgesteld", notificatieId);

            return new Uitstel(true);
        }

        Log.warnf(e, "NotifyNL niet beschikbaar voor notificatie %s; verzendtaak uitgesteld", notificatieId);

        return new Uitstel(false);
    }

    private static boolean isFoutVanHetNmc(int status) {
        return status / 100 == 4 && status != 401 && status != 403 && status != 429;
    }
}
