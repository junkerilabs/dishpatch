package dev.manish.dishpatch.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.GeneralCodingRules;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

/**
 * Architecture rules for the modular monolith, parameterized by the root package so the same rules
 * run on the production code and on the fixtures that prove each rule catches its violation.
 *
 * <p>Module rules allow an empty result: a rule about, say, controllers has nothing to check until
 * the first controller exists, and the fixture tests show the rule fails when it should.
 */
final class ArchitectureRules {

  private ArchitectureRules() {}

  /** Every module rule for the given root package. */
  static List<ArchRule> moduleRules(String root) {
    return List.of(
        topLevelPackagesAreApprovedModules(root),
        basePackageHoldsOnlyTheApplicationClass(root),
        modulesUseOnlyPublicPackagesOfOtherModules(root),
        moduleDependenciesFollowTheApprovedMap(root),
        modulesAreFreeOfCycles(root),
        layersInsideModulesPointInward(root),
        publicPackageDoesNotExposeModuleInternals(root),
        controllersLiveInTheApiLayer(root),
        repositoriesLiveInTheInfrastructureLayer(root),
        transactionsStartInTheApplicationLayer(root));
  }

  /** General coding rules that apply to every class. */
  static List<ArchRule> codingRules() {
    return List.of(
        GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION,
        GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING,
        GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS,
        GeneralCodingRules.NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS,
        settingsDoNotUseValueInjection(),
        settingsClassesAreValidated());
  }

  /** Settings arrive through typed, validated properties classes, never one value at a time. */
  static ArchRule settingsDoNotUseValueInjection() {
    return noClasses()
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName(Value.class.getName())
        .because("settings belong in a validated @ConfigurationProperties record (CONTRIBUTING)");
  }

  /** A settings class that is not validated lets a bad value start the application. */
  static ArchRule settingsClassesAreValidated() {
    return classes()
        .that()
        .areAnnotatedWith(ConfigurationProperties.class)
        .should()
        .beAnnotatedWith(Validated.class)
        .allowEmptyShould(true)
        .because("a missing or malformed setting must stop the application at startup");
  }

  static ArchRule topLevelPackagesAreApprovedModules(String root) {
    return classes()
        .that()
        .resideInAPackage(root + ".*..")
        .should(
            new ArchCondition<JavaClass>("belong to an approved module") {
              @Override
              public void check(JavaClass item, ConditionEvents events) {
                String module = moduleOf(root, item.getPackageName()).orElseThrow();
                if (!Modules.isModule(module)) {
                  events.add(
                      SimpleConditionEvent.violated(
                          item,
                          item.getName()
                              + " is in package '"
                              + module
                              + "', which is not a module"));
                }
              }
            })
        .allowEmptyShould(true)
        .because("new top-level packages need an ADR update");
  }

  static ArchRule basePackageHoldsOnlyTheApplicationClass(String root) {
    return classes()
        .that()
        .resideInAPackage(root)
        .should()
        .beAnnotatedWith(SpringBootApplication.class)
        .allowEmptyShould(true)
        .because("everything else belongs to a module");
  }

  static ArchRule modulesUseOnlyPublicPackagesOfOtherModules(String root) {
    return classes()
        .that()
        .resideInAPackage(root + ".*..")
        .should(
            dependencyCondition(
                root,
                "use only the public package of other modules",
                (source, target, targetPackage) ->
                    source.equals(target)
                        || Modules.SHARED.equals(target)
                        || targetPackage.equals(root + "." + target)))
        .allowEmptyShould(true)
        .because("a module's sub-packages are internal to it");
  }

  static ArchRule moduleDependenciesFollowTheApprovedMap(String root) {
    return classes()
        .that()
        .resideInAPackage(root + ".*..")
        .should(
            dependencyCondition(
                root,
                "depend only on modules allowed by the module ADR",
                (source, target, targetPackage) -> Modules.mayDependOn(source, target)))
        .allowEmptyShould(true);
  }

  static ArchRule modulesAreFreeOfCycles(String root) {
    return slices().matching(root + ".(*)..").should().beFreeOfCycles().allowEmptyShould(true);
  }

