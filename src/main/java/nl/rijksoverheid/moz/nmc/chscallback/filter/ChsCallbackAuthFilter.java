package nl.rijksoverheid.moz.nmc.chscallback.filter;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.ext.Provider;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.controller.BearerTokenFilter;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Het filter dat een terugmelding van de CHS alleen doorlaat met het bearer token uit
 * {@code nmc.chs.callback-bearer-token}. Zonder ingesteld token weigert het elke terugmelding.
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
@ChsCallbackBeveiligd
public class ChsCallbackAuthFilter extends BearerTokenFilter {

    /** Leest het token niet uit ChsConfig: een provider ontstaat voordat de config-mappings er zijn. */
    public ChsCallbackAuthFilter(@ConfigProperty(name = "nmc.chs.callback-bearer-token") Optional<String> token) {
        super(token, "Terugmelding van de CHS");
    }
}
