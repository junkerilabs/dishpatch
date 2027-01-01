package dev.manish.dishpatch.platform.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.platform.application.ClientConfig;
import dev.manish.dishpatch.platform.domain.Branding;
import dev.manish.dishpatch.platform.domain.CustomerApp;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The oldest app that still works, as the app reads it (KAN-430). */
class CustomerAppPropertiesTest {

  @Test
  void anOldestVersion_isToldToEveryRestaurantsApp_andNoneIsLeftOut() {
    assertThat(config("").app()).isNull();
    assertThat(config(null).app()).isNull();
    assertThat(config("1.4.0").app().oldestVersion()).isEqualTo("1.4.0");
  }

  private static ClientConfigResponse config(String oldest) {
    return ClientConfigResponse.of(
        new ClientConfig("Momo House", Branding.NONE, CustomerApp.NONE, Map.of()),
        true,
        new CustomerAppProperties(oldest).oldest());
  }
}
