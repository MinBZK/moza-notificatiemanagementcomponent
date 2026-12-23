package nl.rijksoverheid.moz.nmc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.util.Optional;
import java.util.UUID;

/**
 * Het register uit de onboarding. Het OIN uit het FSC-toegangstoken van een aanroep wijst de rij aan.
 * <p>
 * De kolom {@code max_cursorleeftijd} (een {@code interval}, leeg is de default uit de configuratie) is
 * niet gemapt: alleen het opruimen van het eventlog leest hem, in native SQL.
 */
@Entity
public class Dienstverlener {

    @Id
    private UUID id;

    @Column(nullable = false, length = 20)
    private String oin;

    // Ook de naam waaronder de Profielservice een voorkeur aan deze dienstverlener koppelt.
    @Column(nullable = false, length = 200)
    private String naam;

    // Leeg betekent: de standaard uit nmc.aanname.quotum-per-dag.
    @Column(name = "quotum_per_dag")
    private Integer quotumPerDag;

    // Leeg is geen webhook.
    @Column(name = "webhook_url", length = 2048)
    private String webhookUrl;

    // Leeg is de default uit de configuratie.
    @Column(name = "webhook_max_mislukkingen")
    private Integer webhookMaxMislukkingen;

    // Leeg is de default uit de configuratie.
    @Column(name = "webhook_bundel")
    private Integer webhookBundel;

    protected Dienstverlener() {
        // Voor JPA
    }

    public UUID getId() {
        return id;
    }

    public String getOin() {
        return oin;
    }

    public String getNaam() {
        return naam;
    }

    /** Het maximum aantal aannames per dag, als dat begrensd is. */
    public Optional<Integer> getQuotumPerDag() {
        return Optional.ofNullable(quotumPerDag);
    }

    /** De webhook uit de onboarding, als de dienstverlener er een heeft; nog niet gevalideerd. */
    public Optional<String> getWebhookUrl() {
        return Optional.ofNullable(webhookUrl);
    }

    /** Het aantal mislukte leveringen waarna de webhook pauzeert, als daar een afspraak over is. */
    public Optional<Integer> getWebhookMaxMislukkingen() {
        return Optional.ofNullable(webhookMaxMislukkingen);
    }

    /** Hoeveel events per aanroep naar de webhook gaan, als de dienstverlener dat afwijkend wil. */
    public Optional<Integer> getWebhookBundel() {
        return Optional.ofNullable(webhookBundel);
    }
}
