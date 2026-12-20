package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** With printing turned on, the whole application wires the print service to a live broker. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Testcontainers
class PrintingWiringIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  @Autowired private ApplicationContext context;

  @DynamicPropertySource
  static void printing(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.printing.enabled", () -> "true");
    registry.add("dishpatch.printing.host", BROKER::getHost);
    registry.add("dishpatch.printing.port", () -> BROKER.getMappedPort(1883));
    registry.add("dishpatch.printing.tls", () -> "false");
    registry.add("dishpatch.printing.username", () -> MosquittoContainer.WORKER);
    registry.add("dishpatch.printing.password", () -> MosquittoContainer.WORKER_PASSWORD);
  }

  @Test
  void printingOn_createsThePrintServiceAndConnectsToTheBroker() {
    assertThat(context.getBeansOfType(PrintJobs.class)).hasSize(1);
    MqttPrinterConnection connection = context.getBean(MqttPrinterConnection.class);
    await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);
  }
}
