package dev.manish.dishpatch.platform.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.platform.application.TenantLifecycle;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.util.ServletRequestPathUtils;

class ArchivedTenantInterceptorTest {

  private static final UUID TENANT = UUID.randomUUID();

  private final TenantLifecycle lifecycle = mock(TenantLifecycle.class);
  private final ArchivedTenantInterceptor interceptor =
      new ArchivedTenantInterceptor(() -> lifecycle);

  @Test
  void change_isCheckedByItsPath_whateverTheRouteCallsItsVariables() {
    assertThat(handle("PUT", "/api/v1/platform/tenants/%s/anything/new".formatted(TENANT)))
        .isTrue();

    verify(lifecycle).requireNotArchived(TENANT);
  }

  @Test
  void read_orPathWithoutTenantId_isNotChecked() {
    assertThat(handle("GET", "/api/v1/platform/tenants/%s".formatted(TENANT))).isTrue();
    assertThat(handle("PUT", "/api/v1/platform/tenants/not-an-id")).isTrue();
    assertThat(handle("POST", "/api/v1/platform/tenants")).isTrue();

    verifyNoInteractions(lifecycle);
  }

  private boolean handle(String method, String path) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    ServletRequestPathUtils.parseAndCache(request);
    return interceptor.preHandle(request, new MockHttpServletResponse(), new Object());
  }
}
