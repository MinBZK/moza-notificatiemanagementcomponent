package nl.rijksoverheid.moz.nmc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Eén verzending van een notificatie bij NotifyNL. Een receipt wordt via het NotifyNL-id aan de
 * poging gekoppeld.
 */
@Entity
public class Poging {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "notificatie_id", nullable = false)
    private UUID notificatieId;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.SMALLINT)
    private int nummer;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PogingStatus status;

    @Column(name = "notify_id")
    private UUID notifyId;

    // NotifyNL-id's van een dubbele verzending na een herclaim; zelfde ontvanger en inhoud.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "duplicaat_ids", nullable = false)
    private List<UUID> duplicaatIds = new ArrayList<>();

    @Column(name = "verzonden_op")
    private OffsetDateTime verzondenOp;

    @Column(name = "receipt_tijdstip")
    private OffsetDateTime receiptTijdstip;

    // Het tijdstip van de bezorging waarop de vaststellingstermijn loopt; een latere faalreceipt laat het
    // staan, een bezorging na een fout zet het opnieuw.
    @Column(name = "bezorgd_op")
    private OffsetDateTime bezorgdOp;

    // Letterlijk de status die NotifyNL het laatst stuurde, in volgorde van binnenkomst: ook een status die
    // het NMC niet kent, en ook een oudere receipt die de uitkomst niet verandert.
    @Column(name = "laatste_notify_status", length = 64)
    private String laatsteNotifyStatus;

    protected Poging() {
        // Voor JPA
    }

    public Poging(UUID notificatieId, int nummer) {
        this.notificatieId = Objects.requireNonNull(notificatieId, "notificatieId is verplicht");
        this.nummer = nummer;
        this.status = PogingStatus.GEPLAND;
    }

    public UUID getId() {
        return id;
    }

    public UUID getNotificatieId() {
        return notificatieId;
    }

    public int getNummer() {
        return nummer;
    }

    public PogingStatus getStatus() {
        return status;
    }

    public UUID getNotifyId() {
        return notifyId;
    }

    public List<UUID> getDuplicaatIds() {
        return List.copyOf(duplicaatIds);
    }

    public OffsetDateTime getVerzondenOp() {
        return verzondenOp;
    }

    public OffsetDateTime getReceiptTijdstip() {
        return receiptTijdstip;
    }

    /** De status die NotifyNL het laatst stuurde, in volgorde van binnenkomst; null zolang er geen was. */
    public String getLaatsteNotifyStatus() {
        return laatsteNotifyStatus;
    }

    public void registreerNotifyStatus(String status) {
        this.laatsteNotifyStatus = Objects.requireNonNull(status, "status is verplicht");
    }

    /** Het tijdstip van de bezorging waarop de vaststellingstermijn loopt; null als er geen delivered was. */
    public OffsetDateTime getBezorgdOp() {
        return bezorgdOp;
    }

    /**
     * Legt vast dat NotifyNL de poging heeft aangenomen.
     *
     * @throws IllegalStateException als de poging niet meer op {@code GEPLAND} staat
     */
    public void markeerVerzonden(UUID notifyId, OffsetDateTime op) {
        Objects.requireNonNull(notifyId, "notifyId is verplicht");

        if (status != PogingStatus.GEPLAND) {
            throw new IllegalStateException("Poging " + id + " is al verzonden (status " + status + ")");
        }

        this.notifyId = notifyId;
        this.verzondenOp = Objects.requireNonNull(op, "op is verplicht");
        this.status = PogingStatus.VERZONDEN;
    }

    /** Of een receipt met dit NotifyNL-id over deze poging gaat: het eigen id of een duplicaat. */
    public boolean hoortBij(UUID notifyId) {
        return notifyId.equals(this.notifyId) || duplicaatIds.contains(notifyId);
    }

    /**
     * Legt een tweede NotifyNL-id vast: een dubbele verzending na een herclaim, met dezelfde ontvanger
     * en inhoud. Receipts voor dat id worden verwerkt alsof ze deze poging betreffen.
     */
    public void registreerDuplicaat(UUID notifyId) {
        Objects.requireNonNull(notifyId, "notifyId is verplicht");

        if (this.notifyId == null) {
            throw new IllegalStateException(
                    "Poging " + id + " heeft nog geen NotifyNL-id; een duplicaat kan pas daarna");
        }

        if (!hoortBij(notifyId)) {
            duplicaatIds.add(notifyId);
        }
    }

    /**
     * Sluit de navraag af zonder uitkomst: NotifyNL kent de verzending niet meer. Een later
     * binnengekomen receipt mag de poging nog corrigeren.
     *
     * @throws IllegalStateException als de poging niet op {@code VERZONDEN} staat
     */
    public void markeerOnbekend() {
        if (status != PogingStatus.VERZONDEN) {
            throw new IllegalStateException("Poging " + id + " staat op " + status + " en kan niet onbekend worden");
        }

        this.status = PogingStatus.ONBEKEND;
    }

    /**
     * Legt de uitkomst uit een receipt vast als die nieuwer is dan de laatst vastgelegde. Receipts
     * komen ongeordend binnen; de volgorde komt uit het tijdstip in de receipt zelf, op de klok van
     * NotifyNL. Dezelfde uitkomst nog eens is een herhaling.
     *
     * @return false als de receipt een herhaling of ouder is en dus niets heeft veranderd
     */
    public boolean verwerkReceipt(PogingStatus uitkomst, OffsetDateTime opgetreden) {
        Objects.requireNonNull(uitkomst, "uitkomst is verplicht");
        Objects.requireNonNull(opgetreden, "opgetreden is verplicht");

        if (receiptTijdstip != null && (uitkomst == status || !opgetreden.isAfter(receiptTijdstip))) {
            return false;
        }

        // Een herhaalde bezorging is hierboven al afgevangen; een bezorging na een fout begint een nieuwe
        // vaststellingstermijn.
        if (uitkomst == PogingStatus.BEZORGD) {
            this.bezorgdOp = opgetreden;
        }

        this.status = uitkomst;
        this.receiptTijdstip = opgetreden;

        return true;
    }

    /**
     * Legt de uitkomst uit een receipt zonder eigen tijdstip vast, met het moment van verwerken als
     * tijdstip. Zonder tijdstip van NotifyNL is de volgorde niet te bepalen, dus zo'n receipt gaat
     * nooit vóór een al vastgelegde uitkomst. Het moment van verwerken telt daarna wel als tijdstip
     * voor latere receipts, al staat het op de eigen klok.
     *
     * @return false als er al een uitkomst was
     */
    public boolean verwerkReceiptZonderTijdstip(PogingStatus uitkomst, OffsetDateTime ontvangen) {
        Objects.requireNonNull(uitkomst, "uitkomst is verplicht");
        Objects.requireNonNull(ontvangen, "ontvangen is verplicht");

        if (receiptTijdstip != null) {
            return false;
        }

        if (uitkomst == PogingStatus.BEZORGD) {
            this.bezorgdOp = ontvangen;
        }

        this.status = uitkomst;
        this.receiptTijdstip = ontvangen;

        return true;
    }
}
