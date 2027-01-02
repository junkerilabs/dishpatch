package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Checks that a restaurant's own color becomes the same color in an email as on its website. */
class EmailColorsTest {

  private static final JsonMapper JSON = new JsonMapper();

  /** What the website made of each color in each theme, written by scripts/site-themes.mjs. */
  private final Map<String, List<Shown>> website =
      read("mail/brand-colors.json", new TypeReference<>() {});

  private final Map<String, EmailTheme> themes =
      read("mail/site-themes.json", new TypeReference<>() {});

  @Test
  void withBrand_givesTheWebsitesButtonAndLinkColors_inEveryTheme() {
    assertThat(website.keySet()).isEqualTo(themes.keySet());
    website.forEach((theme, cases) -> {
      EmailColors own = themes.get(theme).colors();
      for (Shown shown : cases) {
        EmailColors colors = shown.brand().isEmpty() ? own : own.withBrand(shown.brand());

        assertThat(new Shown(shown.brand(), colors.pri(), colors.on(), colors.link()))
            .as(theme)
            .isEqualTo(shown);
      }
    });
  }

  @Test
  void everyTextInAnEmail_isReadable_inEveryThemeAndWithAnyBrandColor() {
    website.forEach((theme, cases) -> {
      for (Shown shown : cases) {
        EmailColors own = themes.get(theme).colors();
        EmailColors colors = shown.brand().isEmpty() ? own : own.withBrand(shown.brand());
        for (String background : List.of(colors.bg(), colors.alt(), colors.card())) {
          for (String text : List.of(colors.ink(), colors.mut(), colors.link())) {
            assertThat(EmailColors.contrast(text, background))
                .as("%s on %s in %s with %s", text, background, theme, shown.brand())
                .isGreaterThanOrEqualTo(EmailColors.MINIMUM_CONTRAST);
          }
        }
        assertThat(EmailColors.contrast(colors.on(), colors.pri()))
            .as("button in %s with %s", theme, shown.brand())
            .isGreaterThanOrEqualTo(EmailColors.MINIMUM_CONTRAST);
      }
    });
  }

  private static <T> T read(String file, TypeReference<T> type) {
    try (var content = new ClassPathResource(file).getInputStream()) {
      return JSON.readValue(content, type);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** A restaurant's color, and the button, the button's text and the link the website shows. */
  private record Shown(String brand, String pri, String on, String text) {}
}
