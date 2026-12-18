package dev.manish.dishpatch.shared.tenancy;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.EntityManagerFactory;
import java.util.Objects;
import java.util.UUID;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.Session;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.data.repository.core.support.RepositoryFactoryBeanSupport;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Makes every repository of a {@link TenantOwnedEntity} refuse to run without a tenant.
 *
 * <p>It adds an interceptor to those repositories through Spring Data's own repository proxy hook.
 * A call throws {@link IllegalStateException} when no tenant is bound, or when the call joins a
 * transaction whose Hibernate session was opened for a different tenant (Hibernate fixes a
 * session's tenant when it opens, so a tenant bound later would otherwise be ignored). Without
 * this, a missing tenant would quietly return nothing; with it, the mistake fails the request or
 * test.
 */
public class TenantRepositoryGuard implements BeanPostProcessor {

  private final ObjectProvider<EntityManagerFactory> entityManagerFactory;

  /**
   * Creates the guard.
   *
   * @param entityManagerFactory looked up lazily, to find the session of the current transaction
   */
  public TenantRepositoryGuard(ObjectProvider<EntityManagerFactory> entityManagerFactory) {
    this.entityManagerFactory = entityManagerFactory;
  }

  @Override
  public Object postProcessBeforeInitialization(Object bean, String beanName) {
    if (bean instanceof RepositoryFactoryBeanSupport<?, ?, ?> factoryBean) {
      MethodInterceptor check = this::checkTenant;
      factoryBean.addRepositoryFactoryCustomizer(factory ->
          factory.addRepositoryProxyPostProcessor((proxy, repository) -> {
            if (TenantOwnedEntity.class.isAssignableFrom(repository.getDomainType())) {
              proxy.addAdvice(check);
            }
          }));
    }
    return bean;
  }

  /**
   * Lets a repository call through only when a tenant is bound and, inside a transaction, the
   * Hibernate session was opened for that same tenant.
   *
   * @param invocation the repository method call
   * @return the repository method's result
   * @throws Throwable whatever the repository method throws
   * @throws IllegalStateException if no tenant is bound or the session belongs to another tenant
   */
  private Object checkTenant(MethodInvocation invocation) throws Throwable {
    UUID tenantId =
        TenantContext.current()
            .orElseThrow(() ->
                new IllegalStateException(
                    "No tenant is bound; tenant-owned data needs TenantContext.open(tenantId)"));
    EntityManagerFactory factory = entityManagerFactory.getIfAvailable();
    if (factory != null
        && TransactionSynchronizationManager.getResource(factory)
            instanceof EntityManagerHolder h) {
      Object sessionTenant = h.getEntityManager().unwrap(Session.class).getTenantIdentifierValue();
      if (!Objects.equals(sessionTenant, tenantId)) {
        throw new IllegalStateException(
            "The transaction was started for another tenant; bind the tenant before it starts");
      }
    }
    return invocation.proceed();
  }
}
