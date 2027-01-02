package dev.manish.dishpatch.menu;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What a spice level starts with, and how spicy a dish with a choice or a note is. */
class SpiceChoicesTest {

  private static final UUID MILD = UUID.randomUUID();
  private static final UUID MEDIUM = UUID.randomUUID();
  private static final UUID HOT = UUID.randomUUID();
  private static final UUID OLD = UUID.randomUUID();

  private static final SpiceChoices MENU =
      SpiceChoices.of(
          List.of(
              new SpiceChoices.Choice(MILD, "Mild", 0, true),
              new SpiceChoices.Choice(MEDIUM, "Medium", 1, true),
              new SpiceChoices.Choice(HOT, "Hot", 2, true),
              new SpiceChoices.Choice(OLD, "Nepali hot", 3, false)));

  @ParameterizedTest
  @CsvSource({
    "Spice level, Mild, 0",
    "Spice level, Regular, 0",
    "Spice level, medium, 1",
    "Spice level, Spicy, 2",
    "Spice level, Very  Spicy, 3",
    "Spice level, HOT, 3",
    "Spice level, Very hot, 3",
    "Spice level, Extra hot, 3",
    "Spice level, Not hot, 0",
    // The group's choices say it where its name doesn't.
    "How do you like it?, Hot, 3",
  })
  void spiceGroup_startsWithWhatItsNamesUsuallyMean(String group, String choice, int level) {
    assertThat(SpiceLevel.startOf(group, List.of("Mild", choice), choice)).isEqualTo(level);
  }

  @Test
  void otherGroup_startsWithNone() {
    assertThat(SpiceLevel.startOf("Size", List.of("Small", "Regular", "Medium"), "Medium"))
        .isZero();
    assertThat(SpiceLevel.startOf("Coffee", List.of("Hot", "Iced"), "Hot")).isZero();
  }

  @Test
  void choice_hasItsOwnLevel_alsoOnceItIsOffTheMenu() {
    assertThat(MENU.levelOf(List.of(MILD), "")).isZero();
    assertThat(MENU.levelOf(List.of(HOT), "")).isEqualTo(2);
    assertThat(MENU.levelOf(List.of(OLD), "")).isEqualTo(3);
    assertThat(MENU.levelOf(List.of(UUID.randomUUID()), "")).isZero();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '=',
      value = {
        "Medium = 1",
        "Medium spicy = 1",
        "No onion, very spicy = 3",
        "Spice level: Medium = 1",
        // As this menu has it, not as it usually is.
        "hot = 2",
        "Mild = 0",
        "Not too spicy = 0",
        "No hot sauce please = 0",
        "Nepali hot = 0",
      })
  void note_countsWhereTheLevelStandsByItself(String note, int level) {
    assertThat(MENU.levelOf(List.of(), note)).isEqualTo(level);
  }

  @Test
  void menuWithoutChilis_hasNoneForNotesEither() {
    assertThat(SpiceChoices.of(List.of()).levelOf(List.of(HOT), "Very hot")).isZero();
  }
}
