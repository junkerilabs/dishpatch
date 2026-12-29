package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.Device;
import dev.manish.dishpatch.identity.domain.StaffSignInSettings;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The parts of till PINs that need no database. The rest is in StaffPinE2eIT. */
// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class StaffPinsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final Duration WINDOW = Duration.ofMinutes(15);

  @ParameterizedTest
  @ValueSource(strings = {"0000", "777777", "1234", "456789", "9876", "3210"})
  void repeatedDigitsAndRuns_areEasyToGuess(String pin) {
    assertThat(StaffPins.isEasyToGuess(pin)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"4071", "1235", "1122", "2468", "1243", "925813"})
  void otherDigits_areNot(String pin) {
    assertThat(StaffPins.isEasyToGuess(pin)).isFalse();
  }

  @Test
  void wrongPins_countTogether_onlyWithinTheWindow() {
    Device till =
        new Device(UUID.randomUUID(), "Front", DeviceKind.TILL, "0".repeat(64), mock(User.class));
    assertThat(till.countWrongPin(NOW, WINDOW, 3)).isEqualTo(2);
    assertThat(till.countWrongPin(NOW.plus(WINDOW).minusMillis(1), WINDOW, 3)).isEqualTo(1);

    Instant later = NOW.plus(WINDOW);
    assertThat(till.countWrongPin(later, WINDOW, 3)).isEqualTo(2);
    assertThat(till.countWrongPin(later, WINDOW, 3)).isEqualTo(1);
    assertThat(till.getPinLockedAt()).isEmpty();
    assertThat(till.countWrongPin(later, WINDOW, 3)).isZero();
    assertThat(till.getPinLockedAt()).contains(later);

    till.unlockPins();
    assertThat(till.getPinLockedAt()).isEmpty();
    assertThat(till.countWrongPin(later, WINDOW, 3)).isEqualTo(2);
  }

  /** The PINs people chose go on working after the encryption key is rotated. */
  @Test
  void keyRotation_movesTheRestaurantsKey_andHashesStayTheSame() {
    String oldKeyset = ThrowawayKeysets.generate();
    SecretCipher rotated = ThrowawayKeysets.cipher(ThrowawayKeysets.rotate(oldKeyset));
    StaffSignInSettings settings = new StaffSignInSettings();
    StaffSignInSettingsRepository repository = mock();
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      String hash = new PinHasher(repository, ThrowawayKeysets.cipher(oldKeyset)).hash("4071");
      PinHasher after = new PinHasher(repository, rotated);

      assertThat(hash).matches("[0-9a-f]{64}");
      assertThat(after.moveToPrimaryKey()).isEqualTo(1);
      assertThat(after.moveToPrimaryKey()).isZero();
      assertThat(rotated.isOnPrimaryKey(settings.getPinKeyCiphertext().orElseThrow())).isTrue();
      assertThat(after.hash("4071")).isEqualTo(hash);
      assertThat(after.hash("4072")).isNotEqualTo(hash);
    }
  }
}
