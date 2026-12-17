package nl.rijksoverheid.moz.nmc.chscallback.filter;

import io.quarkus.logging.Log;
import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.ext.Provider;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.helper.Problems;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Laat een terugmelding van de CHS alleen door met het bearer token uit
 * {@code nmc.chs.callback-bearer-token}. Zonder ingesteld token weigert hij elke terugmelding.
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
@ChsCallbackBeveiligd
public class ChsCallbackAuthFilter implements ContainerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    // null zonder ingesteld token
    private final byte[] verwachtToken;

    // Niet uit ChsConfig: een provider ontstaat voordat de config-mappings er zijn.
    public ChsCallbackAuthFilter(@ConfigProperty(name = "nmc.chs.callback-bearer-token") Optional<String> token) {
        this.verwachtToken = token.filter(waarde -> !waarde.isBlank())
                .map(waarde -> waarde.getBytes(StandardCharsets.UTF_8))
                .orElse(null);
    }

    @Override
    public void filter(ContainerRequestContext requestContext) {
        String authorizationHeader = requestContext.getHeaderString(HttpHeaders.AUTHORIZATION);

        if (verwachtToken == null
                || authorizationHeader == null
                || !authorizationHeader.startsWith(BEARER_PREFIX)
                || !tokenGeldig(authorizationHeader.substring(BEARER_PREFIX.length()))) {
            Log.warn("Terugmelding van de CHS geweigerd: geen of een ongeldig bearer token");
            throw Problems.unauthorized("Niet geautoriseerd", "Geldig bearer token vereist");
        }
    }

    // Constant-time vergelijking om timing-aanvallen te voorkomen
    private boolean tokenGeldig(String ontvangen) {
        return MessageDigest.isEqual(verwachtToken, ontvangen.getBytes(StandardCharsets.UTF_8));
    }
}
