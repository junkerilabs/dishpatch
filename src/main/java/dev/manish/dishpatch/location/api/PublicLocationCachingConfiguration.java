package dev.manish.dishpatch.location.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

/**
 * Adds an {@code ETag} to the storefront's location reads and answers a matching {@code
 * If-None-Match} with 304. Spring's filter hashes the response body, so the tag changes whenever
 * anything in the response does, the open-now status included. A location's live order stream
 * (KAN-107) is under the same path and left out: the filter holds back what is written until the
 * end.
 */
@Configuration(proxyBeanMethods = false)
class PublicLocationCachingConfiguration {

  /**
   * Registers the filter on the public location paths only; other endpoints keep {@code
   * Cache-Control: no-store}.
   *
   * @return the registration
   */
  @Bean
  FilterRegistrationBean<ShallowEtagHeaderFilter> publicLocationEtags() {
    FilterRegistrationBean<ShallowEtagHeaderFilter> registration =
        new FilterRegistrationBean<>(new NotForLiveOrders());
    registration.addUrlPatterns("/api/v1/locations", "/api/v1/locations/*");
    registration.setName("publicLocationEtags");
    return registration;
  }

  private static final class NotForLiveOrders extends ShallowEtagHeaderFilter {

    private static final RequestMatcher LIVE_ORDERS =
        PathPatternRequestMatcher.withDefaults().matcher("/api/v1/locations/*/order-events");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
      return LIVE_ORDERS.matches(request);
    }
  }
}
