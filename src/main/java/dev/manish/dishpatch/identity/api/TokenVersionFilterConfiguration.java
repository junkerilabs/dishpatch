package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.TokenVersions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Registers {@link TokenVersionFilter} after the tenant and tenant-match filters (KAN-249). */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class TokenVersionFilterConfiguration {

  /**
   * Registers the filter right after the tenant-match filter, which registers at {@code
   * DEFAULT_FILTER_ORDER + 2}.
   *
   * @param versions rechecks a token against its account
   * @param exceptionResolver Spring MVC's exception handling, which writes problem documents
   * @return the registration
   */
  @Bean
  FilterRegistrationBean<TokenVersionFilter> tokenVersionFilter(
      TokenVersions versions,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    FilterRegistrationBean<TokenVersionFilter> registration =
        new FilterRegistrationBean<>(new TokenVersionFilter(versions, exceptionResolver));
    registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 3);
    return registration;
  }
}
