package dev.manish.dishpatch.inquiry.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

class ContactMessageRetentionTest {

  private final ApplicationContextRunner context =
      new ApplicationContextRunner().withUserConfiguration(RetentionConfig.class);

  @Test
  void deleteOld_keepsBatchingUntilPartialBatch() {
    TenantJdbc jdbc = mock(TenantJdbc.class);
    JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
    when(jdbc.acrossTenants(anyString())).thenReturn(statement);
    when(statement.param(anyString(), any())).thenReturn(statement);
    when(statement.update()).thenReturn(ContactMessageRetention.BATCH_SIZE, 7);

    int deleted =
        ContactMessageRetention.deleteOld(
            jdbc, new ContactMessageRetentionProperties(Duration.ofDays(90)), Clock.systemUTC());

    assertThat(deleted).isEqualTo(ContactMessageRetention.BATCH_SIZE + 7);
  }

  @Test
  void retention_isNinetyDays_andNeverLessThanOne() {
    context.run(started ->
        assertThat(started.getBean(ContactMessageRetentionProperties.class).retention())
            .isEqualTo(Duration.ofDays(90)));
    context
        .withPropertyValues("dishpatch.contact-messages.retention=1h")
        .run(started -> assertThat(started).hasFailed());
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(ContactMessageRetentionProperties.class)
  static class RetentionConfig {}
}
