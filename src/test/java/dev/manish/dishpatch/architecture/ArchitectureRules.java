package dev.manish.dishpatch.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.GeneralCodingRules;
import dev.manish.dishpatch.shared.paging.BoundedResult;
import dev.manish.dishpatch.shared.paging.CursorPageRequest;
import dev.manish.dishpatch.shared.paging.OffsetPageRequest;
import dev.manish.dishpatch.shared.validation.BoundedLength;
import jakarta.validation.constraints.Size;
import java.io.InputStream;
import java.io.Reader;
import java.util.List;
import java.util.Optional;
import java.util.stream.BaseStream;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.repository.Repository;
import org.springframework.data.util.Streamable;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Architecture rules for the modular monolith, parameterized by the root package so the same rules
 * run on the production code and on the fixtures that prove each rule catches its violation.
 *
 * <p>Module rules allow an empty result: a rule about, say, controllers has nothing to check until
 * the first controller exists, and the fixture tests show the rule fails when it should.
 */
final class ArchitectureRules {

  /** Parameter types that cap how many rows a query returns. */
  private static final List<Class<?>> BOUNDING_PARAMETERS =
      List.of(
          Pageable.class,
          Limit.class,
          ScrollPosition.class,
          OffsetPageRequest.class,
          CursorPageRequest.class);

  /** Body types that skip JSON binding and hand the controller the bytes or text as sent. */
  private static final List<Class<?>> RAW_BODY_TYPES =
      List.of(byte[].class, String.class, InputStream.class, Reader.class, Resource.class);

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
        repositoryQueriesAreBounded(root),
        transactionsStartInTheApplicationLayer(root),
        errorsCarryAnErrorCode(root),
        requestStringsHaveMaximumLength(root),
        rawRequestBodiesOnlyInWebhooks(root));
  }

  /** General coding rules that apply to every class. */
  static List<ArchRule> codingRules() {
    return List.of(
        GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION,
        GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING,
        GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS,
        GeneralCodingRules.NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS);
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

  static ArchRule errorsCarryAnErrorCode(String root) {
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .should()
        .beAnnotatedWith(ResponseStatus.class)
        .allowEmptyShould(true)
        .because(
            "a status on the exception bypasses the problem details; extend DomainException with"
                + " an error code instead");
  }

  static ArchRule requestStringsHaveMaximumLength(String root) {
    return fields()
        .that()
        .haveRawType(String.class)
        .and()
        .areNotStatic()
        .and()
        .areDeclaredInClassesThat()
        .resideInAPackage(root + ".*.api..")
        .and()
        .areDeclaredInClassesThat()
        .haveSimpleNameEndingWith("Request")
        .should()
        .beAnnotatedWith(Size.class)
        .orShould()
        .beMetaAnnotatedWith(BoundedLength.class)
        .allowEmptyShould(true)
        .because(
            "every string a client sends needs an upper length; use @Size or a shared constraint"
                + " such as @Slug");
  }

  /**
   * Webhook controllers, in a module's {@code api.webhook} package, take the body as {@code byte[]}
   * so its signature can be checked over the bytes as sent. Every other controller binds JSON.
   */
  static ArchRule rawRequestBodiesOnlyInWebhooks(String root) {
    String webhookPackage = root + ".*.api.webhook..";
    return methods()
        .that()
        .areDeclaredInClassesThat()
        .resideInAPackage(root + "..")
        .should(
            new ArchCondition<JavaMethod>("read raw bodies in webhook controllers and only there") {
              @Override
              public void check(JavaMethod method, ConditionEvents events) {
                boolean webhook = resideInAPackage(webhookPackage).test(method.getOwner());
                for (JavaParameter parameter : method.getParameters()) {
                  if (!parameter.isAnnotatedWith(RequestBody.class)) {
                    continue;
                  }
                  JavaClass type = parameter.getRawType();
                  if (webhook && !type.isEquivalentTo(byte[].class)) {
                    events.add(
                        SimpleConditionEvent.violated(
                            method,
                            method.getFullName()
                                + " is a webhook but binds its body to "
                                + type.getName()
                                + " instead of byte[]"));
                  } else if (!webhook && RAW_BODY_TYPES.stream().anyMatch(type::isEquivalentTo)) {
                    events.add(
                        SimpleConditionEvent.violated(
                            method,
                            method.getFullName()
                                + " reads its body raw as "
                                + type.getName()
                                + " outside a webhook package"));
                  }
                }
              }
            })
        .allowEmptyShould(true)
        .because(
            "only webhooks need the exact bytes, to check the sender's signature (KAN-45); every"
                + " other endpoint binds and validates JSON");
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

  /**
   * Every repository method that returns a collection takes a page or limit, or says why its result
   * is small.
   *
   * <p>Inherited methods count too, so a repository that extends {@code ListCrudRepository} fails
   * on {@code findAll()}. A method whose parameter is itself a collection, such as {@code
   * findAllById}, is bounded by that input and passes.
   */
  static ArchRule repositoryQueriesAreBounded(String root) {
    return classes()
        .that()
        .areAssignableTo(Repository.class)
        .or()
        .areAnnotatedWith(org.springframework.stereotype.Repository.class)
        .and()
        .resideInAPackage(root + "..")
        .should(
            new ArchCondition<JavaClass>("return collections only from bounded queries") {
              @Override
              public void check(JavaClass item, ConditionEvents events) {
                for (JavaMethod method : item.getAllMethods()) {
                  if (isUnboundedQuery(method)) {
                    events.add(
                        SimpleConditionEvent.violated(
                            item,
                            item.getName()
                                + " exposes "
                                + method.getFullName()
                                + ", which returns a collection with no page or limit"));
                  }
                }
              }
            })
        .allowEmptyShould(true)
        .because("every list is paged (KAN-38); mark a small, capped result with @BoundedResult");
  }

  private static boolean isUnboundedQuery(JavaMethod method) {
    if (!method.getModifiers().contains(JavaModifier.PUBLIC)
        || method.getModifiers().contains(JavaModifier.STATIC)
        || method.isAnnotatedWith(BoundedResult.class)) {
      return false;
    }
    JavaClass returned = method.getRawReturnType();
    boolean collection =
        returned.isAssignableTo(Iterable.class)
            || returned.isAssignableTo(BaseStream.class)
            || (returned.isArray() && !returned.getComponentType().isPrimitive());
    return collection
        && method.getRawParameterTypes().stream().noneMatch(ArchitectureRules::boundsTheResult);
  }

  private static boolean boundsTheResult(JavaClass parameter) {
    if (BOUNDING_PARAMETERS.stream().anyMatch(parameter::isAssignableTo)) {
      return true;
    }
    // A collection of keys caps the result at its size. Spring Data's Sort is iterable too, but it
    // only orders rows and caps nothing.
    return parameter.isAssignableTo(Iterable.class) && !parameter.isAssignableTo(Streamable.class);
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
