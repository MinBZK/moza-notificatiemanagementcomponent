package nl.rijksoverheid.moz.nmc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.PartitionKey;
import org.hibernate.type.SqlTypes;

/**
 * Eén bijwerking die een worker moet uitvoeren, met {@code due} als timer. Een claim zet een lease en
 * verhoogt het claim-epoch; elke schrijfactie op de taak daarna toetst dat epoch, zodat een worker
 * die zijn lease verloor niets meer kan afronden of uitstellen.
 * <p>
 * De tabel is gepartitioneerd op {@code soort}; alle queries in {@code TaakRepository} noemen de soort,
 * zodat PostgreSQL naar één partitie kan, en {@link PartitionKey} zet hem ook in de updates van
 * Hibernate zelf. Op de claim na lopen wijzigingen via die repository, met een toets op het epoch:
 * daarom zijn er geen setters.
 */
@Entity
@DynamicUpdate
public class Taak {

    @Id
    private UUID id;

    @PartitionKey
    @Enumerated(EnumType.STRING)
    @Column(name = "soort", nullable = false, length = 32, updatable = false)
    private TaakSoort taakSoort;

    // Leeg voor een taak per systeem, zoals onderhoud.
    @Column(name = "dv_id")
    private UUID dvId;

    // Leeg voor een taak per dienstverlener of per systeem.
    @Column(name = "notificatie_id")
    private UUID notificatieId;

    @Column(nullable = false)
    private OffsetDateTime due;

    @Column(name = "lease_tot")
    private OffsetDateTime leaseTot;

    // Hibernate verhoogt het epoch bij de claim in SQL en toetst de oude waarde; de bulkupdates in
    // TaakRepository raken het niet.
    @Version
    @Column(name = "claim_epoch", nullable = false)
    private long claimEpoch;

    // Telt alleen mislukkingen in het NMC zelf; een uitstel na een fout bij een externe dienst niet.
    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.SMALLINT)
    private int pogingen;

    @Column(name = "trace_id", length = 64)
    private String traceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TaakStatus status;

    // Geen contactgegevens, identificerende nummers of berichtinhoud; alleen verwijzingen.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column
    private Map<String, String> payload;

    // Alleen voor de uitvoering na deze claim, niet opgeslagen.
    @Transient
    private OffsetDateTime eindeProefPeriode;

    protected Taak() {
        // Voor JPA
    }

    public Taak(
            TaakSoort taakSoort,
            UUID dvId,
            UUID notificatieId,
            OffsetDateTime due,
            String traceId,
            Map<String, String> payload) {
        this.id = UUID.randomUUID();
        this.taakSoort = Objects.requireNonNull(taakSoort, "taakSoort is verplicht");
        this.dvId = dvId;
        this.notificatieId = notificatieId;
        this.due = Objects.requireNonNull(due, "due is verplicht")
                .withOffsetSameInstant(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
        this.traceId = traceId;
        this.payload = payload;
        this.status = TaakStatus.OPEN;
    }

    /** Zet de lease; bij de flush verhoogt Hibernate het epoch. */
    public void claim(OffsetDateTime leaseTot) {
        this.leaseTot = Objects.requireNonNull(leaseTot, "leaseTot is verplicht");
    }

    /** Merkt de geclaimde taak als proef na een pauze op NotifyNL, die tot {@code eindeProefPeriode} duurt. */
    public void markeerAlsProef(OffsetDateTime eindeProefPeriode) {
        this.eindeProefPeriode = eindeProefPeriode;
    }

    /** Tot wanneer de proef duurt waarvoor deze taak geclaimd is; null als ze geen proef is. */
    public OffsetDateTime getEindeProefPeriode() {
        return eindeProefPeriode;
    }

    public UUID getId() {
        return id;
    }

    public TaakSoort getTaakSoort() {
        return taakSoort;
    }

    public UUID getDvId() {
        return dvId;
    }

    public UUID getNotificatieId() {
        return notificatieId;
    }

    public OffsetDateTime getDue() {
        return due;
    }

    public OffsetDateTime getLeaseTot() {
        return leaseTot;
    }

    public long getClaimEpoch() {
        return claimEpoch;
    }

    public int getPogingen() {
        return pogingen;
    }

    public String getTraceId() {
        return traceId;
    }

    public TaakStatus getStatus() {
        return status;
    }

    public Map<String, String> getPayload() {
        return payload == null ? Map.of() : Map.copyOf(payload);
    }
}
