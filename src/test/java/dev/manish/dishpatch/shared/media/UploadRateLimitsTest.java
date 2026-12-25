package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.RateLimitProperties;
import dev.manish.dishpatch.shared.security.RateLimitProperties.Policy;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
 * Asking for a picture upload is rate limited in the shipped configuration, whatever the picture is
 * of (KAN-281). How a policy is applied is tested in RateLimitIT.
 */
class UploadRateLimitsTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/menu/items/7/image-uploads",
        "/api/v1/admin/locations/7/image-uploads",
        "/api/v1/admin/locations/7/announcements/8/image-uploads",
        "/api/v1/admin/branding/logo-uploads",
        "/api/v1/admin/site-design/image-uploads",
        "/api/v1/platform/tenants/7/branding/logo-uploads"
      })
  void askingForAnUpload_isLimitedPerHour(String path) throws IOException {
    assertThat(shippedPolicies())
        .filteredOn(policy ->
            policy.method().equals(HttpMethod.POST)
                && PathPatternParser.defaultInstance
                    .parse(policy.path())
                    .matches(PathContainer.parsePath(path)))
        .singleElement()
        .satisfies(policy -> {
          assertThat(policy.capacity()).isEqualTo(300);
          assertThat(policy.period()).isEqualTo(Duration.ofHours(1));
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
}
