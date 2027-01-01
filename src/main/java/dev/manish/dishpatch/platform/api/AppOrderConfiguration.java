package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Extras;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Adds {@link AppOrderInterceptor} to the route that places orders. */
@Configuration(proxyBeanMethods = false)
class AppOrderConfiguration implements WebMvcConfigurer {

  private final ObjectProvider<Extras> extras;

  /**
   * Creates the configuration.
   *
   * @param extras knows whether an app is on; looked up at the first order, because MVC slice tests
   *     load this class without the services
   */
  AppOrderConfiguration(ObjectProvider<Extras> extras) {
    this.extras = extras;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry
        .addInterceptor(new AppOrderInterceptor(extras::getObject))
        .addPathPatterns(AppOrderInterceptor.PATH);
  }
}
