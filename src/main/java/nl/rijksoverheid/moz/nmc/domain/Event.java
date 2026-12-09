package nl.rijksoverheid.moz.nmc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.Type;

/**
 * Eén event: een rij in het eventlog (tabel {@code event}) die één statusovergang van een
 * notificatie vastlegt. Het volgnummer is de versie van de notificatie na de overgang. Het eventlog
 * is append-only: een event verandert nooit meer.
 * <p>
 * Een event bevat geen contactgegevens en geen identificerende nummers van de ontvanger. Van de
 * Dienstverlener staan er alleen het interne {@code dvId} en zijn referentieId in.
 */
@Entity
@Immutable
public class Event {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // De dienstverlener van de notificatie; de feed leest per dienstverlener.
    @Column(name = "dv_id", nullable = false)
    private UUID dvId;

    @Column(name = "notificatie_id", nullable = false)
    private UUID notificatieId;

    // De referentie van de dienstverlener, overgenomen van de notificatie: het event kan langer bestaan
    // dan zijn notificatie. Leeg bij een notificatie van vóór de invoering. Een insert zonder referentie
    // krijgt haar van een databasetrigger.
    @Column(name = "referentie_id")
    private UUID referentieId;

    // Het id van het CloudEvent in feed en callback; de identity-id loopt na een herstel uit back-up terug.
    @Column(name = "cloudevent_id", nullable = false)
    private UUID cloudEventId;

    @Column(nullable = false)
    private long volgnummer;

    // Leeg bij het eerste event van een notificatie.
    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private NotificatieStatus van;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private NotificatieStatus naar;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private Reden reden;

    // Op de klok van het NMC; het tijdstip uit een receipt staat op de poging.
    @Column(nullable = false)
    private OffsetDateTime geregistreerd;

    // Transactie-id van de schrijvende transactie, gevuld door de database; de feed leest het log
    // op (transactie-id, id). Leeg op een event dat in deze sessie is aangemaakt.
    @Type(TransactieIdType.class)
    @Column(name = "transactie_id", insertable = false, updatable = false)
    private Long transactieId;

    protected Event() {
        // Voor JPA
    }

    public Event(
            UUID dvId,
            UUID notificatieId,
            UUID referentieId,
            long volgnummer,
            NotificatieStatus van,
            NotificatieStatus naar,
            Reden reden,
            OffsetDateTime geregistreerd) {
        this.dvId = Objects.requireNonNull(dvId, "dvId is verplicht");
        this.notificatieId = Objects.requireNonNull(notificatieId, "notificatieId is verplicht");
        this.referentieId = referentieId;
        this.cloudEventId = UUID.randomUUID();
        this.volgnummer = volgnummer;
        this.van = van;
        this.naar = Objects.requireNonNull(naar, "naar is verplicht");
        this.reden = reden;
        this.geregistreerd = geregistreerd.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getCloudEventId() {
        return cloudEventId;
    }

    public Long getId() {
        return id;
    }

    public UUID getNotificatieId() {
        return notificatieId;
    }

    /** Het id waaronder de dienstverlener de notificatie kent: de referentieId, of zonder referentie het notificatie-id. */
    public UUID getExternId() {
        return referentieId != null ? referentieId : notificatieId;
    }

    public long getVolgnummer() {
        return volgnummer;
    }

    public NotificatieStatus getVan() {
        return van;
    }

    public NotificatieStatus getNaar() {
        return naar;
    }

    public Reden getReden() {
        return reden;
    }

    public OffsetDateTime getGeregistreerd() {
        return geregistreerd;
    }

    public Long getTransactieId() {
        return transactieId;
    }
}
