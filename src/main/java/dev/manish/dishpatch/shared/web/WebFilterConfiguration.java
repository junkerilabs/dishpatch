package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.error.ProblemResponseWriter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import tools.jackson.databind.json.JsonMapper;

/** Registers the servlet filters every request passes through. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RequestBodyProperties.class)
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

  /**
   * Registers {@link RequestBodyLimitFilter} right after the request id filter, so a refused body
   * is correlated and logged but never reaches security or a controller.
   *
   * @param properties the configured body limits
   * @param jsonMapper the application's JSON mapper, used to write the 413 problem
   * @return the registration
   */
  @Bean
  FilterRegistrationBean<RequestBodyLimitFilter> requestBodyLimitFilter(
      RequestBodyProperties properties, JsonMapper jsonMapper) {
    FilterRegistrationBean<RequestBodyLimitFilter> registration =
        new FilterRegistrationBean<>(
            new RequestBodyLimitFilter(properties, new ProblemResponseWriter(jsonMapper)));
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
    return registration;
  }
}
