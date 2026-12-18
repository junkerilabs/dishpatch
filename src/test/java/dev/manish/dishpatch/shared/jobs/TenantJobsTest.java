package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;

class TenantJobsTest {

  private final UUID first = UUID.randomUUID();
  private final UUID second = UUID.randomUUID();
  private final UUID third = UUID.randomUUID();

  /** Two pages: the first two tenants, then the third. */
  private final ActiveTenantIds twoPages =
      position ->
          position.isInitial()
              ? Window.from(List.of(first, second), ScrollPosition::offset, true)
              : Window.from(List.of(third), ScrollPosition::offset, false);

  private final TenantJobs tenantJobs = new TenantJobs(twoPages);

  @Test
  void forEachActiveTenant_bindsEachTenantInTurn_acrossPages() {
    List<UUID> bound = new ArrayList<>();
    List<String> logged = new ArrayList<>();

    TenantJobs.Summary summary =
        tenantJobs.forEachActiveTenant(
            "test-job",
            tenantId -> {
              bound.add(TenantContext.require());
              logged.add(MDC.get(LogFields.TENANT_ID));
            });

    assertThat(bound).containsExactly(first, second, third);
    assertThat(logged).containsExactly(first.toString(), second.toString(), third.toString());
    assertThat(summary).isEqualTo(new TenantJobs.Summary(3, 0));
    assertThat(TenantContext.current()).isEmpty();
    assertThat(MDC.get(LogFields.TENANT_ID)).isNull();
  }

  @Test
  void forEachActiveTenant_oneTenantFails_runsTheRestInTheirOwnTenant() {
    List<UUID> boundAfterFailure = new ArrayList<>();

    TenantJobs.Summary summary =
        tenantJobs.forEachActiveTenant(
            "test-job",
            tenantId -> {
              if (tenantId.equals(first)) {
                throw new IllegalStateException("Simulated failure");
              }
              boundAfterFailure.add(TenantContext.require());
            });

    assertThat(boundAfterFailure).containsExactly(second, third);
    assertThat(summary).isEqualTo(new TenantJobs.Summary(2, 1));
    assertThat(TenantContext.current()).isEmpty();
  }

  @Test
  void forEachActiveTenant_oneTenantFails_logsWhichTenantFailed() {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    Logger logger = (Logger) LoggerFactory.getLogger(TenantJobs.class);
    appender.start();
    logger.addAppender(appender);
    try {
      tenantJobs.forEachActiveTenant(
          "test-job",
          tenantId -> {
            if (tenantId.equals(second)) {
              throw new IllegalStateException("Simulated failure");
            }
          });
    } finally {
      logger.detachAppender(appender);
    }

    assertThat(appender.list)
        .filteredOn(event -> event.getLevel() == Level.ERROR)
        .singleElement()
        .satisfies(event ->
            assertThat(event.getKeyValuePairs())
                .anySatisfy(pair -> {
                  assertThat(pair.key).isEqualTo(LogFields.TENANT_ID);
                  assertThat(pair.value).isEqualTo(second);
                }));
  }

  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  @Test
  void forEachActiveTenant_insideAnotherTenant_restoresItAfterwards() {
    UUID outer = UUID.randomUUID();

    try (TenantContext.Scope scope = TenantContext.open(outer)) {
      tenantJobs.forEachActiveTenant("test-job", tenantId -> {});

      assertThat(TenantContext.current()).contains(outer);
    }
  }
}
