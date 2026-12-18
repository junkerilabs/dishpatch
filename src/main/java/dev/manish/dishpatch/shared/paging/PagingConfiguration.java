package dev.manish.dishpatch.shared.paging;

import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the paging and sorting argument resolvers with Spring MVC. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PagingProperties.class)
public class PagingConfiguration implements WebMvcConfigurer {

  private final PagingProperties properties;

  /**
   * Creates the configuration.
   *
   * @param properties the application-wide page sizes
   */
  public PagingConfiguration(PagingProperties properties) {
    this.properties = properties;
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(new PageRequestArgumentResolver(properties));
    resolvers.add(new SortOrderArgumentResolver());
  }
}
