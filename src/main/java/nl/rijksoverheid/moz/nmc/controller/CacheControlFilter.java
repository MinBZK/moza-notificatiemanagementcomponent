package nl.rijksoverheid.moz.nmc.controller;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.http.HttpHeaders;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

/**
 * Filter die {@code Cache-Control: no-store} zet op elk antwoord zonder eigen {@code Cache-Control}, zoals de API Design
 * Rules vragen. Een antwoord dat bewaard mag worden, zoals de JWKS, houdt zijn eigen waarde; {@code quarkus.http.header}
 * kan dat niet, want die voegt de header altijd toe.
 */
@ApplicationScoped
public class CacheControlFilter {

    // Quarkus hangt de filter als route op order -PRIORITEIT. Die moet vóór de body-limiet van Quarkus (order -2)
    // liggen, want die beantwoordt de 413 zelf; bij 2 of lager krijgt de 413 geen Cache-Control.
    private static final int PRIORITEIT = 100;

    void registreer(@Observes Filters filters) {
        filters.register(CacheControlFilter::filter, PRIORITEIT);
    }

    private static void filter(RoutingContext context) {
        context.addHeadersEndHandler(v -> {
            if (!context.response().headers().contains(HttpHeaders.CACHE_CONTROL)) {
                context.response().putHeader(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0");
            }
        });
        context.next();
    }
}
