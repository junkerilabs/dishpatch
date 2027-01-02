package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Proves each architecture rule accepts a legal layout and rejects its violation. */
class ArchitectureRulesTest {

  private static final String FIXTURES = "dev.manish.architecturefixtures";

  @Test
  void moduleRules_legalLayout_allPass() {
    String root = FIXTURES + ".valid";
    JavaClasses classes = importScenario("valid");

    assertThat(classes).isNotEmpty();
    for (ArchRule rule : ArchitectureRules.moduleRules(root)) {
      assertThat(rule.evaluate(classes).hasViolation()).as(rule.getDescription()).isFalse();
    }
    for (ArchRule rule : ArchitectureRules.codingRules()) {
      assertThat(rule.evaluate(classes).hasViolation()).as(rule.getDescription()).isFalse();
    }
  }

  static Stream<Arguments> violations() {
    return Stream.of(
        violation("internalaccess", ArchitectureRules::modulesUseOnlyPublicPackagesOfOtherModules),
        violation("forbidden", ArchitectureRules::moduleDependenciesFollowTheApprovedMap),
        violation("cycle", ArchitectureRules::modulesAreFreeOfCycles),
        violation("cycle", ArchitectureRules::moduleDependenciesFollowTheApprovedMap),
        violation("unknown", ArchitectureRules::topLevelPackagesAreApprovedModules),
        violation("base", ArchitectureRules::basePackageHoldsOnlyTheApplicationClass),
        violation("layering", ArchitectureRules::layersInsideModulesPointInward),
        violation("leak", ArchitectureRules::publicPackageDoesNotExposeModuleInternals),
        violation("controller", ArchitectureRules::controllersLiveInTheApiLayer),
        violation("repository", ArchitectureRules::repositoriesLiveInTheInfrastructureLayer),
        violation("unboundedcrud", ArchitectureRules::repositoryQueriesAreBounded),
        violation("unboundedquery", ArchitectureRules::repositoryQueriesAreBounded),
        violation("unboundedfilter", ArchitectureRules::repositoryQueriesAreBounded),
        violation("unboundedstore", ArchitectureRules::repositoryQueriesAreBounded),
        violation("transaction", ArchitectureRules::transactionsStartInTheApplicationLayer),
        violation("untenanted", ArchitectureRules::entitiesAreTenantOwnedOrGlobal),
        violation("rawsql", ArchitectureRules::rawSqlGoesThroughTenantJdbc),
        violation("nativeentitymanager", ArchitectureRules::rawSqlGoesThroughTenantJdbc),
        violation("datasource", ArchitectureRules::rawSqlGoesThroughTenantJdbc),
        violation("namednative", ArchitectureRules::rawSqlGoesThroughTenantJdbc),
        violation("nativequery", ArchitectureRules::nativeQueriesGoThroughTenantJdbc),
        violation("nativeannotation", ArchitectureRules::nativeQueriesGoThroughTenantJdbc),
        violation("acrosstenants", ArchitectureRules::sqlAcrossTenantsIsOnTheList));
  }

  @ParameterizedTest(name = "{0} breaks the rule")
  @MethodSource("violations")
  void moduleRules_violatingScenario_failsItsRule(
      String scenario, Function<String, ArchRule> rule) {
    JavaClasses classes = importScenario(scenario);

    assertThat(classes).isNotEmpty();
    assertThat(rule.apply(FIXTURES + "." + scenario).evaluate(classes).hasViolation()).isTrue();
  }

  @Test
  void codingRules_fieldInjection_fails() {
    JavaClasses classes = importScenario("coding");

    boolean anyViolation =
        ArchitectureRules.codingRules().stream()
            .anyMatch(rule -> rule.evaluate(classes).hasViolation());

    assertThat(anyViolation).isTrue();
  }

  @Test
  void moduleOf_packageBelowRoot_returnsFirstSegment() {
    assertThat(ArchitectureRules.moduleOf("a.b", "a.b.menu.domain")).contains("menu");
    assertThat(ArchitectureRules.moduleOf("a.b", "a.b.menu")).contains("menu");
  }

  @Test
  void moduleOf_rootOrOutsidePackage_returnsEmpty() {
    assertThat(ArchitectureRules.moduleOf("a.b", "a.b")).isEmpty();
    assertThat(ArchitectureRules.moduleOf("a.b", "java.lang")).isEmpty();
  }

  private static Arguments violation(String scenario, Function<String, ArchRule> rule) {
    return Arguments.of(scenario, rule);
  }

  @Test
  void settingsDoNotUseValueInjection_valueAnnotation_fails() {
    JavaClasses classes = importScenario("valueinjection");

    assertThat(classes).isNotEmpty();
    assertThat(ArchitectureRules.settingsDoNotUseValueInjection().evaluate(classes).hasViolation())
        .isTrue();
  }

  @Test
  void settingsClassesAreValidated_unvalidatedProperties_fails() {
    JavaClasses classes = importScenario("unvalidatedsettings");

    assertThat(classes).isNotEmpty();
    assertThat(ArchitectureRules.settingsClassesAreValidated().evaluate(classes).hasViolation())
        .isTrue();
  }

  @Test
  void controllersAreNotValidatedProxies_validatedController_fails() {
    JavaClasses classes = importScenario("validatedcontroller");

    assertThat(classes).isNotEmpty();
    assertThat(
            ArchitectureRules.controllersAreNotValidatedProxies().evaluate(classes).hasViolation())
        .isTrue();
  }

  @Test
  void accessTokensNameTheTokenVersion_versionlessToken_fails() {
    JavaClasses classes = importScenario("versionlesstoken");

    assertThat(classes).isNotEmpty();
    assertThat(ArchitectureRules.accessTokensNameTheTokenVersion().evaluate(classes).hasViolation())
        .isTrue();
  }

  private static JavaClasses importScenario(String scenario) {
    return new ClassFileImporter().importPackages(FIXTURES + "." + scenario);
  }
}
