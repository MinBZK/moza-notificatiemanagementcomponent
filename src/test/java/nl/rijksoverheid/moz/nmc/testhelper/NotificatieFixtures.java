package nl.rijksoverheid.moz.nmc.testhelper;

import io.quarkus.arc.Arc;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import nl.rijksoverheid.moz.nmc.domain.Event_;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Notificatie_;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Poging_;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import org.hibernate.Session;

/**
 * Schrijft rijen buiten de overgangsfunctie om, voor tests die een toestand willen die de applicatie
 * zelf niet maakt: een willekeurige status met een terug- of vooruitgedateerde registratietijd of
 * {@code eindstatus_op}. Staat op één plek zodat een kolomwijziging niet door meerdere testklassen hoeft.
 * <p>
 * Elke methode verwacht een lopende transactie. De constraint trigger op {@code notificatie} eist een
 * event per versie; de inserts hier zetten hem voor de eigen transactie uit.
 */
public final class NotificatieFixtures {

    /** De dienstverlener uit migratie V8 en {@code nmc.dienstverlener.id} onder {@code %test}. */
    public static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private NotificatieFixtures() {}

    /**
     * Een notificatie in de gegeven status, zonder poging.
     *
     * @param eindstatusOp leeg zonder eindstatus
     */
    public static void voegNotificatieToe(
            EntityManager entityManager, UUID id, NotificatieStatus status, OffsetDateTime eindstatusOp) {
        zetTriggerUit(entityManager);
        entityManager
                .createQuery("INSERT INTO Notificatie (" + Notificatie_.ID + ", " + Notificatie_.DV_ID + ", "
                        + Notificatie_.REFERENTIE_ID + ", " + Notificatie_.VERSIE + ", " + Notificatie_.STATUS + ", "
                        + Notificatie_.EINDSTATUS_OP
                        + ") VALUES (:id, :dvId, :referentieId, 0, :status, :eindstatusOp)")
                .setParameter("id", id)
                .setParameter("dvId", DV_ID)
                .setParameter("referentieId", UUID.randomUUID())
                .setParameter("status", status)
                .setParameter("eindstatusOp", eindstatusOp)
                .executeUpdate();
    }

    /** Een poging bij een bestaande notificatie, met het NotifyNL-id waarop een receipt binnenkomt. */
    public static void voegPogingToe(
            EntityManager entityManager,
            UUID notificatieId,
            int nummer,
            UUID notifyId,
            PogingStatus status,
            OffsetDateTime verzondenOp) {
        entityManager
                .createQuery("INSERT INTO Poging (" + Poging_.ID + ", " + Poging_.NOTIFICATIE_ID + ", "
                        + Poging_.NUMMER + ", " + Poging_.STATUS + ", " + Poging_.NOTIFY_ID + ", "
                        + Poging_.VERZONDEN_OP
                        + ") VALUES (:id, :notificatieId, :nummer, :status, :notifyId, :verzondenOp)")
                .setParameter("id", UUID.randomUUID())
                .setParameter("notificatieId", notificatieId)
                .setParameter("nummer", nummer)
                .setParameter("status", status)
                .setParameter("notifyId", notifyId)
                .setParameter("verzondenOp", verzondenOp)
                .executeUpdate();
    }

    /** Een event met een eigen registratietijd. */
    public static void voegEventToe(
            EntityManager entityManager,
            UUID notificatieId,
            long volgnummer,
            NotificatieStatus van,
            NotificatieStatus naar,
            OffsetDateTime geregistreerd) {
        voegEventToe(entityManager, notificatieId, volgnummer, van, naar, null, geregistreerd);
    }

    public static void voegEventToe(
            EntityManager entityManager,
            UUID notificatieId,
            long volgnummer,
            NotificatieStatus van,
            NotificatieStatus naar,
            Reden reden,
            OffsetDateTime geregistreerd) {
        // Hibernate leidt het type van een lege parameter in een insert niet af; vandaar het type van het attribuut.
        entityManager
                .unwrap(Session.class)
                .createMutationQuery(
                        "INSERT INTO Event (" + Event_.GEREGISTREERD + ", " + Event_.DV_ID + ", "
                                + Event_.NOTIFICATIE_ID + ", " + Event_.REFERENTIE_ID + ", " + Event_.VOLGNUMMER + ", "
                                + Event_.VAN + ", " + Event_.NAAR
                                + ", " + Event_.REDEN
                                + ") VALUES (:geregistreerd, :dvId, :notificatieId, :referentieId, :volgnummer, :van, :naar, :reden)")
                .setParameter("geregistreerd", geregistreerd)
                .setParameter("dvId", DV_ID)
                .setParameter("notificatieId", notificatieId)
                .setParameter("referentieId", UUID.randomUUID())
                .setParameter("volgnummer", volgnummer)
                .setParameter("van", van)
                .setParameter("naar", naar)
                .setParameter("reden", reden, Event_.reden.getType())
                .executeUpdate();
    }

