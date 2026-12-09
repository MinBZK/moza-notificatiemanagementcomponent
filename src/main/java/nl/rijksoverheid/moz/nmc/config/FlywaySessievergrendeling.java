package nl.rijksoverheid.moz.nmc.config;

import io.quarkus.flyway.FlywayConfigurationCustomizer;
import jakarta.inject.Singleton;
import java.util.Map;
import org.flywaydb.core.api.configuration.FluentConfiguration;

/**
 * Laat Flyway zijn vergrendeling op de sessie nemen in plaats van in een transactie. Een migratie met
 * {@code CREATE INDEX CONCURRENTLY} wacht tot elke andere transactie klaar is, dus ook op die van Flyway
 * zelf, en komt met een vergrendeling in een transactie nooit verder.
 */
@Singleton
public class FlywaySessievergrendeling implements FlywayConfigurationCustomizer {

    /** De Flyway-instelling die de vergrendeling van een transactie naar de sessie verplaatst. */
    public static final String INSTELLING = "flyway.postgresql.transactional.lock";

    @Override
    public void customize(FluentConfiguration configuration) {
        // Als property en niet via de klasse van het PostgreSQL-dialect: dat staat niet op het compile-classpath.
        configuration.configuration(Map.of(INSTELLING, "false"));
    }
}
