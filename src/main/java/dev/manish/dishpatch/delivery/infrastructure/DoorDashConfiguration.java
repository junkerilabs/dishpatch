package dev.manish.dishpatch.delivery.infrastructure;

import dev.manish.dishpatch.location.IntegrationConnectionCheck;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/** Wires the DoorDash Drive client. It needs no setting: each location brings its own keys. */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "doordash", types = DoorDashClient.class)
class DoorDashConfiguration {

  /**
   * The Drive client, with retries for reads.
   *
   * @param client calls DoorDash
   * @param clock dates the tokens
   * @return the client
   */
  @Bean
  DoorDashDrive doorDashDrive(DoorDashClient client, Clock clock) {
    return new DoorDashDrive(client, new DoorDashTokens(clock));
  }

  /**
   * The check behind the settings screen's "test connection".
   *
   * @param doorDash the Drive client
   * @return the check
   */
  @Bean
  IntegrationConnectionCheck doorDashConnectionCheck(DoorDashDrive doorDash) {
    return new DoorDashConnectionCheck(doorDash);
  }
}
