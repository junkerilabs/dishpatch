package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class PlatformNetworkWarningTest {

  @Test
  void noAllowedNetworks_warnsThatOperatorRoutesAreOpen(CapturedOutput output) {
    new PlatformNetworkWarning(new PlatformAccessProperties(List.of())).onApplicationEvent(null);

    assertThat(output).contains("PLATFORM_ALLOWED_NETWORKS is empty");
  }

  @Test
  void allowedNetworks_noWarning(CapturedOutput output) {
    new PlatformNetworkWarning(
            new PlatformAccessProperties(List.of("%s/32".formatted(TestData.ipv4()))))
        .onApplicationEvent(null);

    assertThat(output).doesNotContain("PLATFORM_ALLOWED_NETWORKS");
  }
}
