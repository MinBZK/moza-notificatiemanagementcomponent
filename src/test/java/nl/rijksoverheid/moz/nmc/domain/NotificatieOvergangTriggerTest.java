package nl.rijksoverheid.moz.nmc.domain;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Toetst de databasetrigger op {@code notificatie} met SQL buiten de applicatie om, zoals een script of
 * een tweede schrijver dat zou doen. De trigger is deferred en gaat dus pas bij de commit af.
 */
@QuarkusTest
class NotificatieOvergangTriggerTest {

    @Inject
    EntityManager entityManager;

    @Inject
    Overgangsfunctie overgangsfunctie;

    @BeforeEach
    void setUp() {
        TestDatabase.leeg();
    }

    @Test
    void nieuweVersieZonderEvent_wordtGeweigerd() {
        UUID id = aangenomenNotificatie();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew()
                        .run(() ->
                                sql("UPDATE notificatie SET versie = 1, status = 'IN_VERZENDING' WHERE id = ?1", id)));

        assertTrue(bevat(fout, "heeft geen event"), fout.toString());
    }

    @Test
    void nieuweVersieMetEvent_wordtGeaccepteerd() {
        UUID id = aangenomenNotificatie();

        assertDoesNotThrow(() -> QuarkusTransaction.requiringNew().run(() -> {
            sql("UPDATE notificatie SET versie = 1, status = 'IN_VERZENDING' WHERE id = ?1", id);
            schrijfEvent(id, 1, NotificatieStatus.AANGENOMEN, NotificatieStatus.IN_VERZENDING);
        }));
    }

    // Feed en webhook lezen het event; een event dat iets anders zegt dan de rij spreekt haar tegen.
    @Test
    void eventMetEenAndereStatusDanDeRij_wordtGeweigerd() {
        UUID id = aangenomenNotificatie();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    sql("UPDATE notificatie SET versie = 1, status = 'IN_VERZENDING' WHERE id = ?1", id);
                    schrijfEvent(id, 1, NotificatieStatus.AANGENOMEN, NotificatieStatus.VERZONDEN);
                }));

        assertTrue(bevat(fout, "heeft een andere status of reden dan de rij"), fout.toString());
    }

    @Test
    void eventMetEenAndereRedenDanDeRij_wordtGeweigerd() {
        UUID id = aangenomenNotificatie();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    sql(
                            "UPDATE notificatie SET versie = 1, status = 'IN_VERZENDING', reden = 'TECHNISCH' WHERE id = ?1",
                            id);
                    schrijfEvent(id, 1, NotificatieStatus.AANGENOMEN, NotificatieStatus.IN_VERZENDING);
                }));

        assertTrue(bevat(fout, "heeft een andere status of reden dan de rij"), fout.toString());
    }

    @Test
    void eventMetDezelfdeRedenAlsDeRij_wordtGeaccepteerd() {
        UUID id = aangenomenNotificatie();

        assertDoesNotThrow(() -> QuarkusTransaction.requiringNew().run(() -> {
            sql("UPDATE notificatie SET versie = 1, status = 'IN_VERZENDING', reden = 'TECHNISCH' WHERE id = ?1", id);
            NotificatieFixtures.voegEventToe(
                    entityManager,
                    id,
                    1,
                    NotificatieStatus.AANGENOMEN,
                    NotificatieStatus.IN_VERZENDING,
                    Reden.TECHNISCH,
                    OffsetDateTime.now(ZoneOffset.UTC));
        }));
    }

    // Elke versie heeft precies een event; een sprong zou een gat in de volgnummers geven.
    @Test
    void versieMeerDanEenOmhoog_wordtGeweigerd() {
        UUID id = aangenomenNotificatie();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    sql("UPDATE notificatie SET versie = 2, status = 'IN_VERZENDING' WHERE id = ?1", id);
                    schrijfEvent(id, 2, NotificatieStatus.AANGENOMEN, NotificatieStatus.IN_VERZENDING);
                }));

        assertTrue(bevat(fout, "niet precies 1 omhoog"), fout.toString());
    }

    @Test
    void statuswijzigingZonderNieuweVersie_wordtGeweigerd() {
        UUID id = aangenomenNotificatie();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew()
                        .run(() -> sql("UPDATE notificatie SET status = 'IN_VERZENDING' WHERE id = ?1", id)));

        assertTrue(bevat(fout, "zonder nieuwe versie"), fout.toString());
    }

    // Het event moet in dezelfde transactie staan; een event met het juiste volgnummer uit een eerdere
    // transactie telt niet.
    @Test
    void eventUitEenEerdereTransactie_teltNiet() {
        UUID id = aangenomenNotificatie();
        QuarkusTransaction.requiringNew()
                .run(() -> schrijfEvent(id, 1, NotificatieStatus.AANGENOMEN, NotificatieStatus.IN_VERZENDING));

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew()
                        .run(() ->
                                sql("UPDATE notificatie SET versie = 1, status = 'IN_VERZENDING' WHERE id = ?1", id)));

        assertTrue(bevat(fout, "heeft geen event"), fout.toString());
    }

    @Test
    void nieuweNotificatieNietOpAangenomen_wordtGeweigerd() {
        UUID id = UUID.randomUUID();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    sql(
                            "INSERT INTO notificatie (id, dv_id, referentie_id, versie, status) "
                                    + "VALUES (?1, '00000000-0000-4000-8000-000000000001', gen_random_uuid(), 0, 'VERZONDEN')",
                            id);
                    schrijfEvent(id, 0, null, NotificatieStatus.VERZONDEN);
                }));

        assertTrue(bevat(fout, "niet op AANGENOMEN"), fout.toString());
    }

    @Test
    void nieuweNotificatieZonderEvent_wordtGeweigerd() {
        UUID id = UUID.randomUUID();

        Throwable fout = assertThrows(
                RuntimeException.class,
                () -> QuarkusTransaction.requiringNew()
                        .run(() -> sql(
                                "INSERT INTO notificatie (id, dv_id, referentie_id, versie, status) "
                                        + "VALUES (?1, '00000000-0000-4000-8000-000000000001', gen_random_uuid(), 0, 'AANGENOMEN')",
                                id)));

        assertTrue(bevat(fout, "heeft geen event"), fout.toString());
    }

    private UUID aangenomenNotificatie() {
        return QuarkusTransaction.requiringNew().call(() -> {
            Notificatie notificatie =
                    new Notificatie(NotificatieFixtures.DV_ID, UUID.randomUUID(), OffsetDateTime.now());
            overgangsfunctie.neemAan(notificatie);

            return notificatie.getId();
        });
    }

    private void sql(String sql, UUID id) {
        entityManager.createNativeQuery(sql).setParameter(1, id).executeUpdate();
    }

    private void schrijfEvent(UUID id, long volgnummer, NotificatieStatus van, NotificatieStatus naar) {
        NotificatieFixtures.voegEventToe(entityManager, id, volgnummer, van, naar, OffsetDateTime.now(ZoneOffset.UTC));
    }

    // De databasefout zit als suppressed exception onder de RollbackException van de commit.
    private static boolean bevat(Throwable fout, String tekst) {
        if (fout == null) {
            return false;
        }

        if (fout.getMessage() != null && fout.getMessage().contains(tekst)) {
            return true;
        }

        for (Throwable onderdrukt : fout.getSuppressed()) {
            if (bevat(onderdrukt, tekst)) {
                return true;
            }
        }

        return fout.getCause() != fout && bevat(fout.getCause(), tekst);
    }
}
