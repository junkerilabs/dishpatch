package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.platform.RestaurantLooks;
import dev.manish.dishpatch.platform.RestaurantLooks.RestaurantLook;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * How an email looks: a guest's as the restaurant's website does, and everybody else's as the
 * platform's own screens do.
 */
@Component
class EmailLooks {

  private static final String SITE_THEMES = "mail/site-themes.json";

  /** The look of the restaurant admin, whose stylesheet is {@code admin.css} in the storefront. */
  private static final EmailTheme PLATFORM =
      new EmailTheme(
          "light",
          new EmailColors(
              "#F6F2E9", "#EEE8DA", "#FFFFFF", "#14110F", "#6B635A", "#14110F", "#F6F2E9",
              "#E94E1B", "#E3DCCD"),
          new EmailTheme.Heading(
              "'Red Hat Display', Helvetica, Arial, sans-serif",
              "700",
              "normal",
              "normal",
              "none",
              "normal"),
          "'Red Hat Text', Helvetica, Arial, sans-serif",
          new EmailTheme.Corners("8px", "6px"),
          new EmailTheme.Button("none", "normal"),
          null);

  private final RestaurantLooks restaurants;
  private final StorefrontLinks links;
  private final URI sitePage;
  private final Map<String, EmailTheme> themes;

  /**
   * Reads the themes.
   *
   * @param restaurants reads the bound restaurant's theme, logo and color
   * @param links finds the restaurant's own website
   * @param properties a page of the website from configuration
   * @param json reads the themes' file
   */
  EmailLooks(
      RestaurantLooks restaurants,
      StorefrontLinks links,
      OrderEmailProperties properties,
      JsonMapper json) {
    this.restaurants = restaurants;
    this.links = links;
    this.sitePage = properties.guestOrderUrl();
    this.themes = read(json);
  }

  /**
   * The look of the bound restaurant's website.
   *
   * @return the look
   */
  EmailLook ofRestaurant() {
    RestaurantLook look = restaurants.currentLook();
    EmailTheme theme = themes.get(look.theme());
    return new EmailLook(
        look.brandColor().map(color -> withBrand(theme, color)).orElse(theme),
        page("/"),
        page("/theme-fonts/%s.css".formatted(look.theme().toLowerCase(Locale.ROOT))),
        look.logoUrl().filter(EmailLooks::isShownInEmail).orElse(null));
  }

  /**
   * The platform's own look.
   *
   * @return the look
   */
  EmailLook ofPlatform() {
    return new EmailLook(PLATFORM, null, null, null);
  }

  /**
   * The website themes an email can have.
   *
   * @return the themes by name
   */
  Map<String, EmailTheme> themes() {
    return themes;
  }

  private String page(String path) {
    return UriComponentsBuilder.fromUri(links.page(sitePage))
        .replacePath(path)
        .replaceQuery(null)
        .toUriString();
  }

  private static EmailTheme withBrand(EmailTheme theme, String color) {
    return new EmailTheme(
        theme.mode(),
        theme.colors().withBrand(color),
        theme.heading(),
        theme.body(),
        theme.corners(),
        theme.button(),
        theme.band());
  }

  /** Gmail and Outlook show no SVG pictures; the restaurant's name then stands in for the logo. */
  private static boolean isShownInEmail(String logoUrl) {
    return !Optional.ofNullable(URI.create(logoUrl).getPath())
        .orElse("")
        .toLowerCase(Locale.ROOT)
        .endsWith(".svg");
  }

  private static Map<String, EmailTheme> read(JsonMapper json) {
    try (InputStream file = new ClassPathResource(SITE_THEMES).getInputStream()) {
      return json.readValue(file, new TypeReference<Map<String, EmailTheme>>() {});
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
