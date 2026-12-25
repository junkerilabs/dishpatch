package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.web.PublicClientKeys;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Wires the Cloudflare Turnstile client and adds {@link TurnstileInterceptor} to Spring MVC when
 * the checks are enabled.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({TurnstileProperties.class, CorsProperties.class})
@ImportHttpServices(group = "turnstile", types = TurnstileClient.class)
class TurnstileConfiguration implements WebMvcConfigurer {

  private final TurnstileProperties properties;
  private final TurnstileClient client;
  private final CorsProperties cors;
  private final ObjectProvider<StorefrontHosts> storefronts;

  /**
   * Creates the configuration.
   *
   * @param properties whether the checks run, and their settings
   * @param client calls Cloudflare
   * @param cors the web apps' origins
   * @param storefronts the restaurants' own domains; looked up at the first check, because MVC
   *     slice tests load this class without the platform module
   */
  TurnstileConfiguration(
      TurnstileProperties properties,
      TurnstileClient client,
      CorsProperties cors,
      ObjectProvider<StorefrontHosts> storefronts) {
    this.properties = properties;
    this.client = client;
    this.cors = cors;
    this.storefronts = storefronts;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    if (properties.enabled()) {
      registry.addInterceptor(
          new TurnstileInterceptor(client, properties, cors, this::storefrontHosts));
    }
  }

  private List<String> storefrontHosts(UUID tenantId) {
    return storefronts.getObject().hosts(tenantId);
  }

  /**
   * The site key for the storefront's client configuration, while the checks run.
   *
   * @return the key as {@code turnstileSiteKey}, or nothing when the checks are off
   */
  @Bean
  PublicClientKeys turnstileClientKeys() {
    Map<String, String> keys =
        properties.enabled() ? Map.of("turnstileSiteKey", properties.siteKey()) : Map.of();
    return () -> keys;
  }
}
