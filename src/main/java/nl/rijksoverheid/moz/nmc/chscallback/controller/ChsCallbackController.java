package nl.rijksoverheid.moz.nmc.chscallback.controller;

import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.chscallback.api.ChsCallbackApi;
import nl.rijksoverheid.moz.nmc.chscallback.api.model.ContactherstelTerugmelding;
import nl.rijksoverheid.moz.nmc.chscallback.filter.ChsCallbackBeveiligd;
import nl.rijksoverheid.moz.nmc.controller.BuitenFsc;
import nl.rijksoverheid.moz.nmc.controller.Verwerkingsactiviteiten;
import nl.rijksoverheid.moz.nmc.helper.Problems;

/**
 * Het endpoint waarop de Contactherstelservice (CHS) een statuswijziging van een contactherstel
 * terugmeldt. De verwerking is er nog niet: een geldige terugmelding krijgt 501. De CHS is geen
 * dienstverlener en komt niet over FSC; zoals bij NotifyNL toetst een eigen bearer token de toegang.
 */
@BuitenFsc
@ChsCallbackBeveiligd
public class ChsCallbackController implements ChsCallbackApi {

    // TODO de ontvanger van het contactherstel is de betrokkene; die is pas op te zoeken als de NMC het
    // contactherstelId bij de notificatie opslaat.
    private static final String BETROKKENE_ONBEKEND = "onbekend";
    private static final String BETROKKENE_TYPE_ONBEKEND = "ONBEKEND";

    private final LogboekContext logboekContext;

    public ChsCallbackController(LogboekContext logboekContext) {
        this.logboekContext = logboekContext;
    }

    @Override
    @Logboek(name = "terugmeldingOntvangen", processingActivityId = Verwerkingsactiviteiten.CONTACTHERSTEL)
    public void verwerkTerugmelding(ContactherstelTerugmelding contactherstelTerugmelding) {
        logboekContext.setDataSubjectId(BETROKKENE_ONBEKEND);
        logboekContext.setDataSubjectType(BETROKKENE_TYPE_ONBEKEND);

        throw Problems.notImplemented(
                "Niet geïmplementeerd", "Het verwerken van een terugmelding van de CHS is nog niet geïmplementeerd");
    }
}
