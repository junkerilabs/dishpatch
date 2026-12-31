package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The ids at the end of a task are of one type, so a swap would compile and print another page. */
class PrintTaskTest {

  private static final Instant NOW = Instant.parse("2026-12-20T01:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final UUID staff = UUID.randomUUID();
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void drawerReport_namesItsDrawerSession_andNoStation() {
    UUID session = UUID.randomUUID();

    PrintTask task = PrintTask.drawerReport(location, session, staff, NOW);

    assertThat(task.document()).isEqualTo(PrintDocument.DRAWER_REPORT);
    assertThat(task.drawerSessionId()).isEqualTo(session);
    assertThat(task.stationId()).isNull();
    assertThat(task.orderId()).isNull();
  }

  @Test
  void reprintStation_namesItsStation_andNoDrawerSession() {
    UUID order = UUID.randomUUID();
    UUID station = UUID.randomUUID();

    PrintTask task = PrintTask.reprintStation(location, order, station, staff, NOW);

    assertThat(task.document()).isEqualTo(PrintDocument.KITCHEN_TICKET);
    assertThat(task.orderId()).isEqualTo(order);
    assertThat(task.stationId()).isEqualTo(station);
    assertThat(task.drawerSessionId()).isNull();
  }

  @Test
  void everyOtherTask_namesNeither() {
    UUID id = UUID.randomUUID();

    assertThat(
            new PrintTask[] {
              PrintTask.automatic(location, id, NOW),
              PrintTask.reprint(location, id, PrintDocument.KITCHEN_TICKET, staff, NOW),
              PrintTask.test(location, id, staff, NOW),
              PrintTask.claimCode(location, id, staff, NOW),
              PrintTask.openDrawer(location, id, NOW)
            })
        .allSatisfy(task -> {
          assertThat(task.stationId()).isNull();
          assertThat(task.drawerSessionId()).isNull();
        });
  }
}
