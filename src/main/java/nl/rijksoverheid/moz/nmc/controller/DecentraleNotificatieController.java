package nl.rijksoverheid.moz.nmc.controller;

import io.quarkus.logging.Log;
import jakarta.ws.rs.core.Response;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.api.DecentraleNotificatiesApi;
import nl.rijksoverheid.moz.nmc.api.model.DecentraleNotificatieAanvraagRequest;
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

/**
 * Intake bij decentrale regie: de aanroeper levert het e-mailadres zelf. De aanname antwoordt 202
 * zodra notificatie, event en verzendtaak zijn gecommit.
 */
public class DecentraleNotificatieController implements DecentraleNotificatiesApi {

    private static final String BETROKKENE_TYPE_EMAIL = "EMAIL";

    private final AannameService aannameService;
    private final LogboekContext logboekContext;
    private final HashHelper hashHelper;

    public DecentraleNotificatieController(
            AannameService aannameService, LogboekContext logboekContext, HashHelper hashHelper) {
        this.aannameService = aannameService;
        this.logboekContext = logboekContext;
        this.hashHelper = hashHelper;
    }

    @Override
    // TODO: processingActivityId is een placeholder; vervang hem door de echte URL uit het privacyregister.
    @Logboek(
            name = "decentraleNotificatieAannemen",
            processingActivityId = "https://mijnoverheidzakelijk.nl/verwerkingsactiviteiten/TODO-NMC")
    public Response decentraleNotificatieVersturen(DecentraleNotificatieAanvraagRequest request) {
        // TODO: de logboekcontext via de annotatie zetten in plaats van in de methode.
        logboekContext.setDataSubjectId(hashHelper.hashIdentifier(request.getEmailAdres()));
        logboekContext.setDataSubjectType(BETROKKENE_TYPE_EMAIL);

        try {
            return AannameResponse.notificatieAangenomen(aannameService.neemAan(opdracht(request), request.getDvRef()));
        } catch (OnbekendBerichtTypeException e) {
            throw Problems.badRequest("Notificatie niet aangenomen.", e.getMessage());
        } catch (QuotumOverschredenException e) {
            throw Problems.quotumOverschreden(e.getMessage());
        } catch (Exception e) {
            Log.error("Onverwachte fout bij het aannemen van een decentrale notificatie", e);
            throw Problems.serverError("Aannamefout", "Er kan momenteel geen notificatie worden aangenomen");
        }
    }

    private static AannameOpdracht opdracht(DecentraleNotificatieAanvraagRequest request) {
        return new AannameOpdracht(
                Regie.DECENTRAAL,
                Ontvanger.email(request.getEmailAdres()),
                null,
                BerichtType.vanNaam(request.getBerichtType()),
                request.getBerichtgegevens());
    }
}
