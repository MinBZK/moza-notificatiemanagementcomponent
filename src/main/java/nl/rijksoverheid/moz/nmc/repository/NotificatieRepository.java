package nl.rijksoverheid.moz.nmc.repository;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Notificatie_;
import nl.rijksoverheid.moz.nmc.domain.TaakStatus;
import nl.rijksoverheid.moz.nmc.domain.Taak_;
import org.hibernate.query.NativeQuery;
import org.hibernate.type.StandardBasicTypes;

@ApplicationScoped
public class NotificatieRepository implements PanacheRepositoryBase<Notificatie, UUID> {

    // Native vanwege FOR UPDATE SKIP LOCKED in de subselect: een notificatie die een overgang of een
    // andere pod vasthoudt, komt een volgende ronde aan de beurt. Pogingen en taken gaan mee via
    // ON DELETE CASCADE.
    private static final String VERWIJDER_MET_EINDSTATUS_OUDER_DAN_SQL = """
            DELETE FROM notificatie
             WHERE id IN (SELECT id
                            FROM notificatie
                           WHERE eindstatus_op < ?1
                           ORDER BY eindstatus_op
                           FETCH FIRST ?2 ROWS ONLY
                             FOR UPDATE SKIP LOCKED)
            """;

    // Native: een vergrendelde projectie (FOR UPDATE SKIP LOCKED) van alleen de sleutelkolommen, zodat
    // niet de hele rij wordt geladen. Op id, zodat een rij waarvan de oude KEK ontbreekt de ronde niet
    // blokkeert: de volgende batch begint erachter.
    private static final String VERGRENDEL_OUDE_SLEUTELS_SQL = """
            SELECT id, sleutel_gewrapt, kek_versie
              FROM notificatie
             WHERE kek_versie < ?1
               AND sleutel_gewrapt IS NOT NULL
               AND id > ?2
             ORDER BY id
             FETCH FIRST ?3 ROWS ONLY
               FOR UPDATE SKIP LOCKED
            """;

    // Native om dezelfde projectie als het herwrappen. De status staat als tekst in de kolom.
    private static final String SLEUTELS_VAN_VOLGENDE_KEK_VERSIE_SQL = """
            SELECT id, sleutel_gewrapt, kek_versie
              FROM notificatie
             WHERE kek_versie = (SELECT MIN(kek_versie)
                                   FROM notificatie
                                  WHERE kek_versie > ?1
                                    AND sleutel_gewrapt IS NOT NULL
                                    AND status IN (?2))
               AND sleutel_gewrapt IS NOT NULL
               AND status IN (?2)
             ORDER BY id
             FETCH FIRST ?3 ROWS ONLY
            """;

    // Zonder de versie en zonder event: wissen en herwrappen zijn geen overgang. Native, omdat deze
    // kolommen op de entity updatable = false staan.
    private static final String WIS_SLEUTEL_SQL =
            "UPDATE notificatie SET sleutel_gewrapt = NULL, kek_versie = NULL WHERE id = ?1";

    // Twee gelijktijdige aanvragen met dezelfde referentie: de tweede wacht hier tot de eerste gecommit
    // is en vindt dan haar notificatie. De vergrendeling vervalt met de transactie.
    private static final String VERGRENDEL_DV_REF_SQL = "SELECT pg_advisory_xact_lock(hashtextextended(?1, 0))";

    private static final String ZET_SLEUTEL_SQL =
            "UPDATE notificatie SET sleutel_gewrapt = ?2, kek_versie = ?3 WHERE id = ?1";

    /** Leest de notificatie met een rijlock die tot het einde van de transactie blijft staan. */
    public Optional<Notificatie> vergrendel(UUID id) {
        return findByIdOptional(id, LockModeType.PESSIMISTIC_WRITE);
    }

