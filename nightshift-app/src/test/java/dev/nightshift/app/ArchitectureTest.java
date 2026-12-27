package dev.nightshift.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Rules that the compiler cannot check: what may depend on what, and what the application must not use. */
class ArchitectureTest {

    private final JavaClasses classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("dev.nightshift.app");

    @Test
    void domainKnowsNothingButItselfAndTheFramework() {
        noClasses()
                .that()
                .resideInAPackage("..app.domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "..app.config..",
                        "..app.files..",
                        "..app.datagen..",
                        "..app.jobs..",
                        "..app.ops..",
                        "..app.api..")
                .check(classes);
    }

    @Test
    void jobsDoNotKnowWhoStartsThem() {
        noClasses()
                .that()
                .resideInAPackage("..app.jobs..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..app.ops..", "..app.api..")
                .check(classes);
    }

    @Test
    void packagesHaveNoCycles() {
        slices().matching("dev.nightshift.app.(**)").should().beFreeOfCycles().check(classes);
    }

    @Test
    void onlyTheMainClassUsesTheExampleDataGenerator() {
        classes()
                .that()
                .resideInAPackage("..app.datagen..")
                .should()
                .onlyBeAccessed()
                .byClassesThat(DescribedPredicate.describe(
                        "are the generator itself or the main class",
                        type -> type.getPackageName().endsWith(".datagen")
                                || type.isEquivalentTo(NightshiftApplication.class)))
                .check(classes);
    }

    @Test
    void textIsNotFormattedWithTheLocaleOfTheServer() {
        noClasses()
                .should()
                .callMethod(String.class, "format", String.class, Object[].class)
                .orShould()
                .callMethod(String.class, "formatted", Object[].class)
                .orShould()
                .callMethod(String.class, "toLowerCase")
                .orShould()
                .callMethod(String.class, "toUpperCase")
                .check(classes);
    }

    /** Such a stream keeps its database connection until it is closed, which is easily forgotten. */
    @Test
    void resultsAreReadAsListsAndNotAsOpenStreams() {
        noClasses()
                .should()
                .callMethod(JdbcClient.MappedQuerySpec.class, "stream")
                .check(classes);
    }

    @Test
    void generalRules() {
        NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS.check(classes);
        NO_CLASSES_SHOULD_USE_FIELD_INJECTION.check(classes);
    }
}
