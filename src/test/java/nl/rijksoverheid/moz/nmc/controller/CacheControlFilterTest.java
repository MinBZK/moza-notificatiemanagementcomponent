package nl.rijksoverheid.moz.nmc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@Tag("unit")
class CacheControlFilterTest {

    private final MultiMap headers = MultiMap.caseInsensitiveMultiMap();
    private final RoutingContext context = mock(RoutingContext.class);

    @Test
    void filter_antwoordZonderCacheControl_zetNoStore() {
        filterEnSchrijfHeaders();

        assertEquals(List.of("no-store"), headers.getAll("Cache-Control"));
    }

    @Test
    void filter_antwoordMetEigenCacheControl_laatDieStaan() {
        headers.add("cache-control", "public, max-age=3600");

        filterEnSchrijfHeaders();

        assertEquals(List.of("public, max-age=3600"), headers.getAll("Cache-Control"));
    }

    @Test
    void registreer_meldtDeFilterAanBijQuarkus() {
        Filters filters = mock(Filters.class);

        new CacheControlFilter().registreer(filters);

        verify(filters).register(any(), eq(CacheControlFilter.PRIORITEIT));
    }

    @Test
    void filter_geeftHetVerzoekDoor() {
        filterEnSchrijfHeaders();

        verify(context).next();
    }

    // Roept de filter aan en daarna de handler die Vert.x vlak voor het schrijven van de headers aanroept.
    @SuppressWarnings("unchecked")
    private void filterEnSchrijfHeaders() {
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.response()).thenReturn(response);
        when(response.headers()).thenReturn(headers);
        when(response.putHeader(any(CharSequence.class), any(CharSequence.class)))
                .thenAnswer(aanroep -> {
                    headers.set(aanroep.<CharSequence>getArgument(0), aanroep.<CharSequence>getArgument(1));

                    return response;
                });
        ArgumentCaptor<Handler<Void>> headersEnd = ArgumentCaptor.forClass(Handler.class);

        CacheControlFilter.filter(context);

        verify(context).addHeadersEndHandler(headersEnd.capture());
        headersEnd.getValue().handle(null);
    }
}
