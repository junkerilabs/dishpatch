package dev.manish.dishpatch.shared.tenancy;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers {@link TenantRepositoryGuard}. */
@Configuration(proxyBeanMethods = false)
public class TenancyConfiguration {

  /**
   * The guard is a bean post-processor, so it is declared static and takes the entity manager
   * factory lazily, so no other bean is created early.
   *
   * @param entityManagerFactory the JPA entity manager factory
   * @return the guard
   */
  @Bean
  static TenantRepositoryGuard tenantRepositoryGuard(
      ObjectProvider<EntityManagerFactory> entityManagerFactory) {
    return new TenantRepositoryGuard(entityManagerFactory);
  }
}
