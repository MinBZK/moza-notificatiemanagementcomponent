package nl.rijksoverheid.moz.nmc.client.notifynl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.openapi.generator.providers.CredentialsContext;
import io.quarkiverse.openapi.generator.providers.CredentialsProvider;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

@QuarkusTest
class NotifyNLCredentialsProviderTest {

    @Inject
    CredentialsProvider credentialsProvider;

    @Test
    void credentialsProvider_overridtExtensieDefault() {
        // Zonder de @Alternative @Priority-override in NotifyNLCredentialsProvider zou de extensie's
        // eigen config-gebaseerde ConfigCredentialsProvider gebruikt worden, en gaat NotifyNL stilletjes
        // zonder bearer token.
        assertInstanceOf(NotifyNLCredentialsProvider.class, credentialsProvider);
    }

    @Test
    void getBearerToken_retourneertTokenUitHolder() {
        NotifyNLAuthorizationHolder holder = new NotifyNLAuthorizationHolder();
        holder.setBearerToken("test-token");
        NotifyNLCredentialsProvider provider = new NotifyNLCredentialsProvider(holder);

        assertEquals("test-token", provider.getBearerToken(dummyContext()).orElse(null));
    }

    @Test
    void getBearerToken_zonderToken_retourneertLeeg() {
        NotifyNLCredentialsProvider provider = new NotifyNLCredentialsProvider(new NotifyNLAuthorizationHolder());

        assertTrue(provider.getBearerToken(dummyContext()).isEmpty());
    }

    @Test
    void overigeCredentialMethoden_zonderConfiguratie_retournerenLeeg() {
        NotifyNLCredentialsProvider provider = new NotifyNLCredentialsProvider(new NotifyNLAuthorizationHolder());
        CredentialsContext context = dummyContext();

        assertTrue(provider.getApiKey(context).isEmpty());
        assertTrue(provider.getBasicUsername(context).isEmpty());
        assertTrue(provider.getBasicPassword(context).isEmpty());
        assertTrue(provider.getOauth2BearerToken(context).isEmpty());
    }

    // De CHS-client heeft een vast token uit de configuratie, geen JWT per aanroep.
    @Test
    void getBearerToken_andereClient_leestHetTokenUitDeConfiguratie() {
        NotifyNLAuthorizationHolder holder = new NotifyNLAuthorizationHolder();
        holder.setBearerToken("notifynl-jwt");
        NotifyNLCredentialsProvider provider = new NotifyNLCredentialsProvider(holder);
        CredentialsContext chs = CredentialsContext.builder()
                .openApiSpecId("chs_api_yaml")
                .authName("bearer")
                .build();

        assertEquals(
                "test-chs-token-niet-voor-productie",
                provider.getBearerToken(chs).orElse(null));
    }

    private CredentialsContext dummyContext() {
        return CredentialsContext.builder()
                .openApiSpecId("notifynl_api_yaml")
                .authName("BearerAuth")
                .build();
    }
}
