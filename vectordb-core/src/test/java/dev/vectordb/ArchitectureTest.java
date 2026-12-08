package dev.vectordb;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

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
          .resideInAnyPackage(
              "dev.vectordb..", "java..", "jdk.incubator.vector..", "org.jspecify.annotations..");

  /**
   * ADR-0010: only the Vector API kernels use the incubator module, and nothing refers to them by
   * type, so the core runs on a JVM without the module.
   */
  @ArchTest
  static final ArchRule onlyPanamaKernelsUseTheIncubatorModule =
      noClasses()
          .that()
          .doNotHaveFullyQualifiedName("dev.vectordb.vectorization.PanamaKernels")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("jdk.incubator.vector..")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("dev.vectordb.vectorization.PanamaKernels");

  /** ADR-0004: the index sees vectors only through scorers, so it does not depend on storage. */
  @ArchTest
  static final ArchRule indexDependsOnlyOnJdk =
      classes()
          .that()
          .resideInAPackage("dev.vectordb.index..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage("dev.vectordb.index..", "java..", "org.jspecify.annotations..");
}
