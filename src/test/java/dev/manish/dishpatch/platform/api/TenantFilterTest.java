package dev.manish.dishpatch.platform.api;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.platform.application.TenantResolver;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerExceptionResolver;

class TenantFilterTest {

  private final TenantResolver resolver = mock();
  private final HandlerExceptionResolver exceptionResolver = mock();
  private final FilterChain chain = mock();
  private final TenantFilter filter = new TenantFilter(resolver, exceptionResolver);

  @Test
  void lookupFailureNoResolverHandles_isRethrownAndTheRequestStops() {
    when(resolver.resolve(any(), any())).thenThrow(new IllegalStateException("database down"));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/orders");
    MockHttpServletResponse response = new MockHttpServletResponse();

    assertThatIllegalStateException()
        .isThrownBy(() -> filter.doFilter(request, response, chain))
        .withMessage("database down");
    verifyNoInteractions(chain);
  }
}
