package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The day's sales on paper, from a shift that ends to the printer (KAN-496, KAN-509). */
@Testcontainers
class DaySalesPrintE2eIT extends TillE2eTest {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private static final Duration PATIENCE = Duration.ofSeconds(30);
  private static final String EMPLOYEE_PIN = "6293";

  @DynamicPropertySource
  static void printing(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.printing.enabled", () -> "true");
    registry.add("dishpatch.printing.host", BROKER::getHost);
    registry.add("dishpatch.printing.port", () -> BROKER.getMappedPort(1883));
    registry.add("dishpatch.printing.tls", () -> "false");
    registry.add("dishpatch.printing.username", () -> MosquittoContainer.WORKER);
    registry.add("dishpatch.printing.password", () -> MosquittoContainer.WORKER_PASSWORD);
  }

  @Test
  void employeesCashTips_areOnThePage_besideTheTipsOnTheirOrders() {
    receiptPrinter();
    employee("Ana Lopez", EMPLOYEE_PIN);
    ApiSession ana = onTill(till, EMPLOYEE_PIN);
    payCard(ana, takeOrder(ana), "6.40", "1.50");
    clockWithTips(ana, "12.50");

    try (FakePrinter paper = printer()) {
      for (ApiSession asking : List.of(manager, ana)) {
        int before = paper.jobs().size();
        asking
            .post("/api/v1/locations/%s/day-sales/print-jobs".formatted(location), null)
            .expectStatus()
            .isAccepted();
        await().atMost(PATIENCE).until(() -> paper.jobs().size() > before);
        String page =
            new String(
                HexFormat.of().parseHex(paper.jobs().getLast().contentHex()),
                StandardCharsets.US_ASCII);
        assertThat(page)
            .contains("Tips by person", "Ana Lopez", "$1.50 by card, $12.50 in cash", "$14.00");
      }
    }
  }

  private static FakePrinter printer() {
    String cpuId = MosquittoContainer.PRINTER;
    return new FakePrinter(
        BROKER,
        cpuId,
        (number, ticket) ->
            List.of(
                "3;[%s];9800;%s-Received".formatted(cpuId, ticket),
                "4;[%s];9800;%s".formatted(cpuId, ticket)));
  }

  private void receiptPrinter() {
    schemaOwner
        .jdbc()
        .sql("update printers set claimed_at = null where cpu_id = ?")
        .param(MosquittoContainer.PRINTER)
        .update();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at)
            values (?, ?, ?, ?, 'Counter', 'RECEIPT', now())
            """)
        .params(UUID.randomUUID(), tenant.getId(), location, MosquittoContainer.PRINTER)
        .update();
  }
}
