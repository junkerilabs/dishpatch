package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

class StripeEventRetentionTest {

  @Test
  void expire_emptiesPayloadsOlderThanTheRetention() {
    TenantJdbc jdbc = mock(TenantJdbc.class);
    JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
    when(jdbc.acrossTenants(anyString())).thenReturn(statement);
    when(statement.param(anyString(), any())).thenReturn(statement);
    when(statement.update()).thenReturn(3);
    Instant now = Instant.parse("2027-03-15T16:00:00Z");

    int emptied =
        StripeEventRetention.expire(
            jdbc,
            new StripeEventRetentionProperties(Duration.ofDays(90)),
            Clock.fixed(now, ZoneOffset.UTC));

    assertThat(emptied).isEqualTo(3);
    ArgumentCaptor<Object> cutoff = ArgumentCaptor.forClass(Object.class);
    verify(statement).param(org.mockito.ArgumentMatchers.eq("cutoff"), cutoff.capture());
    assertThat(cutoff.getValue())
        .isEqualTo(OffsetDateTime.ofInstant(now.minus(Duration.ofDays(90)), ZoneOffset.UTC));
  }

  @Test
  void expire_keepsBatchingUntilPartialBatch() {
    TenantJdbc jdbc = mock(TenantJdbc.class);
    JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
    when(jdbc.acrossTenants(anyString())).thenReturn(statement);
    when(statement.param(anyString(), any())).thenReturn(statement);
    when(statement.update()).thenReturn(StripeEventRetention.BATCH_SIZE, 7);

    int emptied =
        StripeEventRetention.expire(
            jdbc,
            new StripeEventRetentionProperties(Duration.ofDays(90)),
            Clock.fixed(Instant.parse("2027-03-15T16:00:00Z"), ZoneOffset.UTC));

    assertThat(emptied).isEqualTo(StripeEventRetention.BATCH_SIZE + 7);
  }

  @Test
  void properties_bindWithTheNinetyDayDefault() {
    new ApplicationContextRunner()
        .withUserConfiguration(RetentionConfig.class)
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(StripeEventRetentionProperties.class).retention())
              .isEqualTo(Duration.ofDays(90));
        });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(StripeEventRetentionProperties.class)
  static class RetentionConfig {}
}
