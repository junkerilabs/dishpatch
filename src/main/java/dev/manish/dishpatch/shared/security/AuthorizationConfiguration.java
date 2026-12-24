package dev.manish.dishpatch.shared.security;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Who may call each endpoint: every handler states it with {@code @PreAuthorize},
 * {@code @RolesAllowed}, {@code @PermitAll} or {@code @DenyAll}, and a test fails the build for a
 * handler that does not.
 *
 * <p>Roles come from the access token's {@code roles} claim. Tenant users hold {@code CUSTOMER},
 * {@code STAFF}, {@code MANAGER} or {@code OWNER}; platform operators hold {@code OPERATOR}. The
 * staff roles form a ladder, so an owner may do whatever a manager may, and a manager whatever
 * staff may. Customer and operator stand alone. Which locations a manager may act on is checked by
 * one authorization bean once locations exist (KAN-73).
 *
 * <p>A signed-in caller acts only on the tenant their token was issued for: {@link
 * TenantMatchFilter} refuses a request naming another tenant.
 *
 * <p>Every refusal is published as an {@code AuthorizationDeniedEvent} and logged by {@link
 * AuthorizationDeniedLogger}; the security audit log (KAN-176) will store them.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity(jsr250Enabled = true)
class AuthorizationConfiguration {

  /**
   * The staff role ladder, used by URL rules and method security alike. Static, as Spring Security
   * advises, so method security can read it before this configuration is created.
   *
   * @return owner above manager above staff, and for platform operators admin above billing above
   *     support (KAN-242)
   */
  @Bean
  static RoleHierarchy roleHierarchy() {
    return RoleHierarchyImpl.withDefaultRolePrefix()
        .role("OWNER")
        .implies("MANAGER")
        .role("MANAGER")
        .implies("STAFF")
        .role("OPERATOR_ADMIN")
        .implies("OPERATOR_BILLING")
        .role("OPERATOR_BILLING")
        .implies("OPERATOR_SUPPORT")
        .role("OPERATOR_SUPPORT")
        .implies("OPERATOR")
        .build();
  }

  /**
   * Publishes every refused request and method call as an application event.
   *
   * @param publisher the application's event publisher
   * @return the publisher Spring Security's authorization filter and method security use
   */
  @Bean
  AuthorizationEventPublisher authorizationEventPublisher(ApplicationEventPublisher publisher) {
    return new SpringAuthorizationEventPublisher(publisher);
  }

  /**
   * Registers the tenant check right after the tenant filter, which Spring Security precedes, so
   * both the caller and the tenant the request names are known.
   *
   * @param exceptionResolver Spring MVC's exception handling, which writes problem documents
   * @return the registration
   */
  @Bean
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  FilterRegistrationBean<TenantMatchFilter> tenantMatchFilter(
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    FilterRegistrationBean<TenantMatchFilter> registration =
        new FilterRegistrationBean<>(new TenantMatchFilter(exceptionResolver));
    // The tenant filter registers at DEFAULT_FILTER_ORDER + 1.
    registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 2);
    return registration;
  }

  /**
   * Logs every refusal.
   *
   * @return the listener
   */
  @Bean
  AuthorizationDeniedLogger authorizationDeniedLogger() {
    return new AuthorizationDeniedLogger();
  }
}
