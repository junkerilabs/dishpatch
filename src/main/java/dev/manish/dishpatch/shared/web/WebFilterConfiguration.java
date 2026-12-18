package dev.manish.dishpatch.shared.web;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** Registers the servlet filters every request passes through. */
@Configuration(proxyBeanMethods = false)
public class WebFilterConfiguration {

  /**
   * Registers {@link RequestIdFilter} ahead of every other filter, Spring Security included.
   *
   * @return the registration
   */
  @Bean
  FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
    FilterRegistrationBean<RequestIdFilter> registration =
        new FilterRegistrationBean<>(new RequestIdFilter());
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }
}
