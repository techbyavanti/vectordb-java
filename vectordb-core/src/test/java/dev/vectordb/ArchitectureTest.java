package dev.vectordb;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Architecture rules from the ADRs, checked on every build. */
@AnalyzeClasses(packages = "dev.vectordb", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  /** ADR-0007: the core uses only the JDK (JSpecify annotations are compile-time only). */
  @ArchTest
  static final ArchRule coreDependsOnlyOnJdk =
      classes()
          .that()
          .resideInAPackage("dev.vectordb..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage("dev.vectordb..", "java..", "org.jspecify.annotations..");
}
