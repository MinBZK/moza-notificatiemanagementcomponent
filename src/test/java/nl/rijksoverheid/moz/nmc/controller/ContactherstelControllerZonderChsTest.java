package nl.rijksoverheid.moz.nmc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.quarkiverse.httpproblem.HttpProblem;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.Berichtsoort;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelStartRequest;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.NietBezorgdeNotificatieStatus;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.service.contactherstel.ContactherstelNietBeschikbaarException;
import nl.rijksoverheid.moz.nmc.service.contactherstel.ContactherstelService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Het starten zonder ingestelde CHS, zonder Quarkus. {@link ContactherstelZonderChsOpstartTest} toetst
 * hetzelfde tegen een applicatie die zonder CHS is gestart.
 */
@Tag("unit")
class ContactherstelControllerZonderChsTest {

    @Test
    void contactherstelStarten_zonderChs_geeft501() {
        ContactherstelStartRequest aanvraag = new ContactherstelStartRequest()
                .identificatieType(IdentificatieType.KVK)
                .identificatieNummer("12345678")
                .emailAdres("ontvanger@example.nl")
                .notificatieId(UUID.randomUUID())
                .berichtsoort(Berichtsoort.KENNISGEVING)
                .notificatieStatus(NietBezorgdeNotificatieStatus.NIET_BEZORGBAAR);
        ContactherstelService service = mock(ContactherstelService.class);
        when(service.start(aanvraag)).thenThrow(new ContactherstelNietBeschikbaarException());
        ContactherstelController controller = new ContactherstelController(
                mock(LogboekContext.class), mock(HashHelper.class), mock(DvProvider.class), service);

        HttpProblem probleem = assertThrows(HttpProblem.class, () -> controller.contactherstelStarten(aanvraag));

        assertEquals(501, probleem.getStatusCode());
        assertEquals("Contactherstel starten is nog niet geïmplementeerd", probleem.getDetail());
    }
}