  static ArchRule layersInsideModulesPointInward(String root) {
    String shared = root + "." + Modules.SHARED + "..";
    return layeredArchitecture()
        .consideringOnlyDependenciesInLayers()
        .withOptionalLayers(true)
        .layer("Api")
        .definedBy(resideInAPackage(root + ".*.api..").and(not(resideInAPackage(shared))))
        .layer("Application")
        .definedBy(resideInAPackage(root + ".*.application..").and(not(resideInAPackage(shared))))
        .layer("Domain")
        .definedBy(resideInAPackage(root + ".*.domain..").and(not(resideInAPackage(shared))))
        .layer("Infrastructure")
        .definedBy(
            resideInAPackage(root + ".*.infrastructure..").and(not(resideInAPackage(shared))))
        .whereLayer("Api")
        .mayNotBeAccessedByAnyLayer()
        .whereLayer("Application")
        .mayOnlyBeAccessedByLayers("Api")
        .whereLayer("Infrastructure")
        .mayOnlyBeAccessedByLayers("Application")
        .whereLayer("Domain")
        .mayOnlyBeAccessedByLayers("Api", "Application", "Infrastructure")
        .allowEmptyShould(true);
  }

  static ArchRule publicPackageDoesNotExposeModuleInternals(String root) {
    return classes()
        .that()
        .resideInAPackage(root + ".*")
        .should(
            new ArchCondition<JavaClass>("not depend on its own module's internal packages") {
              @Override
              public void check(JavaClass item, ConditionEvents events) {
                String ownPackage = item.getPackageName();
                for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
                  String target =
                      dependency.getTargetClass().getBaseComponentType().getPackageName();
                  if (target.startsWith(ownPackage + ".")) {
                    events.add(SimpleConditionEvent.violated(item, dependency.getDescription()));
                  }
                }
              }
            })
        .allowEmptyShould(true)
        .because("other modules see the public package and must not reach internals through it");
  }

  static ArchRule controllersLiveInTheApiLayer(String root) {
    return classes()
        .that()
        .areAnnotatedWith(RestController.class)
        .or()
        .areAnnotatedWith(Controller.class)
        .and()
        .resideInAPackage(root + "..")
        .should()
        .resideInAPackage(root + ".*.api..")
        .allowEmptyShould(true);
  }

  static ArchRule repositoriesLiveInTheInfrastructureLayer(String root) {
    return classes()
        .that()
        .areAssignableTo(Repository.class)
        .and()
        .resideInAPackage(root + "..")
        .should()
        .resideInAPackage(root + ".*.infrastructure..")
        .allowEmptyShould(true);
  }

  static ArchRule transactionsStartInTheApplicationLayer(String root) {
    String[] outsideApplication = {
      root + ".*.api..", root + ".*.domain..", root + ".*.infrastructure.."
    };
    ArchRule onClasses =
        noClasses()
            .that()
            .resideInAnyPackage(outsideApplication)
            .should()
            .beAnnotatedWith(Transactional.class)
            .allowEmptyShould(true);
    ArchRule onMethods =
        noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAnyPackage(outsideApplication)
            .should()
            .beAnnotatedWith(Transactional.class)
            .allowEmptyShould(true);
    return CompositeArchRule.of(onClasses)
        .and(onMethods)
        .because("transactions belong to application services");
  }

  private static ArchCondition<JavaClass> dependencyCondition(
      String root, String description, ModuleDependencyCheck check) {
    return new ArchCondition<>(description) {
      @Override
      public void check(JavaClass item, ConditionEvents events) {
        String source = moduleOf(root, item.getPackageName()).orElseThrow();
        for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
          String targetPackage =
              dependency.getTargetClass().getBaseComponentType().getPackageName();
          Optional<String> target = moduleOf(root, targetPackage);
          if (target.isPresent() && !check.allowed(source, target.get(), targetPackage)) {
            events.add(SimpleConditionEvent.violated(item, dependency.getDescription()));
          }
        }
      }
    };
  }

  /** The module a package belongs to, or empty for packages outside the modules. */
  static Optional<String> moduleOf(String root, String packageName) {
    if (!packageName.startsWith(root + ".")) {
      return Optional.empty();
    }
    String rest = packageName.substring(root.length() + 1);
    int dot = rest.indexOf('.');
    return Optional.of(dot < 0 ? rest : rest.substring(0, dot));
  }

  @FunctionalInterface
  private interface ModuleDependencyCheck {
    boolean allowed(String sourceModule, String targetModule, String targetPackage);
  }
}
