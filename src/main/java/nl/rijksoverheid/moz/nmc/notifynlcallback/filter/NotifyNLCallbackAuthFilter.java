package nl.rijksoverheid.moz.nmc.notifynlcallback.filter;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.ext.Provider;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.controller.BearerTokenFilter;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Het filter dat een callback van NotifyNL alleen doorlaat met het bearer token uit
 * {@code notify.callback.bearer-token}. Zonder ingesteld token start de applicatie niet.
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
@NotifyNLCallbackBeveiligd
public class NotifyNLCallbackAuthFilter extends BearerTokenFilter {

    public NotifyNLCallbackAuthFilter(@ConfigProperty(name = "notify.callback.bearer-token") Optional<String> token) {
        super(vereist(token), "Callback van NotifyNL");
    }

    private static Optional<String> vereist(Optional<String> token) {
        if (token.filter(waarde -> !waarde.isBlank()).isEmpty()) {
            throw new IllegalStateException("notify.callback.bearer-token is niet geconfigureerd");
        }

        return token;
    }
}
