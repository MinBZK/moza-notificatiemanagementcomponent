package nl.rijksoverheid.moz.nmc;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.Map;

/**
 * Testprofiel zonder ingestelde Contactherstelservice, zoals de applicatie standaard draait.
 */
public class ChsNietIngesteldProfiel implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of("nmc.chs.url", "", "nmc.chs.bearer-token", "", "nmc.chs.link", "");
    }
}
