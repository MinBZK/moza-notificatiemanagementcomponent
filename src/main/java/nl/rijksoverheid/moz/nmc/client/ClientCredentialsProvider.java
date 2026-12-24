package nl.rijksoverheid.moz.nmc.client;

import io.quarkiverse.openapi.generator.providers.ConfigCredentialsProvider;
import io.quarkiverse.openapi.generator.providers.CredentialsContext;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLAuthorizationHolder;

/**
 * De provider van de credentials voor alle gegenereerde clients; de extensie kent er maar één. Voor
 * NotifyNL is het bearer token een JWT die per aanroep wordt gebouwd. Elke andere client krijgt, zoals
 * van de standaard {@link ConfigCredentialsProvider}, de waarden uit
 * {@code quarkus.openapi-generator.<spec>.auth.<schema>.*}.
 */
@Alternative
@Priority(200)
@ApplicationScoped
public class ClientCredentialsProvider extends ConfigCredentialsProvider {

    private static final String NOTIFYNL_SPEC = "notifynl_api_yaml";

    private final NotifyNLAuthorizationHolder authorizationHolder;

    public ClientCredentialsProvider(NotifyNLAuthorizationHolder authorizationHolder) {
        this.authorizationHolder = authorizationHolder;
    }

    @Override
    public Optional<String> getBearerToken(CredentialsContext context) {
        if (!NOTIFYNL_SPEC.equals(context.getOpenApiSpecId())) {
            return super.getBearerToken(context);
        }

        return authorizationHolder.getBearerToken();
    }
}
