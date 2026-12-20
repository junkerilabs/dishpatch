package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.AuditEntry.RequestDetails;
import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;

class AuditEntryTest {

  @Test
  void requestDetails_dropBlankValues_andCutLongOnes() {
    RequestDetails details = new RequestDetails(" ", "a".repeat(600), "r".repeat(150));

    assertThat(details.clientIp()).isNull();
    assertThat(details.userAgent()).hasSize(500);
    assertThat(details.requestId()).hasSize(100);
  }

  @Test
  void requestDetails_keepShortValuesAsTheyAre() {
    String clientIp = TestData.ipv4();
    RequestDetails details = new RequestDetails(clientIp, "Browser/1.0", "req-1");

    assertThat(details.clientIp()).isEqualTo(clientIp);
    assertThat(details.userAgent()).isEqualTo("Browser/1.0");
    assertThat(details.requestId()).isEqualTo("req-1");
  }
}
