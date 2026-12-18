package dev.manish.dishpatch.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Applies the module and coding rules to the production code. */
class ModuleArchitectureTest {

  private static final String ROOT = "dev.manish.dishpatch";

  private static JavaClasses productionClasses;

  @BeforeAll
  static void importProductionClasses() {
    productionClasses =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages(ROOT);
  }

  static Stream<ArchRule> rules() {
    return Stream.concat(
        ArchitectureRules.moduleRules(ROOT).stream(), ArchitectureRules.codingRules().stream());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rules")
  void productionCode_eachRule_passes(ArchRule rule) {
    rule.check(productionClasses);
  }
}
