package dev.manish.dishpatch.load;

import static io.gatling.javaapi.core.CoreDsl.slo;

import io.gatling.javaapi.core.Slo;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Turns budgets.properties into Gatling SLOs, so a missed budget fails the run. */
final class Budgets {

  private static final String RESOURCE = "/budgets.properties";
  private static final String P95 = ".p95";
  private static final String P99 = ".p99";

  private Budgets() {}

  /**
   * One SLO per budget, plus the error rate and a throughput floor for the whole run.
   *
   * @param expectedRequestsPerSecond the mean request rate the workload should reach
   */
  static List<Slo> slos(double expectedRequestsPerSecond) {
    Properties budgets = load();
    List<Slo> slos = new ArrayList<>();
    slos.add(
        slo.requests()
            .errorRatio()
            .lte(Double.parseDouble(budgets.getProperty("errors.max-percent"))));
    // Requests are generated at the workload's rate, so the server falling behind shows up as a
    // lower rate: allow 10% for pauses and rounding.
    slos.add(slo.requests().throughput().gte(expectedRequestsPerSecond * 0.9));
    for (String key : budgets.stringPropertyNames()) {
      if (key.endsWith(P95)) {
        slos.add(percentile(key, P95, 95.0, budgets));
      } else if (key.endsWith(P99)) {
        slos.add(percentile(key, P99, 99.0, budgets));
      }
    }
    return slos;
  }

  private static Slo percentile(String key, String suffix, double percentile, Properties budgets) {
    String request = key.substring(0, key.length() - suffix.length());
    int limitMillis = Integer.parseInt(budgets.getProperty(key));
    return slo.request(request).responseTime().percentile(percentile).lte(limitMillis);
  }

  private static Properties load() {
    try (InputStream in = Budgets.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("%s is missing".formatted(RESOURCE));
      }
      Properties budgets = new Properties();
      budgets.load(in);
      return budgets;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
