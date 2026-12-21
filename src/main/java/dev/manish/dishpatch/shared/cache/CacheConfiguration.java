package dev.manish.dishpatch.shared.cache;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Turns on Spring's {@code @Cacheable} and {@code @CacheEvict}. Spring Boot builds the Caffeine
 * cache manager from {@code spring.cache.*} in {@code application.yml}, so every named cache has a
 * size limit and an expiry; there is no shared cache server, and expiry is the safety net if an
 * eviction is missed (ADR 0006).
 */
@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfiguration {

  /**
   * The key generator tenant-owned caches use, named in {@code @Cacheable(keyGenerator = ...)}.
   *
   * @return the generator
   */
  @Bean
  TenantKeyGenerator tenantKeyGenerator() {
    return new TenantKeyGenerator();
  }
}