    /** Verhoogt de versie van een vergrendelde notificatie waarvan geen veld verandert. */
    public void verhoogVersie(Notificatie notificatie) {
        getEntityManager().lock(notificatie, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
    }

    /**
     * Verwijdert tot {@code maximum} notificaties die vóór {@code grens} een eindstatus kregen, met hun
     * pogingen en taken.
     *
     * @return het aantal verwijderde notificaties
     */
    public int verwijderMetEindstatusOuderDan(OffsetDateTime grens, int maximum) {
        return getEntityManager()
                .createNativeQuery(VERWIJDER_MET_EINDSTATUS_OUDER_DAN_SQL)
                .setParameter(1, grens)
                .setParameter(2, maximum)
                .executeUpdate();
    }

    /**
     * Vergrendelt tot {@code maximum} notificaties met een sleutel onder een oudere KEK-versie dan
     * {@code huidigeVersie}, met een id na {@code naId}, op volgorde van id.
     */
    @SuppressWarnings("unchecked")
    public List<GewrapteSleutel> vergrendelOudeSleutels(int huidigeVersie, UUID naId, int maximum) {
        List<Object[]> rijen = getEntityManager()
                .createNativeQuery(VERGRENDEL_OUDE_SLEUTELS_SQL)
                .unwrap(NativeQuery.class)
                .addScalar("id", UUID.class)
                .addScalar("sleutel_gewrapt", StandardBasicTypes.BINARY)
                .addScalar("kek_versie", StandardBasicTypes.INTEGER)
                .setParameter(1, huidigeVersie)
                .setParameter(2, naId)
                .setParameter(3, maximum)
                .getResultList();

        return rijen.stream().map(NotificatieRepository::gewrapteSleutel).toList();
    }

    /**
     * Tot {@code maximum} gewrapte sleutels onder de laagste KEK-versie boven {@code kekVersie}, alleen van
     * notificaties met een van de {@code statussen}, op volgorde van id en zonder vergrendeling. Wie de gevonden
     * versie steeds aan de volgende aanroep meegeeft, komt elke KEK-versie in de tabel één keer tegen.
     */
    @SuppressWarnings("unchecked")
    public List<GewrapteSleutel> sleutelsVanVolgendeKekVersie(
            int kekVersie, Collection<NotificatieStatus> statussen, int maximum) {
        List<Object[]> rijen = getEntityManager()
                .createNativeQuery(SLEUTELS_VAN_VOLGENDE_KEK_VERSIE_SQL)
                .unwrap(NativeQuery.class)
                .addScalar("id", UUID.class)
                .addScalar("sleutel_gewrapt", StandardBasicTypes.BINARY)
                .addScalar("kek_versie", StandardBasicTypes.INTEGER)
                .setParameter(1, kekVersie)
                .setParameterList(
                        2, statussen.stream().map(NotificatieStatus::name).toList())
                .setParameter(3, maximum)
                .getResultList();

        return rijen.stream().map(NotificatieRepository::gewrapteSleutel).toList();
    }

    private static GewrapteSleutel gewrapteSleutel(Object[] rij) {
        return new GewrapteSleutel((UUID) rij[0], (byte[]) rij[1], (Integer) rij[2]);
    }

    /**
     * Het id van de notificatie die deze dienstverlener eerder met dezelfde referentie en dezelfde inhoud
     * aanbood. Houdt de referentie tot het einde van de transactie vast, zodat een gelijktijdige aanvraag
     * met dezelfde referentie wacht en daarna de notificatie van deze transactie vindt.
     *
     * @param dvRefHmac   de HMAC over dienstverlener en referentie
     * @param payloadHash de HMAC over de inhoud van de aanvraag
     */
    public Optional<UUID> vergrendelEnZoekOpDvRef(UUID dvId, byte[] dvRefHmac, byte[] payloadHash) {
        getEntityManager()
                .createNativeQuery(VERGRENDEL_DV_REF_SQL)
                .setParameter(1, dvId + ":" + HexFormat.of().formatHex(dvRefHmac))
                .getSingleResult();

        return find(
                        Notificatie_.DV_ID + " = ?1 AND " + Notificatie_.DV_REF_HMAC + " = ?2 AND "
                                + Notificatie_.PAYLOAD_HASH + " = ?3",
                        dvId,
                        dvRefHmac,
                        payloadHash)
                .firstResultOptional()
                .map(Notificatie::getId);
    }

    /** Wist de gewrapte sleutel en de KEK-versie, zonder de versie van de notificatie te verhogen. */
    public void wisSleutel(UUID notificatieId) {
        getEntityManager()
                .createNativeQuery(WIS_SLEUTEL_SQL)
                .setParameter(1, notificatieId)
                .executeUpdate();
    }

    /** Vervangt de gewrapte sleutel, zonder de versie van de notificatie te verhogen. */
    public void zetSleutel(UUID notificatieId, byte[] sleutelGewrapt, int kekVersie) {
        getEntityManager()
                .createNativeQuery(ZET_SLEUTEL_SQL)
                .setParameter(1, notificatieId)
                .setParameter(2, sleutelGewrapt)
                .setParameter(3, kekVersie)
                .executeUpdate();
    }

    /** De notificaties met deze id's; een id zonder rij ontbreekt in het resultaat. */
    public List<Notificatie> metIds(Collection<UUID> ids) {
        return list(Notificatie_.ID + " IN ?1", ids);
    }

    /** Of de notificatie bestaat en door deze dienstverlener is aangeboden. */
    public boolean isVanDienstverlener(UUID id, UUID dvId) {
        return count(Notificatie_.ID + " = ?1 AND " + Notificatie_.DV_ID + " = ?2", id, dvId) > 0;
    }

    /** Het aantal notificaties dat deze dienstverlener sinds {@code vanaf} heeft aangeboden. */
    public long telAangenomenSinds(UUID dvId, OffsetDateTime vanaf) {
        return count(Notificatie_.DV_ID + " = ?1 AND " + Notificatie_.AANGENOMEN_OP + " >= ?2", dvId, vanaf);
    }

    /**
     * Notificaties met een open status waarvoor geen taak open staat: die zijn blijven steken en krijgen
     * van de controletaak de ontbrekende taak. Een mislukte taak houdt de notificatie tegen tot
     * {@code geldig_tot} (zonder {@code geldig_tot} voor altijd); daarna telt hij niet meer mee, zodat de
     * notificatie alsnog een eindstatus krijgt en gewist kan worden. De open statussen gaan als lijst mee en de volgorde is het
     * aannametijdstip, passend bij de partiële index op de open rijen uit V9.
     */
    public List<UUID> zonderTaak(Collection<NotificatieStatus> openStatussen, OffsetDateTime nu, int limiet) {
        return getEntityManager()
                .createQuery(
                        "SELECT n." + Notificatie_.ID + " FROM Notificatie n WHERE " + ZONDER_TAAK + " ORDER BY n."
                                + Notificatie_.AANGENOMEN_OP,
                        UUID.class)
                .setParameter("statussen", openStatussen)
                .setParameter("open", TaakStatus.OPEN)
                .setParameter("nu", nu)
                .setMaxResults(limiet)
                .getResultList();
    }

    /** Of deze notificatie nog altijd een open status heeft zonder taak, volgens dezelfde regel als {@link #zonderTaak}. */
    public boolean isZonderTaak(UUID id, Collection<NotificatieStatus> openStatussen, OffsetDateTime nu) {
        return getEntityManager()
                        .createQuery(
                                "SELECT COUNT(n) FROM Notificatie n WHERE n." + Notificatie_.ID + " = :id AND "
                                        + ZONDER_TAAK,
                                Long.class)
                        .setParameter("id", id)
                        .setParameter("statussen", openStatussen)
                        .setParameter("open", TaakStatus.OPEN)
                        .setParameter("nu", nu)
                        .getSingleResult()
                > 0;
    }

    // De subquery noemt geen soort: een taak van elke soort telt, dus hij leest elke partitie.
    private static final String ZONDER_TAAK = "n." + Notificatie_.STATUS + " IN :statussen "
            + "AND NOT EXISTS (SELECT t." + Taak_.ID + " FROM Taak t WHERE t." + Taak_.NOTIFICATIE_ID
            + " = n." + Notificatie_.ID + " AND (t." + Taak_.STATUS + " = :open OR n." + Notificatie_.GELDIG_TOT
            + " IS NULL OR n." + Notificatie_.GELDIG_TOT + " > :nu))";
}
