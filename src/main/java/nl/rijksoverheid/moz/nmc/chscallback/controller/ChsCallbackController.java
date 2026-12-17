package nl.rijksoverheid.moz.nmc.chscallback.controller;

import nl.rijksoverheid.moz.nmc.chscallback.api.ChsCallbackApi;
import nl.rijksoverheid.moz.nmc.chscallback.api.model.ContactherstelTerugmelding;
import nl.rijksoverheid.moz.nmc.controller.BuitenFsc;
import nl.rijksoverheid.moz.nmc.helper.Problems;

/**
 * Het endpoint waarop de Contactherstelservice (CHS) een statuswijziging van een contactherstel
 * terugmeldt. De verwerking is er nog niet: een geldige terugmelding krijgt 501. Zonder
 * {@link BuitenFsc} is het, zoals elke controller, alleen te bereiken met het FSC-toegangstoken van een
 * dienstverlener uit het register.
 */
public class ChsCallbackController implements ChsCallbackApi {

    @Override
    public void verwerkTerugmelding(ContactherstelTerugmelding contactherstelTerugmelding) {
        throw Problems.notImplemented(
                "Niet geïmplementeerd", "Het verwerken van een terugmelding van de CHS is nog niet geïmplementeerd");
    }
}
