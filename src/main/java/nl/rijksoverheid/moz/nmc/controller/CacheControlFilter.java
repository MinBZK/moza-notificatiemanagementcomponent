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

    // Een filter via Filters draait vóór elke route, dus ook bij de antwoorden die Vert.x zelf maakt (404, 405,
    // 413). De prioriteit bepaalt alleen de volgorde tussen filters.
    static final int PRIORITEIT = 100;

    void registreer(@Observes Filters filters) {
        filters.register(CacheControlFilter::filter, PRIORITEIT);
    }

    static void filter(RoutingContext context) {
        context.addHeadersEndHandler(v -> {
            if (!context.response().headers().contains(HttpHeaders.CACHE_CONTROL)) {
                context.response().putHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            }
        });
        context.next();
    }
}