    /** De transactie-id waaronder het event van deze notificatie is geschreven. */
    public static long transactieIdVan(EntityManager entityManager, UUID notificatieId) {
        return entityManager
                .createQuery(
                        "SELECT " + Event_.TRANSACTIE_ID + " FROM Event WHERE " + Event_.NOTIFICATIE_ID
                                + " = :notificatieId",
                        Long.class)
                .setParameter("notificatieId", notificatieId)
                .getSingleResult();
    }

    /** Verwijdert de events onder deze transactie-id, in welke partitie ze ook staan. */
    public static void verwijderEventsOnder(EntityManager entityManager, long transactieId) {
        entityManager
                .createQuery("DELETE FROM Event WHERE " + Event_.TRANSACTIE_ID + " < :transactieId")
                .setParameter("transactieId", transactieId)
                .executeUpdate();
    }

    public static long telEvents(EntityManager entityManager, UUID notificatieId) {
        return entityManager
                .createQuery(
                        "SELECT COUNT(*) FROM Event WHERE " + Event_.NOTIFICATIE_ID + " = :notificatieId", Long.class)
                .setParameter("notificatieId", notificatieId)
                .getSingleResult();
    }

    /** De partitie waarin het event van deze notificatie staat. */
    public static String partitieVan(EntityManager entityManager, UUID notificatieId) {
        // Native: tableoid bestaat alleen in SQL.
        return (String) entityManager
                .createNativeQuery("SELECT tableoid::regclass::text FROM event WHERE notificatie_id = ?1")
                .setParameter(1, notificatieId)
                .getSingleResult();
    }

    /** Laat de lopende transactie een transactie-id uitdelen, zodat de reeks er één opschuift. */
    public static void verbruikTransactieId(EntityManager entityManager) {
        // Native: een PostgreSQL-functie zonder tabel.
        entityManager.createNativeQuery("SELECT pg_current_xact_id()::text").getSingleResult();
    }

    public static void verwijderNotificatie(EntityManager entityManager, UUID id) {
        entityManager
                .createQuery("DELETE FROM Notificatie WHERE " + Notificatie_.ID + " = :id")
                .setParameter("id", id)
                .executeUpdate();
    }

    /** De ids van een notificatie op verzonden, met haar ene poging en het id waaronder NotifyNL haar kent. */
    public record Verzonden(UUID notificatieId, UUID pogingId, UUID notifyId) {}

