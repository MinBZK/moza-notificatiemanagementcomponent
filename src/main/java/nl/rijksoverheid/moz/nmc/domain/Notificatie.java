package nl.rijksoverheid.moz.nmc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

@Entity
public class Notificatie {

    // Toegekend bij het aanmaken en niet bij de persist: de versleutelde velden zijn aan deze id
    // gebonden en worden vóór de eerste opslag gezet.
    @Id
    private UUID id;

    // Loopt per overgang op en is het volgnummer van het bijbehorende event; een
    // databasetrigger weigert een nieuwe versie zonder event.
    @Version
    private long versie;

    // De dienstverlener namens wie de notificatie is aangenomen; elke lezing blijft binnen die grens.
    @Column(name = "dv_id", nullable = false, updatable = false)
    private UUID dvId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private NotificatieStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private Reden reden;

    // Tijdstip van de laatste overgang naar een eindstatus, op de eigen klok; leeg zolang de
    // notificatie geen eindstatus heeft. Wistermijn en bewaartermijn lopen vanaf hier.
    @Column(name = "eindstatus_op")
    private OffsetDateTime eindstatusOp;

    // Het quotum per dienstverlener telt op dit tijdstip.
    @Column(name = "aangenomen_op", nullable = false, updatable = false)
    private OffsetDateTime aangenomenOp;

    // Niet updatable: wissen en herwrappen wijzigen deze kolommen met native SQL zonder de versie op
    // te hogen, en een overgang mag ze daarna niet met een eerder gelezen waarde terugschrijven.
    @Column(name = "ontvanger_versleuteld", updatable = false)
    private byte[] ontvangerVersleuteld;

    @Column(name = "personalisation_versleuteld", updatable = false)
    private byte[] personalisationVersleuteld;

    @Column(name = "sleutel_gewrapt", updatable = false)
    private byte[] sleutelGewrapt;

    @Column(name = "kek_versie", updatable = false)
    private Integer kekVersie;

    // De referentie waaronder de dienstverlener de notificatie kent; per dienstverlener uniek. Leeg op een
    // notificatie van vóór de invoering.
    @Column(name = "referentie_id", updatable = false)
    private UUID referentieId;

    @Column(name = "template_id", length = 64)
    private String templateId;

    @Column(length = 16)
    private String regie;

    @Column(name = "dienstverlener_naam")
    private String dienstverlenerNaam;

    @Column
    private String dienst;

    // De enum-naam van het berichttype, voor het verzendbeleid.
    @Column(name = "bericht_type", length = 64)
    private String berichtType;

    // Na dit tijdstip wordt geen verzending of herverzending meer gestart; leeg betekent geen grens.
    @Column(name = "geldig_tot")
    private OffsetDateTime geldigTot;

    protected Notificatie() {
        // Voor JPA
    }

    /** Een nieuwe notificatie, nog zonder status; {@code Overgangsfunctie#neemAan} slaat hem op. */
    public Notificatie(UUID dvId, OffsetDateTime aangenomenOp) {
        this.id = UUID.randomUUID();
        this.dvId = Objects.requireNonNull(dvId, "dvId is verplicht");
        this.aangenomenOp = aangenomenOp.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    public OffsetDateTime getAangenomenOp() {
        return aangenomenOp;
    }

    public UUID getId() {
        return id;
    }

    public UUID getDvId() {
        return dvId;
    }

    public long getVersie() {
        return versie;
    }

    public NotificatieStatus getStatus() {
        return status;
    }

    public Reden getReden() {
        return reden;
    }

    /** Wanneer de notificatie haar eindstatus kreeg; leeg zolang ze er geen heeft. */
    public OffsetDateTime getEindstatusOp() {
        return eindstatusOp;
    }

    /**
     * Zet status en reden. Alleen voor Overgangsfunctie, die de rij vergrendelt, de overgang toetst en
     * het event schrijft.
     */
    public void pasOvergangToe(NotificatieStatus status, Reden reden, OffsetDateTime nu) {
        this.status = Objects.requireNonNull(status, "status is verplicht");
        this.reden = reden;
        this.eindstatusOp =
                status.isEindstatus() ? nu.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS) : null;
    }

    public void bewaarVersleuteldeGegevens(VersleuteldeGegevens gegevens) {
        Objects.requireNonNull(gegevens, "gegevens is verplicht");
        this.ontvangerVersleuteld = gegevens.ontvangerVersleuteld();
        this.personalisationVersleuteld = gegevens.personalisationVersleuteld();
        this.sleutelGewrapt = gegevens.sleutelGewrapt();
        this.kekVersie = gegevens.kekVersie();
    }

    /**
     * Legt vast hoe de notificatie verstuurd wordt. Alleen bij de aanname, vóór de eerste opslag.
     *
     * @param templateId     het id van het NotifyNL-template
     * @param regie          {@code CENTRAAL} of {@code DECENTRAAL}
     * @param dienstverlener de naam voor de Profielservice-lookup; leeg bij decentrale regie
     * @param dienst         de naam van de dienst voor de scope van de voorkeur; mag leeg zijn
     */
    public void bewaarVerzendgegevens(String templateId, String regie, String dienstverlener, String dienst) {
        this.templateId = Objects.requireNonNull(templateId, "templateId is verplicht");
        this.regie = Objects.requireNonNull(regie, "regie is verplicht");
        this.dienstverlenerNaam = dienstverlener;
        this.dienst = dienst;
    }

    /** Legt de referentie van de dienstverlener vast. Alleen bij de aanname, vóór de eerste opslag. */
    public void bewaarReferentieId(UUID referentieId) {
        this.referentieId = Objects.requireNonNull(referentieId, "referentieId is verplicht");
    }

    public UUID getReferentieId() {
        return referentieId;
    }

    public String getTemplateId() {
        return templateId;
    }

    public String getRegie() {
        return regie;
    }

    public String getDienstverlenerNaam() {
        return dienstverlenerNaam;
    }

    public String getDienst() {
        return dienst;
    }

    /** Legt het verzendbeleid vast. Alleen bij de aanname, vóór de eerste opslag. */
    public void bewaarVerzendbeleid(String berichtType, OffsetDateTime geldigTot) {
        this.berichtType = Objects.requireNonNull(berichtType, "berichtType is verplicht");
        this.geldigTot = Objects.requireNonNull(geldigTot, "geldigTot is verplicht");
    }

    public String getBerichtType() {
        return berichtType;
    }

    public OffsetDateTime getGeldigTot() {
        return geldigTot;
    }

    /** Of op {@code nu} geen poging meer gestart mag worden. */
    public boolean isVerlopen(OffsetDateTime nu) {
        return geldigTot != null && !nu.isBefore(geldigTot);
    }

    /** Of de sleutel gewist is; ontvanger en personalisation zijn dan niet meer te ontsleutelen. */
    public boolean isSleutelGewist() {
        return sleutelGewrapt == null;
    }

    public VersleuteldeGegevens getVersleuteldeGegevens() {
        return new VersleuteldeGegevens(ontvangerVersleuteld, personalisationVersleuteld, sleutelGewrapt, kekVersie);
    }
}
