package dev.manish.dishpatch.delivery.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.location.IntegrationConnectionCheck.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DoorDashConnectionCheckTest {

  private final IntegrationCredentials credentials =
      new IntegrationCredentials(
          UUID.randomUUID(), IntegrationProvider.DOORDASH, Map.of(), Map.of());
  private final DoorDashDrive doorDash = mock();
  private final DoorDashConnectionCheck check = new DoorDashConnectionCheck(doorDash);

  @Test
  void check_unknownDelivery_meansTheKeyWorks() {
    given(doorDash.find(eq(credentials), anyString())).willReturn(Optional.empty());

    assertThat(check.provider()).isEqualTo(IntegrationProvider.DOORDASH);
    assertThat(check.check(credentials).connected()).isTrue();
  }

  @Test
  void check_refusedKey_saysWhatToLookAt() {
    given(doorDash.find(eq(credentials), anyString()))
        .willThrow(new DoorDashException.Refused(Refusal.CREDENTIALS, "expired"));

    ConnectionResult result = check.check(credentials);

    assertThat(result.connected()).isFalse();
    assertThat(result.detail()).contains("access key").doesNotContain("expired");
  }

  @Test
  void check_otherRefusalOrOutage_doesNotBlameTheKey() {
    given(doorDash.find(eq(credentials), anyString()))
        .willThrow(new DoorDashException.Refused(Refusal.INVALID, ""))
        .willThrow(new DoorDashException.Unavailable("DoorDash answered 503"));

    assertThat(check.check(credentials).detail()).contains("refused the check");
    assertThat(check.check(credentials).detail()).contains("did not answer");
  }
}
