package dev.manish.dishpatch.platform.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.application.TenantResolver;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Runs {@link TenantFilter} against the real resolver and database. MockMvc gets only this filter,
 * so the rules of later stories (sign-in, roles) do not hide its answers. Each test runs in a
 * transaction that is rolled back; the filter's lookup joins it.
 */
@SpringBootTest
@Import({PostgresContainerConfiguration.class, TenantFilterIT.ProbeController.class})
@Transactional
class TenantFilterIT {

  private static final String PROBLEM_JSON = "application/problem+json";

  @Autowired private WebApplicationContext context;
  @Autowired private FilterRegistrationBean<TenantFilter> tenantFilter;
  @Autowired private TenantRepository tenants;
  @Autowired private TenantDomainRepository domains;
  @Autowired private EntityManager entityManager;

  @Autowired
  @Qualifier("handlerExceptionResolver") private HandlerExceptionResolver exceptionResolver;

  private MockMvc mvc;
  private Tenant pasta;
  private Tenant tacos;

  /** Answers with the tenant the request runs for, as handlers will read it. */
  @RestController
  static class ProbeController {

    @GetMapping({"/api/v1/probe", "/api/v1/platform/probe", "/webhooks/probe"})
    String tenant() {
      return TenantContext.current().map(Object::toString).orElse("none")
          + "|"
          + MDC.get(LogFields.TENANT_ID);
    }
  }

  @BeforeEach
  void setUp() {
    mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantFilter.getFilter()).build();
    pasta = tenants.save(new Tenant("pasta-place", "Pasta Place"));
    tacos = tenants.save(new Tenant("taco-town", "Taco Town"));
    TenantDomain domain = new TenantDomain(pasta, "order.pastaplace.com");
    domain.markVerified(Instant.now());
    domains.save(domain);
    entityManager.flush();
  }

  @Test
  void header_namingActiveTenant_bindsItForTheRequest() throws Exception {
    mvc.perform(get("/api/v1/probe").header(TenantFilter.HEADER, "pasta-place"))
        .andExpect(status().isOk())
        .andExpect(content().string(pasta.getId() + "|" + pasta.getId()));
  }

  @Test
  void host_registeredAsDomain_bindsItsTenant() throws Exception {
    mvc.perform(get("http://Order.PastaPlace.com/api/v1/probe"))
        .andExpect(status().isOk())
        .andExpect(content().string(pasta.getId() + "|" + pasta.getId()));
  }

  @Test
  void header_winsOverRegisteredHost() throws Exception {
    mvc.perform(
            get("http://order.pastaplace.com/api/v1/probe")
                .header(TenantFilter.HEADER, "taco-town"))
        .andExpect(status().isOk())
        .andExpect(content().string(tacos.getId() + "|" + tacos.getId()));
  }

  @Test
  void noHeader_onUnregisteredHost_isTenantRequired() throws Exception {
    mvc.perform(get("http://localhost/api/v1/probe"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TENANT_REQUIRED"))
        .andExpect(jsonPath("$.type").value("/problems/tenant-required"));
  }

  @Test
  void blankHeader_countsAsMissing() throws Exception {
    mvc.perform(get("http://localhost/api/v1/probe").header(TenantFilter.HEADER, "  "))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TENANT_REQUIRED"));
  }

  @Test
  void header_namingUnknownTenant_isTenantNotFound() throws Exception {
    mvc.perform(get("/api/v1/probe").header(TenantFilter.HEADER, "no-such-place"))
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TENANT_NOT_FOUND"));
  }

  @Test
  void suspendedTenant_isRefused_byHeaderAndByHost() throws Exception {
    pasta.suspend();
    entityManager.flush();

    mvc.perform(get("/api/v1/probe").header(TenantFilter.HEADER, "pasta-place"))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));
    mvc.perform(get("http://order.pastaplace.com/api/v1/probe"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));
  }

  @Test
  void operatorApiAndWebhooks_needNoTenant() throws Exception {
    mvc.perform(get("http://localhost/api/v1/platform/probe"))
        .andExpect(status().isOk())
        .andExpect(content().string("none|null"));
    mvc.perform(get("http://localhost/webhooks/probe"))
        .andExpect(status().isOk())
        .andExpect(content().string("none|null"));
  }

  @Test
  void resolvedTenant_isLeftOnTheRequestForTheCompletionLog() throws Exception {
    mvc.perform(get("/api/v1/probe").header(TenantFilter.HEADER, "pasta-place"))
        .andExpect(request().attribute(TenantContext.REQUEST_ATTRIBUTE, pasta.getId()));
  }

  @Test
  void failedLookup_isAnsweredWithTheUsualProblemDocument() throws Exception {
    TenantResolver failing = mock(TenantResolver.class);
    when(failing.resolve(any(), any())).thenThrow(new DataAccessResourceFailureException("down"));
    MockMvc failingMvc =
        MockMvcBuilders.webAppContextSetup(context)
            .addFilters(new TenantFilter(failing, exceptionResolver))
            .build();

    failingMvc
        .perform(get("/api/v1/probe").header(TenantFilter.HEADER, "pasta-place"))
        .andExpect(status().isInternalServerError())
        .andExpect(content().contentType(PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
  }

  @Test
  void tenant_isClearedOnceTheRequestEnds() throws Exception {
    mvc.perform(get("/api/v1/probe").header(TenantFilter.HEADER, "pasta-place"))
        .andExpect(status().isOk());

    assertThat(TenantContext.current()).isEmpty();
    assertThat(MDC.get(LogFields.TENANT_ID)).isNull();
  }
}
