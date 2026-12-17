package nl.rijksoverheid.moz.nmc.helper;

import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class HashHelper {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final SecretKeySpec pepperKey;

    public HashHelper(@ConfigProperty(name = "hash.pepper") Optional<String> pepper) {
        String pepperValue = pepper.filter(s -> !s.isBlank())
                .orElseThrow(() -> new IllegalStateException("hash.pepper is niet geconfigureerd"));
        this.pepperKey = new SecretKeySpec(pepperValue.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
    }

    public String hashIdentifier(String identifier) {
        if (identifier == null) {
            return null;
        }

        return Base64.getEncoder().encodeToString(mac(pepperKey).doFinal(identifier.getBytes(StandardCharsets.UTF_8)));
    }

    private static Mac mac(SecretKeySpec sleutel) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(sleutel);

            return mac;
        } catch (GeneralSecurityException e) { // onbereikbaar: elke JVM levert HmacSHA256 en de sleutel is nooit leeg
            throw new IllegalStateException("HmacSHA256 kon niet worden geïnitialiseerd", e);
        }
    }
}
