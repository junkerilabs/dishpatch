package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.platform.domain.TenantDomain.RecordLoss;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantDomainTest {

  @ParameterizedTest
  @CsvSource({
    "' Order.PastaPalace.COM ', order.pastapalace.com",
    "pastapalace.com., pastapalace.com",
    "café.example, xn--caf-dma.example",
    "xn--caf-dma.example, xn--caf-dma.example"
  })
  void canonical_validName_isLowerCaseAscii(String typed, String stored) {
    assertThat(TenantDomain.canonical(typed)).contains(stored);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"localhost", "pasta palace.com", "-pasta.com", "pasta_palace.com", "", "a..b"})
  void canonical_notHostName_isEmpty(String typed) {
    assertThat(TenantDomain.canonical(typed)).isEmpty();
  }

  @Test
  void canonical_tooLongForItsVerificationRecord_isEmpty() {
    String label = "a".repeat(56);
    String tooLong = String.join(".", label, label, label, label, "example.com");
    String fits = String.join(".", label, label, label, "example.com");

    assertThat(tooLong).hasSizeBetween(TenantDomain.RECORD_PREFIX.length() + 206, 253);
    assertThat(TenantDomain.canonical(tooLong)).isEmpty();
    assertThat(TenantDomain.canonical(fits)).isPresent();
  }

  @Test
  void canonical_tooLong_isEmpty() {
    String label = "a".repeat(63);
    String name = String.join(".", label, label, label, label, "com");

    assertThat(TenantDomain.canonical(name)).isEmpty();
  }

  @Test
  void recordGoneForTheGracePeriod_endsTheVerification_andComesBackWithIt() {
    TenantDomain domain =
        new TenantDomain(new Tenant("pasta-palace", "Pasta Palace"), "order.pastapalace.com");
    Instant verified = Instant.parse("2027-01-01T00:00:00Z");
    Duration grace = Duration.ofDays(7);
    domain.markVerified(verified);

    Instant gone = verified.plus(Duration.ofDays(30));
    assertThat(domain.recordNotFound(gone, grace)).isEqualTo(RecordLoss.JUST_MISSING);
    assertThat(domain.getRecordMissingSince()).contains(gone);
    assertThat(domain.recordNotFound(gone.plus(grace).minusSeconds(1), grace))
        .isEqualTo(RecordLoss.STILL_MISSING);
    assertThat(domain.getVerifiedAt()).contains(verified);

    assertThat(domain.recordNotFound(gone.plus(grace), grace)).isEqualTo(RecordLoss.UNVERIFIED);
    assertThat(domain.getVerifiedAt()).isEmpty();

    Instant again = gone.plus(Duration.ofDays(8));
    domain.markVerified(again);
    assertThat(domain.getVerifiedAt()).contains(again);
    assertThat(domain.getRecordMissingSince()).isEmpty();
  }

  @Test
  void newDomain_isUnverifiedWithRandomToken() {
    Tenant tenant = new Tenant("pasta-palace", "Pasta Palace");
    TenantDomain first = new TenantDomain(tenant, "order.pastapalace.com");
    TenantDomain second = new TenantDomain(tenant, "order.pastapalace.com");

    assertThat(first.getVerifiedAt()).isEmpty();
    assertThat(first.getRecordName()).isEqualTo("_dishpatch-verification.order.pastapalace.com");
    assertThat(first.getRecordValue()).matches("dishpatch-verification=[0-9a-f]{32}");
    assertThat(first.getRecordValue()).isNotEqualTo(second.getRecordValue());
  }

  @Test
  void isProvedBy_onlyTheExactRecordText() {
    TenantDomain domain =
        new TenantDomain(new Tenant("pasta-palace", "Pasta Palace"), "order.pastapalace.com");

    String value = domain.getRecordValue();
    assertThat(domain.isProvedBy(" %s ".formatted(value))).isTrue();
    assertThat(
            domain.isProvedBy(
                "\"%s\" \"%s\"".formatted(value.substring(0, 10), value.substring(10))))
        .isTrue();
    assertThat(domain.isProvedBy("dishpatch-verification=%s".formatted(TestData.hex(4)))).isFalse();
  }

  @Test
  void markVerified_keepsTheFirstMoment() {
    TenantDomain domain =
        new TenantDomain(new Tenant("pasta-palace", "Pasta Palace"), "order.pastapalace.com");
    Instant first = Instant.parse("2026-12-20T05:00:00Z");

    domain.markVerified(first);
    domain.markVerified(first.plusSeconds(60));

    assertThat(domain.getVerifiedAt()).contains(first);
  }
}
