package nl.rijksoverheid.moz.nmc.config;

import io.smallrye.config.ConfigMapping;
import java.net.URI;
import java.util.Optional;

/**
 * De koppeling met de Contactherstelservice (CHS) onder {@code nmc.chs}. Zonder {@link #url()} stuurt
 * het NMC niets naar de CHS; {@link ConfigValidatie} eist de andere waarden zodra er een url is. De
 * REST-client leest url en token zelf, via {@code quarkus.rest-client.chs.url} en
 * {@code quarkus.openapi-generator.chs_api_yaml.auth.bearer.bearer-token}.
 */
@ConfigMapping(prefix = "nmc.chs")
public interface ChsConfig {

    /**
     * Het adres van de CHS. Leeg betekent: het NMC start geen contactherstel.
     */
    Optional<URI> url();

    /**
     * Het token dat het NMC als bearer meestuurt naar de CHS.
     */
    Optional<String> bearerToken();

    /**
     * Het adres dat de CHS bij elke start als {@code organisatie.link} meekrijgt.
     */
    Optional<URI> link();

    /**
     * Het token dat de CHS als bearer meestuurt op de terugmelding. Leeg betekent: elke terugmelding
     * wordt geweigerd. {@code ChsCallbackAuthFilter} leest het zelf, omdat een provider ontstaat
     * voordat deze mapping er is; het staat hier omdat de mapping elke property onder
     * {@code nmc.chs} moet kennen.
     */
    Optional<String> callbackBearerToken();
}
