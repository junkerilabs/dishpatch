package dev.manish.dishpatch.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.github.kagkarlsson.scheduler.stats.MicrometerStatsRegistry;
import com.github.kagkarlsson.scheduler.stats.StatsRegistry;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The meters Spring Boot and the libraries record for us, with the tags, histogram and series
 * limits from application.yml (KAN-169). The environment tag and the export switch are pinned so
 * that variables set in the shell or on a CI runner can't change the result.
 */
@SpringBootTest(properties = {"DEPLOY_ENVIRONMENT=local", "OTLP_METRICS_ENABLED=false"})
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class MetricsIT {

  @Autowired private MockMvc mvc;
  @Autowired private MeterRegistry meters;
  @Autowired private StatsRegistry taskStats;
  @Autowired private ApplicationContext context;
  @Autowired private DataSource dataSource;
  @Autowired private List<MeterFilter> filters;

  @Test
  void request_isTimedByRouteWithCommonTagsAndHistogram() throws Exception {
    String slug = "m-" + UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), slug, slug)
        .update();
    mvc.perform(get("/api/v1/auth/csrf").header("X-Tenant", slug));

    Timer requests = meters.find("http.server.requests").tag("uri", "/api/v1/auth/csrf").timer();

    assertThat(requests).isNotNull();
    assertThat(requests.getId().getTag("application")).isEqualTo("dishpatch");
    assertThat(requests.getId().getTag("environment")).isEqualTo("local");
    assertThat(distributionFor(requests.getId()).isPercentileHistogram()).isTrue();
  }

  @Test
  void unmatchedPaths_neverBecomeTagValues() throws Exception {
    String path = "/api/v1/nothing-here-" + UUID.randomUUID();
    mvc.perform(get(path));

    List<String> uris =
        meters.find("http.server.requests").meters().stream()
            .map(meter -> meter.getId().getTag("uri"))
            .toList();
    assertThat(uris).contains("UNKNOWN").doesNotContain(path);
  }

  @Test
  void connectionPoolJvmAndBackgroundTasks_areMeasured() {
    assertThat(meters.find("hikaricp.connections.active").meters()).isNotEmpty();
    assertThat(meters.find("jvm.memory.used").meters()).isNotEmpty();
    assertThat(taskStats).isInstanceOf(MicrometerStatsRegistry.class);
    assertThat(meters.find("dbscheduler_task_completions").meters()).isNotEmpty();
  }

  @Test
  void otlpExport_isOffUntilServiceIsConfigured() {
    assertThat(context.getBeanProvider(OtlpMeterRegistry.class).getIfAvailable()).isNull();
    assertThat(meters.getMeters()).extracting(Meter::getId).isNotEmpty();
  }

  /** The histogram settings the application's meter filters give a meter. */
  private DistributionStatisticConfig distributionFor(Meter.Id id) {
    DistributionStatisticConfig config = DistributionStatisticConfig.NONE;
    for (MeterFilter filter : filters) {
      DistributionStatisticConfig changed = filter.configure(id, config);
      if (changed != null) {
        config = changed;
      }
    }
    return config;
  }
}
