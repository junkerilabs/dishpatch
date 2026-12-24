package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantResolver;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Registers {@link TenantFilter}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class TenantFilterConfiguration {

  /**
   * Registers the tenant filter right after Spring Security, so the firewall has already rejected
   * malformed paths and the caller's authentication is known when the tenant is checked.
   *
   * @param resolver finds the tenant a request names
   * @param exceptionResolver Spring MVC's exception handling, which writes problem documents
   * @return the registration
   */
  @Bean
  FilterRegistrationBean<TenantFilter> tenantFilter(
      TenantResolver resolver,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    FilterRegistrationBean<TenantFilter> registration =
        new FilterRegistrationBean<>(new TenantFilter(resolver, exceptionResolver));
    registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 1);
    return registration;
  }
}
