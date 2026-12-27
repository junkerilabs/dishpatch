package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Period;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Archiving is off until a period is set, and a period too short to be meant stops the start. */
class RecordArchivePropertiesTest {

  private final ApplicationContextRunner application =
      new ApplicationContextRunner().withUserConfiguration(Settings.class);

  @Test
  void noPeriodSet_archivesNothing() {
    application
        .withPropertyValues(
            "dishpatch.archive.orders-after=",
            "dishpatch.archive.audit-events-after=",
            "dishpatch.archive.integration-events-after=")
        .run(started ->
            assertThat(started.getBean(RecordArchiveProperties.class))
                .isEqualTo(
                    new RecordArchiveProperties(null, null, null, false, Duration.ofDays(30))));
  }

  @Test
  void periodsAreReadInYearsOrMonths() {
    application
        .withPropertyValues(
            "dishpatch.archive.orders-after=7y", "dishpatch.archive.audit-events-after=18m")
        .run(started -> {
          RecordArchiveProperties properties = started.getBean(RecordArchiveProperties.class);
          assertThat(properties.ordersAfter()).isEqualTo(Period.ofYears(7));
          assertThat(properties.auditEventsAfter()).isEqualTo(Period.ofMonths(18));
        });
  }

  @ParameterizedTest
  @CsvSource({
    "orders-after, 47m",
    "orders-after, 2000d",
    "orders-after, -7y",
    "audit-events-after, 11m",
    "integration-events-after, 0d"
  })
  void tooShortPeriod_stopsTheStart(String setting, String value) {
    application
        .withPropertyValues("dishpatch.archive.%s=%s".formatted(setting, value))
        .run(started -> assertThat(started).getFailure().rootCause().hasMessageContaining(setting));
  }

  @Test
  void refusalNamesTheShortestPeriod() {
    Period threeYears = Period.ofYears(3);
    Duration month = Duration.ofDays(30);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> new RecordArchiveProperties(threeYears, null, null, false, month))
        .withMessageContaining("orders-after must be at least 4y");
  }

  @EnableConfigurationProperties(RecordArchiveProperties.class)
  static class Settings {}
}
