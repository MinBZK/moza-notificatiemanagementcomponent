package nl.rijksoverheid.moz.nmc.controller;

import io.quarkus.logging.Log;
import jakarta.ws.rs.core.Response;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.api.CentraleNotificatiesApi;
import nl.rijksoverheid.moz.nmc.api.model.NotificatieAanvraagRequest;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.helper.AannameResponse;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.helper.Problems;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.service.OnbekendBerichtTypeException;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameOpdracht;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameService;
import nl.rijksoverheid.moz.nmc.service.aanname.QuotumOverschredenException;
import nl.rijksoverheid.moz.nmc.service.aanname.ReferentieIdBestaatAlException;

/**
 * Intake bij centrale regie: de aanroeper levert een identificerend nummer, het NMC haalt het adres
 * pas in de verzendtaak op. De aanname antwoordt 202 zodra notificatie, event en verzendtaak zijn
 * gecommit.
 */
public class CentraleNotificatieController implements CentraleNotificatiesApi {

    private final AannameService aannameService;
    private final LogboekContext logboekContext;
    private final HashHelper hashHelper;

    public CentraleNotificatieController(
            AannameService aannameService, LogboekContext logboekContext, HashHelper hashHelper) {
        this.aannameService = aannameService;
        this.logboekContext = logboekContext;
        this.hashHelper = hashHelper;
    }

    @Override
    // TODO #754 (LDV Logboek annotaties hebben placeholder URL)
    // processingActivityId is een placeholder, vervang door de echte URL uit het privacy-register.
    @Logboek(
            name = "notificatieAannemen",
            processingActivityId = "https://mijnoverheidzakelijk.nl/verwerkingsactiviteiten/TODO-NMC")
    public Response notificatieVersturen(NotificatieAanvraagRequest notificatieAanvraagRequest) {
        // TODO #758 (Logboek context setten via annotatie ipv in method body)
        logboekContext.setDataSubjectId(hashHelper.hashIdentifier(notificatieAanvraagRequest.getIdentificatieNummer()));
        logboekContext.setDataSubjectType(String.valueOf(notificatieAanvraagRequest.getIdentificatieType()));

        try {
            aannameService.neemAan(opdracht(notificatieAanvraagRequest));

            return AannameResponse.notificatieAangenomen(notificatieAanvraagRequest.getReferentieId());
        } catch (OnbekendBerichtTypeException e) {
            throw Problems.badRequest("Notificatie niet aangenomen.", e.getMessage());
        } catch (ReferentieIdBestaatAlException e) {
            throw Problems.referentieIdBestaatAl(e.getMessage());
        } catch (QuotumOverschredenException e) {
            throw Problems.quotumOverschreden(e.getMessage());
        } catch (Exception e) {
            Log.error("Onverwachte fout bij het aannemen van een notificatie", e);
            throw Problems.serverError("Aannamefout", "Er kan momenteel geen notificatie worden aangenomen");
        }
    }

    private static AannameOpdracht opdracht(NotificatieAanvraagRequest request) {
        return new AannameOpdracht(
                request.getReferentieId(),
                Regie.CENTRAAL,
                new Ontvanger(soort(request.getIdentificatieType()), request.getIdentificatieNummer()),
                request.getDienst(),
                BerichtType.vanNaam(request.getBerichtType()),
                request.getBerichtgegevens());
    }

    private static Ontvanger.Soort soort(IdentificatieType type) {
        return switch (type) {
            case BSN -> Ontvanger.Soort.BSN;
            case KVK -> Ontvanger.Soort.KVK;
            case RSIN -> Ontvanger.Soort.RSIN;
        };
    }
}
