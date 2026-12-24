package nl.rijksoverheid.moz.nmc.config;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import io.quarkus.arc.ClientProxy;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.ProcessingHandler;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Het uitpakken van de proxy maakt de {@link ProcessingHandler} aan; faalt dat, dan moet de fout de constructor uit,
 * zodat de applicatie niet start. Vangt de constructor de fout op, dan start ze met een logboek dat niet werkt.
 */
@Tag("unit")
class LogboekOpstartUnitTest {

    @Test
    void constructor_proxyVanDeHandler_wordtUitgepakt() {
        ProcessingHandler proxy = proxy();

        new LogboekOpstart(proxy);

        verify((ClientProxy) proxy).arc_contextualInstance();
    }

    @Test
    void constructor_aanmakenVanDeHandlerFaalt_laatDeFoutDoor() {
        ProcessingHandler proxy = proxy();
        var fout = new IllegalStateException("logboek niet bereikbaar");
        when(((ClientProxy) proxy).arc_contextualInstance()).thenThrow(fout);

        var gegooid = assertThrows(IllegalStateException.class, () -> new LogboekOpstart(proxy));

        assertSame(fout, gegooid);
    }

    private static ProcessingHandler proxy() {
        return mock(ProcessingHandler.class, withSettings().extraInterfaces(ClientProxy.class));
    }
}
