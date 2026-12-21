package nl.rijksoverheid.moz.nmc.service.verzending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijIdentificatie;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceAdapter;
import nl.rijksoverheid.moz.nmc.controller.IdentificatieType;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.sleutel.SleutelGewistException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

// Zonder Quarkus: Sleutelbeheer en de Profielservice-adapter zijn gemockt.
@Tag("unit")
class AdresbepalingTest {

    private static final UUID NOTIFICATIE_ID = UUID.randomUUID();
    private static final String EMAIL = "ontvanger@example.nl";

    private final Sleutelbeheer sleutelbeheer = mock(Sleutelbeheer.class);
    private final ProfielServiceAdapter profielServiceAdapter = mock(ProfielServiceAdapter.class);
    private final Adresbepaling adresbepaling = new Adresbepaling(sleutelbeheer, profielServiceAdapter);

    @Test
    void ontsleutel_geeftOntvangerEnPersonalisationVanDeRij() {
        Notificatie notificatie = notificatie();
        VersleuteldeGegevens gegevens = notificatie.getVersleuteldeGegevens();
        Ontvanger ontvanger = Ontvanger.email(EMAIL);
        Map<String, String> personalisation = Map.of("naam", "Test");
        when(sleutelbeheer.ontsleutelOntvanger(NOTIFICATIE_ID, gegevens)).thenReturn(ontvanger);
        when(sleutelbeheer.ontsleutelPersonalisation(NOTIFICATIE_ID, gegevens)).thenReturn(personalisation);

        assertEquals(new Adresbepaling.Gegevens(ontvanger, personalisation), adresbepaling.ontsleutel(notificatie));
    }

    @Test
    void ontsleutel_sleutelGewist_gooitDeExceptionDoor() {
        Notificatie notificatie = notificatie();
        SleutelGewistException gewist = new SleutelGewistException("gewist");
        when(sleutelbeheer.ontsleutelOntvanger(NOTIFICATIE_ID, notificatie.getVersleuteldeGegevens()))
                .thenThrow(gewist);

        assertSame(gewist, assertThrows(SleutelGewistException.class, () -> adresbepaling.ontsleutel(notificatie)));
    }

    @Test
    void emailAdres_decentraal_geeftHetAdresVanDeAanroeperZonderProfielservice() {
        assertEquals(EMAIL, adresbepaling.emailAdres(verzending(Regie.DECENTRAAL, Ontvanger.email(EMAIL))));
        verifyNoInteractions(profielServiceAdapter);
    }

    @ParameterizedTest
    @EnumSource(
            value = Ontvanger.Soort.class,
            names = {"BSN", "KVK", "RSIN"})
    void emailAdres_centraal_zoektHetAdresOpBijDeProfielservice(Ontvanger.Soort soort) {
        PartijIdentificatie verwacht = new PartijIdentificatie(
                IdentificatieType.valueOf(soort.name()), "123456782", "Dienstverlener", "dienst");
        when(profielServiceAdapter.zoekEmailAdres(verwacht)).thenReturn(EMAIL);

        assertEquals(EMAIL, adresbepaling.emailAdres(verzending(Regie.CENTRAAL, new Ontvanger(soort, "123456782"))));
    }

    @Test
    void emailAdres_partijOnbekend_gooitDeExceptionDoor() {
        PartijNietGevondenException onbekend = new PartijNietGevondenException("onbekend");
        when(profielServiceAdapter.zoekEmailAdres(
                        new PartijIdentificatie(IdentificatieType.BSN, "123456782", "Dienstverlener", "dienst")))
                .thenThrow(onbekend);

        Verzending verzending = verzending(Regie.CENTRAAL, new Ontvanger(Ontvanger.Soort.BSN, "123456782"));
        assertSame(
                onbekend, assertThrows(PartijNietGevondenException.class, () -> adresbepaling.emailAdres(verzending)));
    }

    private static Notificatie notificatie() {
        Notificatie notificatie = mock(Notificatie.class);
        when(notificatie.getId()).thenReturn(NOTIFICATIE_ID);
        when(notificatie.getVersleuteldeGegevens()).thenReturn(mock(VersleuteldeGegevens.class));

        return notificatie;
    }

    private static Verzending verzending(Regie regie, Ontvanger ontvanger) {
        return new Verzending(
                NOTIFICATIE_ID,
                UUID.randomUUID(),
                UUID.randomUUID(),
                false,
                false,
                ontvanger,
                regie,
                "Dienstverlener",
                "dienst",
                "template",
                Map.of(),
                "trace");
    }
}
