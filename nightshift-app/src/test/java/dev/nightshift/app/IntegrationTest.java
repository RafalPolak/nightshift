package dev.nightshift.app;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.UseMainMethod;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/** Starts the whole application, by its main method, on an empty PostgreSQL that Flyway has migrated. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        useMainMethod = UseMainMethod.ALWAYS,
        properties = {"nightshift.data-directory=" + Scenario.DATA_DIRECTORY, "nightshift.metrics.refresh=1h"})
@AutoConfigureMockMvc
@Import({PostgresContainer.class, ScenarioConfiguration.class})
public @interface IntegrationTest {}
