package dev.manish.dishpatch.printing.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.RateLimitProperties;
import dev.manish.dishpatch.shared.security.RateLimitProperties.Policy;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Adding a printer prints on it and a claim tries a code, so both are rate limited in the shipped
 * configuration (KAN-269). The integration tests replace the policies to sign in freely, so this
 * reads application.yml itself.
 */
class PrinterRateLimitsTest {

  private static final String PRINTER = "/api/v1/locations/%s/printers/%s";

  @Test
  void addingPrintingAndTryingCodes_areEachLimitedPerHour() throws IOException {
    List<Policy> policies = shippedPolicies();

    assertLimited(policies, HttpMethod.POST, "/api/v1/locations/%s/printers".formatted(id()));
    assertLimited(policies, HttpMethod.POST, PRINTER.formatted(id(), id()) + "/claim-code");
    assertLimited(policies, HttpMethod.POST, PRINTER.formatted(id(), id()) + "/claim");
    assertLimited(policies, HttpMethod.POST, PRINTER.formatted(id(), id()) + "/broker-login");
  }

  /** Each try connects to a server the restaurant names (KAN-210). */
  @Test
  void changingTheBroker_isLimitedPerHour() throws IOException {
    assertLimited(
        shippedPolicies(),
        HttpMethod.PUT,
        "/api/v1/admin/locations/%s/printer-broker".formatted(id()));
  }

  private static void assertLimited(List<Policy> policies, HttpMethod method, String path) {
    assertThat(policies)
        .as(path)
        .anySatisfy(policy -> {
          assertThat(policy.method()).isEqualTo(method);
          assertThat(
                  PathPatternParser.defaultInstance
                      .parse(policy.path())
                      .matches(PathContainer.parsePath(path)))
              .isTrue();
          assertThat(policy.period()).isLessThanOrEqualTo(Duration.ofHours(1));
          assertThat(policy.capacity()).isLessThanOrEqualTo(20);
        });
  }

  private static List<Policy> shippedPolicies() throws IOException {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application.yml", new ClassPathResource("application.yml"));
    return new Binder(
            ConfigurationPropertySources.from(sources),
            new PropertySourcesPlaceholdersResolver(sources))
        .bind("dishpatch.rate-limit", RateLimitProperties.class)
        .get()
        .policies();
  }

  private static String id() {
    return UUID.randomUUID().toString();
  }
}
