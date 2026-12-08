package dev.vectordb.server;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/** Layer rules of the service (engineering standards 4.4, ADR-0009). */
class ArchitectureTest {

  private static final String[] CORE = {
    "dev.vectordb", "dev.vectordb.storage..", "dev.vectordb.index.."
  };

  private final JavaClasses classes =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("dev.vectordb.server");

  @Test
  void controllersDoNotUseCoreTypes() {
    noClasses()
        .that()
        .resideInAPackage("..server.api..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(CORE)
        .check(classes);
  }

  @Test
  void dtosDependOnNothingInTheService() {
    noClasses()
        .that()
        .resideInAPackage("..server.dto..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "dev.vectordb",
            "dev.vectordb.storage..",
            "dev.vectordb.index..",
            "..server.service..",
            "..server.api..",
            "..server.config..")
        .check(classes);
  }

  @Test
  void servicesDoNotDependOnControllers() {
    noClasses()
        .that()
        .resideInAPackage("..server.service..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..server.api..")
        .check(classes);
  }
}
