package dev.manish.dishpatch.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameStartingWith;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.GeneralCodingRules;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.NamedNativeQueries;
import jakarta.persistence.NamedNativeQuery;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.BaseStream;
import javax.sql.DataSource;
import org.hibernate.query.QueryProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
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
        repositoryQueriesAreBounded(root),
        transactionsStartInTheApplicationLayer(root),
        entitiesAreTenantOwnedOrGlobal(root),
        rawSqlGoesThroughTenantJdbc(root),
        nativeQueriesGoThroughTenantJdbc(root),
        sqlAcrossTenantsIsOnTheList(root));
  }

  /** General coding rules that apply to every class. */
  static List<ArchRule> codingRules() {
    return List.of(
        GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION,
        GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING,
        GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS,
        GeneralCodingRules.NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS,
        settingsDoNotUseValueInjection(),
        settingsClassesAreValidated(),
        controllersAreNotValidatedProxies(),
        accessTokensNameTheTokenVersion());
  }

  /**
   * Every access token production code issues names the account's token version, so a role, status
   * or password change refuses it at once (KAN-249). The issuer keeps versionless overloads only
   * for tests, which mint tokens for accounts that do not exist.
   */
  static ArchRule accessTokensNameTheTokenVersion() {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(AccessTokenIssuer.class.getName())
        .should()
        .callMethod(AccessTokenIssuer.class, "issueForOperator", UUID.class, Collection.class)
        .orShould()
        .callMethod(
            AccessTokenIssuer.class,
            "issueForOperator",
            UUID.class,
            Collection.class,
            Instant.class)
        .orShould()
        .callMethod(
            AccessTokenIssuer.class,
            "issueForTenant",
            TokenAudience.class,
            UUID.class,
            UUID.class,
            Collection.class)
        .because(
            "a token without the account's version outlives a role, status or password change");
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

  /**
   * Spring MVC validates controller parameters itself and answers a bad one with a 400. {@code
   * Validated} on a controller, {@code RestController} or plain {@code Controller}, adds a
   * validation proxy instead, whose exception the error handler answers with a 500.
   */
  static ArchRule controllersAreNotValidatedProxies() {
    return noClasses()
        .that()
        .areMetaAnnotatedWith(Controller.class)
        .should()
        .beAnnotatedWith(Validated.class)
        .because("a bad parameter must answer 400, which Spring MVC's own validation does")
        .allowEmptyShould(true);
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

  /**
   * Whether a parameter caps how many rows the query returns. A collection parameter does not: its
   * values may be filters that match the whole table, so a lookup by a list of ids states its cap
   * with {@link BoundedResult}.
   */
  private static boolean boundsTheResult(JavaClass parameter) {
    return parameter.isAssignableTo(Pageable.class)
        || parameter.isAssignableTo(Limit.class)
        || parameter.isAssignableTo(ScrollPosition.class);
  }

  /**
   * Every entity is filtered by tenant through {@link TenantOwnedEntity}, or says with {@link
   * GlobalEntity} why it is not, so tenant isolation cannot be forgotten on a new entity.
   */
  static ArchRule entitiesAreTenantOwnedOrGlobal(String root) {
    return classes()
        .that()
        .areAnnotatedWith(Entity.class)
        .and()
        .resideInAPackage(root + "..")
        .should()
        .beAssignableTo(TenantOwnedEntity.class)
        .orShould()
        .beAnnotatedWith(GlobalEntity.class)
        .allowEmptyShould(true)
        .because("tenant isolation is automatic only for entities that extend TenantOwnedEntity");
  }

  static ArchRule rawSqlGoesThroughTenantJdbc(String root) {
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .and()
        .resideOutsideOfPackage(root + ".shared..")
        .should()
        .dependOnClassesThat()
        .areAssignableTo(JdbcClient.class)
        .orShould()
        .dependOnClassesThat()
        .areAssignableTo(JdbcOperations.class)
        .orShould()
        .dependOnClassesThat()
        .areAssignableTo(NamedParameterJdbcOperations.class)
        .orShould()
        .dependOnClassesThat()
        .areAssignableTo(DataSource.class)
        .orShould()
        .dependOnClassesThat()
        .areAssignableTo(Connection.class)
        .orShould()
        .dependOnClassesThat()
        .areAssignableTo(Statement.class)
        .orShould()
        .callMethodWhere(
            target(nameStartingWith("createNative"))
                .and(
                    target(
                        owner(
                            assignableTo(EntityManager.class)
                                .or(assignableTo(QueryProducer.class))))))
        .orShould()
        .beAnnotatedWith(NamedNativeQuery.class)
        .orShould()
        .beAnnotatedWith(NamedNativeQueries.class)
        .orShould()
        .beAnnotatedWith(org.hibernate.annotations.NamedNativeQuery.class)
        .because("raw SQL in a module runs through TenantJdbc, which binds the tenant (KAN-52)");
  }

  /**
   * Hibernate's tenant filter does not reach native SQL, so repositories in a module declare no
   * native queries; raw SQL goes through {@link dev.manish.dishpatch.shared.tenancy.TenantJdbc}.
   */
  static ArchRule nativeQueriesGoThroughTenantJdbc(String root) {
    return noMethods()
        .that()
        .areDeclaredInClassesThat()
        .resideInAPackage(root + "..")
        .and()
        .areDeclaredInClassesThat()
        .resideOutsideOfPackage(root + ".shared..")
        .should()
        .beAnnotatedWith(NativeQuery.class)
        .orShould()
        .beAnnotatedWith(
            DescribedPredicate.describe(
                "@Query(nativeQuery = true)",
                (JavaAnnotation<?> annotation) ->
                    annotation.getRawType().isEquivalentTo(Query.class)
                        && Boolean.TRUE.equals(annotation.get("nativeQuery").orElse(false))))
        .allowEmptyShould(true)
        .because("Hibernate does not filter native SQL by tenant (KAN-52)");
  }

  /**
   * The classes whose SQL spans every restaurant: nightly cleanups, operators' pages, and finding
   * which restaurant a provider's call is about. The database's row-level security lets every row
   * through while no tenant is bound, so nothing but review stands between such a statement and
   * other restaurants' data. A new class is added here on purpose, with a test of its SQL.
   */
  private static final Set<String> SQL_ACROSS_TENANTS =
      Set.of(
          "identity.infrastructure.DevicePairingCodeRows",
          "identity.infrastructure.ExpiredTokenRows",
          "identity.infrastructure.ProgramSessionRows",
          "identity.infrastructure.UnverifiedAccountRows",
          "inquiry.application.ContactMessageRetention",
          "location.infrastructure.ExpiredGeocodeRows",
          "location.infrastructure.IntegrationDirectory",
          "order.application.PhoneCallRetention",
          "payment.application.StripeEventRetention",
          "payment.infrastructure.ConnectedAccountDirectory",
          "platform.infrastructure.ActivityLogRows",
          "platform.infrastructure.ArchivedRecordRows",
          "platform.infrastructure.FeeReportRows",
          "platform.infrastructure.RestaurantRows",
          "printing.application.OwnBrokerConnections",
          "printing.application.PrinterLoginCleanup",
          "printing.infrastructure.PrinterClaims",
          "printing.infrastructure.PrinterSightings",
          "shared.idempotency.IdempotencyKeyCleanup");

  static ArchRule sqlAcrossTenantsIsOnTheList(String root) {
    return noClasses()
        .that(
            DescribedPredicate.describe(
                "are not on the list of classes that may span tenants",
                (JavaClass item) ->
                    !SQL_ACROSS_TENANTS.contains(
                        item.getName().replaceFirst("^" + Pattern.quote(root + "."), ""))))
        .should()
        .callMethod(TenantJdbc.class, "acrossTenants", String.class)
        .allowEmptyShould(true)
        .because("row-level security does not hold while no tenant is bound");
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
            .beMetaAnnotatedWith(Transactional.class)
            .allowEmptyShould(true);
    ArchRule onMethods =
        noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAnyPackage(outsideApplication)
            .should()
            .beMetaAnnotatedWith(Transactional.class)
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