    /**
     * Brengt via de overgangsfunctie een nieuwe notificatie naar {@code verzonden}, met één poging die
     * NotifyNL onder {@code notifyId} heeft aangenomen. In een eigen transactie; alleen in een
     * {@code @QuarkusTest}.
     */
    public static Verzonden verzondenNotificatie(UUID notifyId, OffsetDateTime verzondenOp) {
        Overgangsfunctie overgangsfunctie =
                Arc.container().instance(Overgangsfunctie.class).get();
        PogingRepository pogingRepository =
                Arc.container().instance(PogingRepository.class).get();

        return QuarkusTransaction.requiringNew().call(() -> {
            Notificatie notificatie = new Notificatie(DV_ID, UUID.randomUUID(), OffsetDateTime.now());
            overgangsfunctie.neemAan(notificatie);
            Poging poging = new Poging(notificatie.getId(), 1);
            pogingRepository.persist(poging);
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.IN_VERZENDING, null);
            poging.markeerVerzonden(notifyId, verzondenOp);
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERZONDEN, null);

            return new Verzonden(notificatie.getId(), poging.getId(), notifyId);
        });
    }

    /** Het aantal transacties op deze database dat op een vergrendeling wacht. */
    public static long telTransactiesWachtendOpLock(EntityManager entityManager) {
        // Binnen één transactie geeft pg_stat_activity steeds het beeld van de eerste raadpleging; zonder
        // dit wissen ziet een poller die in zijn eigen transactie blijft nooit een later wachtende sessie.
        entityManager.createNativeQuery("SELECT pg_stat_clear_snapshot()").getSingleResult();

        return ((Number) entityManager
                        .createNativeQuery("SELECT COUNT(*) FROM pg_stat_activity "
                                + "WHERE datname = current_database() AND wait_event_type = 'Lock'")
                        .getSingleResult())
                .longValue();
    }

    /**
     * Wacht tot een andere transactie aantoonbaar op een vergrendeling staat te wachten. Een test met twee
     * gelijktijdige transacties laat de eerste pas daarna los; anders kunnen ze na elkaar lopen en slaagt de
     * test ook zonder vergrendeling.
     *
     * @throws IllegalStateException als er na tien seconden nog niemand wacht
     */
    public static void wachtTotEenTransactieOpDeLockWacht(EntityManager entityManager) throws InterruptedException {
        long einde = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

        while (telTransactiesWachtendOpLock(entityManager) == 0) {
            if (System.nanoTime() > einde) {
                throw new IllegalStateException("geen tweede transactie is op de rijvergrendeling gaan wachten");
            }

            Thread.sleep(20);
        }
    }

    /** Zet de status rechtstreeks, zonder overgang en zonder versieverhoging; de trigger staat daarvoor uit. */
    public static void zetStatus(EntityManager entityManager, UUID id, NotificatieStatus status) {
        zetTriggerUit(entityManager);
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.STATUS + " = :status WHERE " + Notificatie_.ID
                        + " = :id")
                .setParameter("status", status)
                .setParameter("id", id)
                .executeUpdate();
    }

    /**
     * De notificatierij zoals een {@code SELECT} van een beheerder hem ziet: elke kolom als bytes, bytea zoals
     * opgeslagen en andere typen in hun tekstvorm.
     */
    public static Map<String, byte[]> leesRuweRij(DataSource dataSource, UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT * FROM notificatie WHERE id = ?")) {
            statement.setObject(1, id);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new IllegalStateException("notificatie " + id + " niet gevonden");
                }

                ResultSetMetaData metaData = resultSet.getMetaData();
                Map<String, byte[]> rij = new LinkedHashMap<>();

                for (int i = 1; i <= metaData.getColumnCount(); i++) {
                    Object waarde = resultSet.getObject(i);
                    byte[] bytes = waarde instanceof byte[] b
                            ? b
                            : waarde == null ? null : String.valueOf(waarde).getBytes(StandardCharsets.UTF_8);
                    rij.put(metaData.getColumnName(i), bytes);
                }

                return rij;
            }
        }
    }

    /** Zet het moment van de eindstatus terug, zodat wistermijn of bewaartermijn verstreken is. */
    public static void verzetEindstatusOp(EntityManager entityManager, UUID id, OffsetDateTime tijdstip) {
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.EINDSTATUS_OP + " = :tijdstip WHERE "
                        + Notificatie_.ID + " = :id")
                .setParameter("tijdstip", tijdstip)
                .setParameter("id", id)
                .executeUpdate();
    }

    /** Wist het template-id, zoals bij een notificatie van vóór de takentabel. */
    public static void wisTemplateId(EntityManager entityManager, UUID id) {
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.TEMPLATE_ID + " = NULL WHERE " + Notificatie_.ID
                        + " = :id")
                .setParameter("id", id)
                .executeUpdate();
    }

    /** Wist de regie, zoals bij een notificatie met een template maar zonder volledige verzendgegevens. */
    public static void wisRegie(EntityManager entityManager, UUID id) {
        entityManager
                .createQuery(
                        "UPDATE Notificatie SET " + Notificatie_.REGIE + " = NULL WHERE " + Notificatie_.ID + " = :id")
                .setParameter("id", id)
                .executeUpdate();
    }

    /** Haalt alleen de gewrapte sleutel weg en laat de KEK-versie staan; de applicatie wist altijd beide. */
    public static void wisAlleenSleutel(EntityManager entityManager, UUID id) {
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.SLEUTEL_GEWRAPT + " = NULL WHERE "
                        + Notificatie_.ID + " = :id")
                .setParameter("id", id)
                .executeUpdate();
    }

    /** Vervangt de versleutelde ontvanger door nullen, zodat de sleutel nog opengaat maar de ontvanger niet. */
    public static void beschadigOntvanger(EntityManager entityManager, UUID id) {
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.ONTVANGER_VERSLEUTELD + " = :bytes WHERE "
                        + Notificatie_.ID + " = :id")
                .setParameter("bytes", new byte[40])
                .setParameter("id", id)
                .executeUpdate();
    }

    public static void zetKekVersie(EntityManager entityManager, UUID id, int kekVersie) {
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.KEK_VERSIE + " = :kekVersie WHERE "
                        + Notificatie_.ID + " = :id")
                .setParameter("kekVersie", kekVersie)
                .setParameter("id", id)
                .executeUpdate();
    }

    /** Zet geldig_tot terug, zodat er geen poging meer gestart mag worden. */
    public static void verzetGeldigTot(EntityManager entityManager, UUID id, OffsetDateTime tijdstip) {
        entityManager
                .createQuery("UPDATE Notificatie SET " + Notificatie_.GELDIG_TOT + " = :tijdstip WHERE "
                        + Notificatie_.ID + " = :id")
                .setParameter("tijdstip", tijdstip)
                .setParameter("id", id)
                .executeUpdate();
    }

    /** De pogingen van een notificatie, op nummer. */
    public static List<Poging> pogingen(EntityManager entityManager, UUID notificatieId) {
        return entityManager
                .createQuery(
                        "FROM Poging WHERE " + Poging_.NOTIFICATIE_ID + " = :notificatieId ORDER BY " + Poging_.NUMMER,
                        Poging.class)
                .setParameter("notificatieId", notificatieId)
                .getResultList();
    }

    public static long telPogingen(EntityManager entityManager, UUID notificatieId) {
        return entityManager
                .createQuery(
                        "SELECT COUNT(*) FROM Poging WHERE " + Poging_.NOTIFICATIE_ID + " = :notificatieId", Long.class)
                .setParameter("notificatieId", notificatieId)
                .getSingleResult();
    }

    /**
     * Plant in één statement {@code aantalRijen} notificaties in dezelfde status, met per notificatie
     * {@code aantalPogingen} pogingen, voor tests die meer rijen nodig hebben dan een batch groot is.
     * {@code generate_series} levert de rijen en het id wordt uit het rijnummer afgeleid, zodat de
     * pogingen naar hetzelfde id verwijzen.
     */
    public static void plantNotificaties(
            EntityManager entityManager,
            int aantalRijen,
            OffsetDateTime eindstatusOp,
            NotificatieStatus status,
            int aantalPogingen) {
        String idExpressie = "('00000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid";
        QuarkusTransaction.requiringNew().run(() -> {
            zetTriggerUit(entityManager);
            entityManager
                    .createNativeQuery(
                            "INSERT INTO notificatie (id, dv_id, referentie_id, versie, status, eindstatus_op) "
                                    + "SELECT " + idExpressie
                                    + ", ?4, gen_random_uuid(), 0, ?3, ?1 FROM generate_series(1, ?2) AS g")
                    .setParameter(1, eindstatusOp)
                    .setParameter(4, DV_ID)
                    .setParameter(2, aantalRijen)
                    .setParameter(3, status.name())
                    .executeUpdate();

            for (int nummer = 1; nummer <= aantalPogingen; nummer++) {
                entityManager
                        .createNativeQuery(
                                "INSERT INTO poging (id, notificatie_id, nummer, status, notify_id, verzonden_op) "
                                        + "SELECT gen_random_uuid(), " + idExpressie
                                        + ", ?3, ?4, gen_random_uuid(), ?1 "
                                        + "FROM generate_series(1, ?2) AS g")
                        .setParameter(1, eindstatusOp)
                        .setParameter(2, aantalRijen)
                        .setParameter(3, nummer)
                        .setParameter(4, PogingStatus.VERZONDEN.name())
                        .executeUpdate();
            }
        });
    }

    // Alleen voor de lopende transactie; een insert met een andere status dan AANGENOMEN en zonder
    // event komt anders niet door de constraint trigger.
    private static void zetTriggerUit(EntityManager entityManager) {
        entityManager
                .createNativeQuery("SET LOCAL session_replication_role = replica")
                .executeUpdate();
    }
}
