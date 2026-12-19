package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.EntityManagerFactory;
import java.util.UUID;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.repository.core.RepositoryInformation;
import org.springframework.data.repository.core.support.RepositoryFactoryBeanSupport;
import org.springframework.data.repository.core.support.RepositoryFactoryCustomizer;
import org.springframework.data.repository.core.support.RepositoryFactorySupport;
import org.springframework.data.repository.core.support.RepositoryProxyPostProcessor;

/** The guard's own decisions, without a database; the database tests cover the session check. */
// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class TenantRepositoryGuardTest {

  private final ObjectProvider<EntityManagerFactory> noJpa = mock();
  private final TenantRepositoryGuard guard = new TenantRepositoryGuard(noJpa);

  @Test
  void otherBean_isLeftAlone() {
    Object bean = new Object();

    assertThat(guard.postProcessBeforeInitialization(bean, "other")).isSameAs(bean);
  }

  @Test
  void repositoryOfDataThatNoTenantOwns_getsNoCheck() {
    ProxyFactory proxy = mock();

    postProcess(proxy, String.class);

    verify(proxy, never()).addAdvice(any(Advice.class));
  }

  @Test
  void tenantOwnedRepository_noTenantBound_isRefused() {
    MethodInterceptor check = check();
    MethodInvocation call = mock();

    assertThatIllegalStateException().isThrownBy(() -> check.invoke(call));
  }

  @Test
  void tenantOwnedRepository_tenantBoundWithoutJpa_callsThrough() throws Throwable {
    MethodInterceptor check = check();
    MethodInvocation call = mock();
    when(call.proceed()).thenReturn("result");

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      assertThat(check.invoke(call)).isEqualTo("result");
    }
  }

  private MethodInterceptor check() {
    ProxyFactory proxy = mock();
    postProcess(proxy, TenantOwnedEntity.class);
    ArgumentCaptor<Advice> advice = ArgumentCaptor.captor();
    verify(proxy).addAdvice(advice.capture());
    return (MethodInterceptor) advice.getValue();
  }

  private void postProcess(ProxyFactory proxy, Class<?> domainType) {
    RepositoryFactoryBeanSupport<?, ?, ?> factoryBean = mock();
    guard.postProcessBeforeInitialization(factoryBean, "repository");
    ArgumentCaptor<RepositoryFactoryCustomizer> customizer = ArgumentCaptor.captor();
    verify(factoryBean).addRepositoryFactoryCustomizer(customizer.capture());

    RepositoryFactorySupport factory = mock();
    customizer.getValue().customize(factory);
    ArgumentCaptor<RepositoryProxyPostProcessor> postProcessor = ArgumentCaptor.captor();
    verify(factory).addRepositoryProxyPostProcessor(postProcessor.capture());

    RepositoryInformation repository = mock();
    doReturn(domainType).when(repository).getDomainType();
    postProcessor.getValue().postProcess(proxy, repository);
  }
}
