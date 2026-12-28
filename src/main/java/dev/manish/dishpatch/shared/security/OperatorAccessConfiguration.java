package dev.manish.dishpatch.shared.security;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Adds {@link OperatorAccessAudit} to every endpoint, so a new one is never forgotten. */
@Configuration(proxyBeanMethods = false)
class OperatorAccessConfiguration implements WebMvcConfigurer {

  private final ApplicationEventPublisher events;

  /**
   * Creates the configuration.
   *
   * @param events where audit events are published
   */
  OperatorAccessConfiguration(ApplicationEventPublisher events) {
    this.events = events;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(new OperatorAccessAudit(events));
  }
}
