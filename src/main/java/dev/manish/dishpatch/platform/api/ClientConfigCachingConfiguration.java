package dev.manish.dishpatch.platform.api;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

/** Adds an {@code ETag} to the client configuration, so a repeat request can get 304. */
@Configuration(proxyBeanMethods = false)
class ClientConfigCachingConfiguration {

  /**
   * Registers the filter on the client configuration path only.
   *
   * @return the registration
   */
  @Bean
  FilterRegistrationBean<ShallowEtagHeaderFilter> clientConfigEtags() {
    FilterRegistrationBean<ShallowEtagHeaderFilter> registration =
        new FilterRegistrationBean<>(new ShallowEtagHeaderFilter());
    registration.addUrlPatterns(ClientConfigController.PATH);
    registration.setName("clientConfigEtags");
    return registration;
  }
}
