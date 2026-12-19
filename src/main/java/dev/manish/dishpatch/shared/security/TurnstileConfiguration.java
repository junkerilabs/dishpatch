package dev.manish.dishpatch.shared.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Wires the Cloudflare Turnstile client and adds {@link TurnstileInterceptor} to Spring MVC when
 * the checks are enabled.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TurnstileProperties.class)
@ImportHttpServices(group = "turnstile", types = TurnstileClient.class)
class TurnstileConfiguration implements WebMvcConfigurer {

  private final TurnstileProperties properties;
  private final TurnstileClient client;

  /**
   * Creates the configuration.
   *
   * @param properties whether the checks run, and their settings
   * @param client calls Cloudflare
   */
  TurnstileConfiguration(TurnstileProperties properties, TurnstileClient client) {
    this.properties = properties;
    this.client = client;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    if (properties.enabled()) {
      registry.addInterceptor(new TurnstileInterceptor(client, properties));
    }
  }
}
