package dev.nightshift.framework;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Rules that the compiler cannot check: what may depend on what, and what the framework must not use. */
class ArchitectureTest {

    private final JavaClasses classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("dev.nightshift.framework");

    @Test
    void frameworkDoesNotKnowTheApplication() {
        noClasses()
                .should()
                .dependOnClassesThat()
                .resideInAPackage("dev.nightshift.app..")
                .check(classes);
    }

    @Test
    void buildingBlocksDoNotDependOnTheBlueprintsThatCombineThem() {
        noClasses()
                .that()
                .resideOutsideOfPackage("..blueprint..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("..blueprint..")
                .check(classes);
    }

    @Test
    void packagesHaveNoCycles() {
        slices().matching("dev.nightshift.framework.(*)..")
                .should()
                .beFreeOfCycles()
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

    @Test
    void generalRules() {
        NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS.check(classes);
        NO_CLASSES_SHOULD_USE_FIELD_INJECTION.check(classes);
    }
}
