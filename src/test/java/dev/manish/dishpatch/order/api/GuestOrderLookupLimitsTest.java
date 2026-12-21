package dev.manish.dishpatch.order.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.RateLimitProperties;
import dev.manish.dishpatch.shared.security.RateLimitProperties.Policy;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;

/**
 * The shipped configuration rate limits both guest lookups (KAN-208), so wrong number and email
 * pairs cannot be guessed at speed. How a policy is applied is tested in RateLimitIT.
 */
class GuestOrderLookupLimitsTest {

  @Test
  void bothGuestLookups_areRateLimitedByDefault() {
    YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yml"));
    List<Policy> policies =
        Binder.get(shipped(yaml))
            .bind("dishpatch.rate-limit", RateLimitProperties.class)
            .get()
            .policies();

    assertThat(policies)
        .anySatisfy(policy -> {
          assertThat(policy.method()).isEqualTo(HttpMethod.POST);
          assertThat(policy.path()).isEqualTo(GuestOrderController.PATH);
          assertThat(policy.capacity()).isEqualTo(10);
          assertThat(policy.period()).isEqualTo(Duration.ofMinutes(15));
        })
        .anySatisfy(policy -> {
          assertThat(policy.method()).isEqualTo(HttpMethod.GET);
          assertThat(policy.path()).isEqualTo("%s/*".formatted(GuestOrderController.PATH));
        });
  }

  private static StandardEnvironment shipped(YamlPropertiesFactoryBean yaml) {
    // Only the file's own defaults, whatever this machine's environment variables say.
    StandardEnvironment environment = new StandardEnvironment();
    environment
        .getPropertySources()
        .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
    environment
        .getPropertySources()
        .addFirst(new PropertiesPropertySource("shipped", yaml.getObject()));
    return environment;
  }
}
