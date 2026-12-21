package nl.rijksoverheid.moz.nmc.service.verzending;

import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.service.Regie;

/**
 * Wat de eerste transactie van {@link VerzendTaakHandler} voor de aflevering klaarzet: de ontsleutelde
 * ontvanger en personalisatie, en wat er na het sluiten van de transactie nog over de notificatie nodig is.
 *
 * @param notificatieId   de notificatie
 * @param dvId            de dienstverlener van de notificatie
 * @param pogingId        de poging, ook de {@code reference} bij NotifyNL
 * @param herclaim        of de poging al bestond, zodat ze bij NotifyNL kan liggen
 * @param verlopen        of {@code geldig_tot} bij een herclaim voorbij is
 * @param ontvanger       de ontsleutelde ontvanger
 * @param regie           centrale of decentrale regie
 * @param dienstverlener  de naam van de dienstverlener, voor de Profielservice
 * @param dienst          de dienst, voor de Profielservice
 * @param templateId      het NotifyNL-template
 * @param personalisation de ontsleutelde variabelen voor het template
 * @param traceId         de trace van de verzendtaak
 */
record Verzending(
        UUID notificatieId,
        UUID dvId,
        UUID pogingId,
        boolean herclaim,
        boolean verlopen,
        Ontvanger ontvanger,
        Regie regie,
        String dienstverlener,
        String dienst,
        String templateId,
        Map<String, String> personalisation,
        String traceId) {}
