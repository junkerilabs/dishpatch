package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoyaltySettingsTest {

  private static final UUID DOWNTOWN = UUID.randomUUID();
  private static final UUID UPTOWN = UUID.randomUUID();

  @Test
  void defaults_areOffWithNoBonusAndEveryLocation() {
    LoyaltySettings settings = LoyaltySettings.defaults();

    assertThat(settings.isEnabled()).isFalse();
    assertThat(settings.getSignupBonus()).isZero();
    assertThat(settings.terms()).isEqualTo(ProgramTerms.DEFAULTS);
    assertThat(settings.locationIds()).isEmpty();
    assertThat(settings.runsAt(DOWNTOWN)).isFalse();
  }

  @Test
  void replace_setsEverythingAndLimitsTheProgramToTheLocations() {
    LoyaltySettings settings = LoyaltySettings.defaults();

    settings.replace(true, 50, ProgramTerms.DEFAULTS, Set.of(DOWNTOWN));

    assertThat(settings.isEnabled()).isTrue();
    assertThat(settings.getSignupBonus()).isEqualTo(50);
    assertThat(settings.locationIds()).containsExactly(DOWNTOWN);
    assertThat(settings.runsAt(DOWNTOWN)).isTrue();
    assertThat(settings.runsAt(UPTOWN)).isFalse();
  }

  @Test
  void replace_withNoLocations_runsEverywhere() {
    LoyaltySettings settings = LoyaltySettings.defaults();
    settings.replace(true, 0, ProgramTerms.DEFAULTS, Set.of(DOWNTOWN));

    settings.replace(true, 0, ProgramTerms.DEFAULTS, Set.of());

    assertThat(settings.locationIds()).isEmpty();
    assertThat(settings.runsAt(UPTOWN)).isTrue();
  }

  @Test
  void replace_keepsLocationsThatStayAndSwapsTheOthers() {
    LoyaltySettings settings = LoyaltySettings.defaults();
    settings.replace(true, 0, ProgramTerms.DEFAULTS, Set.of(DOWNTOWN));

    settings.replace(true, 0, ProgramTerms.DEFAULTS, Set.of(DOWNTOWN, UPTOWN));
    settings.replace(true, 0, ProgramTerms.DEFAULTS, Set.of(UPTOWN));

    assertThat(settings.locationIds()).containsExactly(UPTOWN);
  }

  @Test
  void replace_negativeSignupBonus_isRefused() {
    LoyaltySettings settings = LoyaltySettings.defaults();

    assertThatThrownBy(() -> settings.replace(true, -1, ProgramTerms.DEFAULTS, Set.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
