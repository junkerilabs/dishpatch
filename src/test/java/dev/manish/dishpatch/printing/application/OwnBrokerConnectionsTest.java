package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.printing.domain.BrokerServer;
import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.infrastructure.BrokerAddresses;
import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.OwnBrokerSettings;
import dev.manish.dishpatch.printing.infrastructure.PrinterSightings;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What printing does when a location's own broker can't be used (KAN-210); {@code
 * PrinterBrokerE2eIT} covers the ones that work.
 */
class OwnBrokerConnectionsTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final PrintingSettings SETTINGS =
      new PrintingSettings(
          false,
          "",
          8883,
          true,
          "",
          "",
          "PrintSuccess",
          "heartbeat",
          Duration.ofMillis(200),
          1,
          Duration.ofSeconds(90));

  private final MqttPrinterConnection platformConnection = mock(MqttPrinterConnection.class);
  private final TenantJdbc jdbc = mock(TenantJdbc.class);
  private final BrokerPasswords passwords =
      new BrokerPasswords(ThrowawayKeysets.cipher(ThrowawayKeysets.generate()));
  private final OwnBrokerConnections connections =
      new OwnBrokerConnections(
          mock(LocationBrokerRepository.class),
          passwords,
          new BrokerAddresses(new OwnBrokerSettings(false)),
          SETTINGS,
          new PrintJobs(platformConnection, SETTINGS, new SimpleMeterRegistry(), Clock.systemUTC()),
          mock(PrinterSightings.class),
          jdbc,
          Clock.systemUTC());

  /** A ticket is never sent to the platform's broker instead, where the printer isn't. */
  @Test
  void through_brokerOnPrivateAddress_reportsTheJobAsNotReceived() {
    try (TenantContext.Scope tenant = TenantContext.open(UUID.randomUUID())) {
      assertThat(tenant).isNotNull();
      assertNotReceived(passwords.encrypt(TestData.password(), LOCATION));
    }
  }

  @Test
  void through_passwordThatCannotBeRead_reportsTheJobAsNotReceived() {
    try (TenantContext.Scope tenant = TenantContext.open(UUID.randomUUID())) {
      assertThat(tenant).isNotNull();
      assertNotReceived("not a ciphertext");
    }
  }

  @Test
  void check_beforeTheApplicationStarted_doesNothing() {
    connections.check();

    assertThat(connections.isRunning()).isFalse();
    verifyNoInteractions(jdbc);
  }

  private void assertNotReceived(String passwordEncrypted) {
    LocationBroker broker =
        new LocationBroker(
            LOCATION,
            new BrokerServer("10.0.0.1", 8883, true, "coneeko", "PrintSuccess", "heartbeat"),
            passwordEncrypted);

    PrintOutcome outcome = connections.through(broker).print("PrnPRINTER1", new byte[] {1});

    assertThat(outcome).isEqualTo(PrintOutcome.NOT_RECEIVED);
    verifyNoInteractions(platformConnection);
    connections.stop();
  }
}
