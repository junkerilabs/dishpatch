package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class GuestNameTest {

  @ParameterizedTest
  @CsvSource(
      quoteCharacter = '`',
      delimiter = '|',
      textBlock =
          """
          Cal [.                  | Cal              |
          Cal [DoorDash]          | Cal              | DoorDash
          [Grubhub] Cal Ray       | Cal Ray          | Grubhub
          Cal (pick up) [VIP]     | Cal              | pick up, VIP
          Cal [Door               | Cal              | Door
          Cal ]                   | Cal              |
          Cal  -  Ray ,           | Cal Ray          |
          * Cal Ray *             | Cal Ray          |
          "Cal"                   | Cal              |
          Kate W.                 | Kate W.          |
          Smith, Leila            | Leila Smith      |
          SMITH, LEILA            | Leila Smith      |
          Sam Lee, Jr.            | Sam Lee Jr.      |
          MARY O'NEIL             | Mary O'Neil      |
          ANNE-MARIE DUBÉ         | Anne-Marie Dubé  |
          JOSÉ ÁLVAREZ            | José Álvarez     |
          AJ                      | AJ               |
          McDonald                | McDonald         |
          leila smith             | leila smith      |
          D’Angelo                | D'Angelo         |
          J.R. Ray                | J.R. Ray         |
          Cal 215-555-0142        | Cal              |
          cal@example.com Ray     | Ray              |
          Table 12                | Table 12         |
          लीला शर्मा                 | लीला शर्मा          |
          王小明                    | 王小明             |
          """)
  void of_keepsTheNameAndNothingElse(String sent, String name, String tag) {
    GuestName read = GuestName.of(sent);

    assertThat(read.name()).contains(name);
    assertThat(read.tag().orElse(null)).isEqualTo(tag);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"[.", "[", ".", "- -", "[]", "()", "215-555-0142", "a@b.example", "🙂", "'"})
  void of_whatHoldsNoName_isGuest(String sent) {
    assertThat(GuestName.of(sent)).isEqualTo(new GuestName(Optional.of("Guest"), Optional.empty()));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void of_nothing_staysNothing(String sent) {
    assertThat(GuestName.of(sent).name()).isEmpty();
  }

  @Test
  void of_itsOwnResult_changesNothing() {
    for (String sent : new String[] {"SMITH, LEILA [VIP]", "Cal [.", "Sam Lee, Jr.", "O'NEIL"}) {
      String once = GuestName.of(sent).name().orElseThrow();
      assertThat(GuestName.of(once).name()).contains(once);
    }
  }
}
