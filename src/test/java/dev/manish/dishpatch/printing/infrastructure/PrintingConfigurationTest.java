package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PrintingConfigurationTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withBean(PrinterSightings.class, () -> mock(PrinterSightings.class))
          .withUserConfiguration(PrintingConfiguration.class);

  @Test
  void context_printingOff_createsNoBrokerConnection() {
    runner.run(context -> {
      assertThat(context).hasSingleBean(PrintingSettings.class);
      assertThat(context).doesNotHaveBean(MqttPrinterConnection.class);
    });
  }

  @Test
  void context_printingOn_createsTheBrokerConnection() {
    runner
        .withPropertyValues(
            "dishpatch.printing.enabled=true",
            "dishpatch.printing.host=localhost",
            "dishpatch.printing.port=1",
            "dishpatch.printing.tls=false",
            "dishpatch.printing.username=worker",
            "dishpatch.printing.password=" + TestData.password())
        .run(context -> assertThat(context).hasSingleBean(MqttPrinterConnection.class));
  }

  @Test
  void context_invalidReplyTopic_failsToStart() {
    runner
        .withPropertyValues("dishpatch.printing.reply-topic=replies/#")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class));
  }
}
