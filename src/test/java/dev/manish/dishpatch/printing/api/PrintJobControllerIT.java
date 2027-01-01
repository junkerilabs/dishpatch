package dev.manish.dishpatch.printing.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.order.TestOrders;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reprints, test pages and print history through the whole filter chain against Postgres (KAN-141).
 * Each test uses its own tenant, so nothing is cleaned up.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PrintJobControllerIT {

  private static final String KITCHEN_TICKET = "{\"document\": \"KITCHEN_TICKET\"}";

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private ApplicationContext beans;

  private JdbcClient jdbc;
  private UUID tenantId;
  private String slug;
  private UUID locationId;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenantId = UUID.randomUUID();
    slug = "print-jobs-%s".formatted(tenantId);
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
    locationId = TestLocations.insert(jdbc, tenantId);
  }

  @Test
  void reprint_ofAnOrderAtTheLocation_isAcceptedAndRunsInTheBackground() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7001");
    savePrinter();

    inOneTransaction(() -> {
      mvc.perform(as("OWNER", reprint(orderId).content(KITCHEN_TICKET)))
          .andExpect(status().isAccepted());

      assertThat(scheduled("reprint:%s:KITCHEN_TICKET:%%".formatted(orderId))).isEqualTo(1);
    });
    assertThat(audited("ORDER_REPRINT_REQUESTED", orderId)).isEqualTo(1);
  }

  /** KAN-290: with two receipt printers, a kitchen ticket has nowhere to go. */
  @Test
  void reprint_withNoPrinterForTheDocument_isConflict() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7005");
    savePrinter("RECEIPT");
    savePrinter("RECEIPT");

    mvc.perform(as("OWNER", reprint(orderId).content(KITCHEN_TICKET)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("NO_PRINTER_FOR_DOCUMENT"))
        .andExpect(matchesContract());
  }

  @Test
  void history_showsDocumentThatNoPrinterPrints() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7006");
    jdbc.sql(
            """
            insert into print_jobs (id, tenant_id, location_id, order_id, document, reason, outcome)
            values (?, ?, ?, ?, 'KITCHEN_TICKET', 'AUTOMATIC', 'NOT_RECEIVED')
            """)
        .params(UUID.randomUUID(), tenantId, locationId, orderId)
        .update();

    mvc.perform(as("OWNER", get(jobs(orderId))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].outcome").value("NOT_RECEIVED"))
        .andExpect(jsonPath("$.content[0].printerId").doesNotExist())
        .andExpect(jsonPath("$.content[0].printerName").doesNotExist())
        .andExpect(matchesContract());
  }

  @Test
  void reprint_ofAnOrderElsewhere_isNotFound() throws Exception {
    mvc.perform(as("OWNER", reprint(UUID.randomUUID()).content(KITCHEN_TICKET)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());
  }

  @Test
  void reprint_ofTestPage_isRefused() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7002");

    mvc.perform(as("OWNER", reprint(orderId).content("{\"document\": \"TEST_PAGE\"}")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    mvc.perform(as("OWNER", reprint(orderId).content("{}")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void reprint_forOnePayment_isReceiptOfPaymentOnTheOrder() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7007");
    savePrinter();
    String request = "{\"document\": \"%s\", \"paymentId\": \"%s\"}";

    mvc.perform(
            as(
                "OWNER",
                reprint(orderId).content(request.formatted("KITCHEN_TICKET", UUID.randomUUID()))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    mvc.perform(
            as(
                "OWNER",
                reprint(orderId).content(request.formatted("CUSTOMER_RECEIPT", UUID.randomUUID()))))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());
  }

  @Test
  void reprint_byManagerOfAnotherLocation_isForbidden() throws Exception {
    mvc.perform(as("MANAGER", reprint(UUID.randomUUID()).content(KITCHEN_TICKET)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
  }

  @Test
  void history_pagesAnOrdersJobsNewestFirst() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7003");
    UUID staffId = UUID.randomUUID();
    saveJob(orderId, "KITCHEN_TICKET", "AUTOMATIC", null, "PRINTED", "2026-12-20T01:00:00Z");
    saveJob(
        orderId, "CUSTOMER_RECEIPT", "REPRINT", staffId, "NOT_RECEIVED", "2026-12-20T01:05:00Z");

    mvc.perform(as("OWNER", get(jobs(orderId))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].document").value("CUSTOMER_RECEIPT"))
        .andExpect(jsonPath("$.content[0].reason").value("REPRINT"))
        .andExpect(jsonPath("$.content[0].outcome").value("NOT_RECEIVED"))
        .andExpect(jsonPath("$.content[0].requestedBy").value(staffId.toString()))
        .andExpect(jsonPath("$.content[0].printerName").value("Kitchen"))
        .andExpect(jsonPath("$.content[1].document").value("KITCHEN_TICKET"))
        .andExpect(jsonPath("$.content[1].requestedBy").doesNotExist())
        .andExpect(matchesContract());
  }

  /** A copy that waited too long shows as expired, so staff know to reprint it (KAN-286). */
  @Test
  void history_showsAnExpiredCopy() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7004");
    saveJob(orderId, "KITCHEN_TICKET", "AUTOMATIC", null, "EXPIRED", "2026-12-20T01:00:00Z");

    mvc.perform(as("OWNER", get(jobs(orderId))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].outcome").value("EXPIRED"))
        .andExpect(matchesContract());
  }

  @Test
  void anotherTenant_seesNoneOfThisTenantsPrintJobs_andCannotReprint() throws Exception {
    UUID orderId = TestOrders.place(beans, tenantId, locationId, "DT-7004");
    saveJob(orderId, "KITCHEN_TICKET", "AUTOMATIC", null, "PRINTED", "2026-12-20T01:00:00Z");
    UUID otherTenant = UUID.randomUUID();
    String otherSlug = "print-jobs-%s".formatted(otherTenant);
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(otherTenant, otherSlug, otherSlug)
        .update();
    String token =
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), otherTenant, List.of("OWNER"), true)
            .value();

    mvc.perform(
            get(jobs(orderId))
                .header("X-Tenant", otherSlug)
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(0));
    mvc.perform(
            reprint(orderId)
                .content(KITCHEN_TICKET)
                .header("X-Tenant", otherSlug)
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)))
        .andExpect(status().isNotFound());
  }

  @Test
  void testPrint_onPrinterAtTheLocation_isAccepted() throws Exception {
    UUID printerId = savePrinter();

    inOneTransaction(() -> {
      mvc.perform(as("OWNER", post(testPrint(printerId)).contentType(MediaType.APPLICATION_JSON)))
          .andExpect(status().isAccepted());

      assertThat(scheduled("test:%s:%%".formatted(printerId))).isEqualTo(1);
    });
  }

  @Test
  void testPrint_onAnUnknownPrinter_isNotFound() throws Exception {
    mvc.perform(
            as("OWNER", post(testPrint(UUID.randomUUID())).contentType(MediaType.APPLICATION_JSON)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void testPrint_byStaff_isForbidden() throws Exception {
    mvc.perform(as("STAFF", post(testPrint(savePrinter())).contentType(MediaType.APPLICATION_JSON)))
        .andExpect(status().isForbidden());
  }

  private MockHttpServletRequestBuilder reprint(UUID orderId) {
    return post(jobs(orderId)).contentType(MediaType.APPLICATION_JSON);
  }

  private String jobs(UUID orderId) {
    return "/api/v1/locations/%s/orders/%s/print-jobs".formatted(locationId, orderId);
  }

  private String testPrint(UUID printerId) {
    return "/api/v1/locations/%s/printers/%s/test-print".formatted(locationId, printerId);
  }

  /**
   * Runs the request and the look at its task in one transaction. The task runner sees the task
   * only once that commits, so it can't run and remove it before it is counted.
   */
  @SuppressWarnings("try") // The tenant scope is only closed, never read.
  private void inOneTransaction(ThrowingRunnable action) {
    try (TenantContext.Scope tenant = TenantContext.open(tenantId)) {
      new TransactionTemplate(transactions)
          .executeWithoutResult(status -> {
            try {
              action.run();
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          });
    }
  }

  /** A request whose checked exceptions the caller doesn't handle. */
  @FunctionalInterface
  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  private UUID savePrinter() {
    return savePrinter("KITCHEN");
  }

  private UUID savePrinter(String role) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at)
            values (:id, :tenantId, :locationId, :cpuId, 'Kitchen', :role, now())
            """)
        .param("id", id)
        .param("tenantId", tenantId)
        .param("locationId", locationId)
        .param("cpuId", id.toString().replace("-", "").substring(0, 12))
        .param("role", role)
        .update();
    return id;
  }

  private void saveJob(
      UUID orderId,
      String document,
      String reason,
      UUID requestedBy,
      String outcome,
      String createdAt) {
    jdbc.sql(
            """
            insert into print_jobs (id, tenant_id, location_id, order_id, printer_id, printer_name,
                                    document, reason, requested_by, outcome, created_at)
            values (:id, :tenantId, :locationId, :orderId, :printerId, 'Kitchen', :document,
                    :reason, :requestedBy, :outcome, :createdAt)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenantId)
        .param("locationId", locationId)
        .param("orderId", orderId)
        .param("printerId", UUID.randomUUID())
        .param("document", document)
        .param("reason", reason)
        .param("requestedBy", requestedBy)
        .param("outcome", outcome)
        .param("createdAt", OffsetDateTime.ofInstant(Instant.parse(createdAt), ZoneOffset.UTC))
        .update();
  }

  private int scheduled(String instancePattern) {
    return jdbc.sql(
            "select count(*) from scheduled_tasks where task_name = 'printing-print'"
                + " and task_instance like ?")
        .param(instancePattern)
        .query(Integer.class)
        .single();
  }

  private int audited(String action, UUID targetId) {
    return jdbc.sql("select count(*) from audit_events where action = ? and target_id = ?")
        .params(action, targetId.toString())
        .query(Integer.class)
        .single();
  }

  private MockHttpServletRequestBuilder as(String role, MockHttpServletRequestBuilder request) {
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, UUID.randomUUID(), tenantId, List.of(role), true)
            .value();
    return request
        .header("X-Tenant", slug)
        .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token));
  }
}
