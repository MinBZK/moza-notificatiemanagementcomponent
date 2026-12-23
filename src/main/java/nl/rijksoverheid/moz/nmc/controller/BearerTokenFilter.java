package nl.rijksoverheid.moz.nmc.controller;

import io.quarkus.logging.Log;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.helper.Problems;

/**
 * De basis voor een filter dat een aanroep alleen doorlaat met één vast bearer token, zoals de callback
 * van NotifyNL en de terugmelding van de CHS. De subklasse levert het token uit haar eigen property en
 * draagt de annotaties ({@code @Provider}, {@code @Priority} en haar name binding). Zonder token
 * weigert het filter elke aanroep; een subklasse die dan niet mag starten, weigert dat zelf.
 */
public abstract class BearerTokenFilter implements ContainerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    // null zonder ingesteld token
    private final byte[] verwachtToken;

    private final String aanroep;

    /**
     * @param token   het token dat de aanroeper moet meesturen; leeg of blanco weigert elke aanroep
     * @param aanroep de naam van de aanroep in de logregel bij een weigering
     */
    protected BearerTokenFilter(Optional<String> token, String aanroep) {
        this.verwachtToken = token.filter(waarde -> !waarde.isBlank())
                .map(waarde -> waarde.getBytes(StandardCharsets.UTF_8))
                .orElse(null);
        this.aanroep = aanroep;
    }

    @Override
    public void filter(ContainerRequestContext requestContext) {
        String authorizationHeader = requestContext.getHeaderString(HttpHeaders.AUTHORIZATION);

        if (verwachtToken == null
                || authorizationHeader == null
                || !heeftBearerSchema(authorizationHeader)
                || !tokenGeldig(authorizationHeader.substring(BEARER_PREFIX.length()))) {
            Log.warnf("%s geweigerd: geen of een ongeldig bearer token", aanroep);
            throw Problems.unauthorized("Niet geautoriseerd", "Geldig bearer token vereist");
        }
    }

    /** Het schema is niet hoofdlettergevoelig (RFC 9110). */
    private static boolean heeftBearerSchema(String authorizationHeader) {
        return authorizationHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length());
    }

    /** Vergelijkt in constante tijd, om timing-aanvallen te voorkomen. */
    private boolean tokenGeldig(String ontvangen) {
        return MessageDigest.isEqual(verwachtToken, ontvangen.getBytes(StandardCharsets.UTF_8));
    }
}
