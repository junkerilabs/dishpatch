package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantLifecycle;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Adds {@link ArchivedTenantInterceptor} to the platform routes that act on one tenant. */
@Configuration(proxyBeanMethods = false)
class ArchivedTenantConfiguration implements WebMvcConfigurer {

  private final ObjectProvider<TenantLifecycle> lifecycle;

  /**
   * Creates the configuration.
   *
   * @param lifecycle knows which tenants are archived; looked up at the first change, because MVC
   *     slice tests load this class without the services
   */
  ArchivedTenantConfiguration(ObjectProvider<TenantLifecycle> lifecycle) {
    this.lifecycle = lifecycle;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(new ArchivedTenantInterceptor(lifecycle::getObject))
        .addPathPatterns(ArchivedTenantInterceptor.PATHS)
        .excludePathPatterns(ArchivedTenantInterceptor.STATUS_CHANGES);
  }
}
