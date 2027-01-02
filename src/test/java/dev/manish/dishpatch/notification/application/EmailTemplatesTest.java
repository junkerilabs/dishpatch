package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.platform.RestaurantLooks;
import dev.manish.dishpatch.platform.RestaurantLooks.RestaurantLook;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import tools.jackson.databind.json.JsonMapper;

/**
 * Renders every email in every website theme. The results stay in {@code target/email-previews}, to
 * open in a browser.
 */
class EmailTemplatesTest {

  private static final Path PREVIEWS = Path.of("target", "email-previews");
  private static final String NAME = "Namche Kitchen";
  private static final String LINK = "https://namche.example/orders/lookup?token=abc";

  /** Gmail cuts an email off after about this many bytes. */
  private static final int GMAIL_LIMIT = 102_000;

  private final RestaurantLooks restaurants = mock();
  private final EmailLooks looks =
      new EmailLooks(
          restaurants,
          new StorefrontLinks(mock(StorefrontHosts.class)),
          new OrderEmailProperties(URI.create("https://namche.example/orders/lookup?token=x")),
          new JsonMapper());
  private final SpringTemplateEngine templates = engine();

  @Test
  void everyWebsiteTheme_hasItsEmailValues() {
    assertThat(looks.themes().keySet())
        .as("run scripts/site-themes.mjs after adding a theme")
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(SiteLook.Theme.values()).map(Enum::name).toList());
  }

  @Test
  void everyTemplate_hasSampleValuesHere() throws IOException {
    Resource[] files =
        new PathMatchingResourcePatternResolver().getResources("classpath*:templates/mail/*.txt");
    assertThat(samples().values().stream().map(Sample::template).distinct())
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(files)
                .map(Resource::getFilename)
                .map(file -> file.replace(".txt", ""))
                .filter(template -> !template.startsWith("test-"))
                .toList());
  }

  @ParameterizedTest
  @EnumSource(SiteLook.Theme.class)
  void everyEmail_rendersInTheThemesColorsAndFonts(SiteLook.Theme theme) throws IOException {
    when(restaurants.currentLook())
        .thenReturn(new RestaurantLook(theme.name(), Optional.empty(), Optional.empty()));
    EmailColors colors = looks.themes().get(theme.name()).colors();

    for (var sample : samples().entrySet()) {
      if (sample.getValue().guest()) {
        String html = render(sample.getValue(), looks.ofRestaurant());
        keep(theme.name().toLowerCase(Locale.ROOT), sample.getKey(), html);

        assertThat(html)
            .as(sample.getKey())
            .contains("bgcolor=\"%s\"".formatted(colors.bg()), colors.card(), colors.ink())
            .contains("https://namche.example/theme-fonts/%s.css".formatted(name(theme)))
            .contains("<a class=\"name\" href=\"https://namche.example/\"", NAME, "<h1 ")
            .containsPattern("<h1 [^>]+>[^<]+</h1>")
            .doesNotContain(" th:", "${", "null", "#18181b", "#2563eb", "<img");
        assertThat(html.getBytes(StandardCharsets.UTF_8).length).isLessThan(GMAIL_LIMIT);
      }
    }
  }

  @Test
  void teamEmails_haveThePlatformsLook_whateverTheRestaurants() throws IOException {
    for (var sample : samples().entrySet()) {
      if (!sample.getValue().guest()) {
        String html = render(sample.getValue(), looks.ofPlatform());
        keep("heyord", sample.getKey(), html);

        assertThat(html)
            .as(sample.getKey())
            .contains("src=\"cid:platform-icon\"", "#F6F2E9", "<h1 ")
            .containsPattern("<h1 [^>]+>[^<]+</h1>")
            .doesNotContain(" th:", "${", "null", "theme-fonts", "#18181b");
      }
    }
  }

  @Test
  void everyEmailAboutAnOrder_showsItsNumberLarge() {
    when(restaurants.currentLook())
        .thenReturn(new RestaurantLook("HIMAL", Optional.empty(), Optional.empty()));

    for (var sample : samples().entrySet()) {
      if (sample.getKey().startsWith("order-") || sample.getKey().startsWith("dispute-")) {
        EmailLook look = sample.getValue().guest() ? looks.ofRestaurant() : looks.ofPlatform();
        assertThat(render(sample.getValue(), look))
            .as(sample.getKey())
            .containsPattern("font-size:36px;[^>]+font-weight:700;[^>]+>MS-1042</div>");
      }
    }
  }

  @Test
  void ownLogoAndColor_takeTheNamesAndTheMainColorsPlace() throws IOException {
    String logo = "https://pictures.example/logo.png";
    when(restaurants.currentLook())
        .thenReturn(new RestaurantLook("HIMAL", Optional.of(logo), Optional.of("#1b64be")));

    String html = render(samples().get("order-confirmation"), looks.ofRestaurant());
    keep("own-brand", "order-confirmation", html);

    assertThat(html)
        .contains("src=\"%s\"".formatted(logo), "alt=\"%s\"".formatted(NAME))
        .contains("background-color:#1B64BE")
        .doesNotContain("#B3261E");
  }

  @Test
  void svgLogo_isLeftOut_becauseGmailAndOutlookShowNone() throws IOException {
    when(restaurants.currentLook())
        .thenReturn(
            new RestaurantLook(
                "HIMAL", Optional.of("https://pictures.example/Logo.SVG?v=2"), Optional.empty()));

    assertThat(render(samples().get("order-confirmation"), looks.ofRestaurant()))
        .doesNotContain("<img");
  }

  private String render(Sample sample, EmailLook look) {
    Map<String, Object> variables = new HashMap<>(sample.variables());
    variables.put("brandName", sample.guest() ? NAME : "Heyord");
    variables.put("look", look);
    return templates.process("mail/" + sample.template(), new Context(Locale.ROOT, variables));
  }

  private static String name(SiteLook.Theme theme) {
    return theme.name().toLowerCase(Locale.ROOT);
  }

  private static void keep(String folder, String name, String html) throws IOException {
    Files.createDirectories(PREVIEWS.resolve(folder));
    Files.writeString(PREVIEWS.resolve(folder).resolve(name + ".html"), html);
  }

  private static SpringTemplateEngine engine() {
    ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
    resolver.setPrefix("templates/");
    resolver.setSuffix(".html");
    SpringTemplateEngine engine = new SpringTemplateEngine();
    engine.setTemplateResolver(resolver);
    return engine;
  }

  /** An email with made-up values, by the name of its preview. */
  private static Map<String, Sample> samples() {
    final String time = "Friday, January 8 at 6:30 PM EST";
    Map<String, Sample> samples = new TreeMap<>();
    Map<String, Object> account = Map.of("name", "Asha", "link", LINK, "minutes", 30, "hours", 24);
    for (String template :
        List.of(
            "account-exists",
            "email-change",
            "email-changed",
            "email-verification",
            "password-changed",
            "password-reset")) {
      samples.put(template, new Sample(true, template, account));
      samples.put(template + "-team", new Sample(false, template, account));
    }
    samples.put("mail-account-test", new Sample(true, "mail-account-test", Map.of()));
    samples.put("order-confirmation", new Sample(true, "order-confirmation", order(false)));
    samples.put("order-receipt", new Sample(true, "order-confirmation", order(true)));
    for (String update :
        List.of("CONFIRMED", "READY", "OUT_FOR_DELIVERY", "MOVED", "REMINDER", "CANCELLED")) {
      samples.put(
          "order-status-" + update.toLowerCase(Locale.ROOT),
          new Sample(
              true,
              "order-status",
              Map.of(
                  "name",
                  "Asha",
                  "orderNumber",
                  "MS-1042",
                  "locationName",
                  NAME,
                  "placedAt",
                  "Friday, January 8 at 5:52 PM EST",
                  "requestedTime",
                  List.of("MOVED", "REMINDER").contains(update) ? time : "",
                  "catering",
                  false,
                  "update",
                  update,
                  "link",
                  LINK)));
    }
    samples.put(
        "order-refund", new Sample(true, "order-refund", refund(false, true, "$57.62", List.of())));
    samples.put(
        "order-refund-part",
        new Sample(
            true, "order-refund", refund(false, false, "$17.99", List.of("1 × Thali plate"))));
    samples.put(
        "order-refund-cancelled",
        new Sample(true, "order-refund", refund(true, true, "$57.62", List.of())));
    for (String update : List.of("BOOKED", "CHANGED", "CANCELLED", "REMINDER")) {
      samples.put(
          "reservation-" + update.toLowerCase(Locale.ROOT),
          new Sample(
              true,
              "reservation",
              Map.of(
                  "update", update,
                  "locationName", NAME,
                  "startsAt", time,
                  "partySize", 4,
                  "address", "214 Alder Street, Springfield",
                  "link", LINK,
                  "locationPhone", "(217) 555-0123")));
    }
    Map<String, Object> gift = new HashMap<>();
    gift.put("locationName", NAME);
    gift.put("locationPhone", "(217) 555-0123");
    gift.put("amount", "$50.00");
    gift.put("code", "ABCD-EFGH-JKMN-PQRS");
    gift.put("paidOn", "January 8, 2027");
    gift.put("recipient", "Anna");
    gift.put("recipientEmail", "anna@example.test");
    gift.put("buyer", "Asha Rai");
    gift.put("message", "Happy birthday! Enjoy the momo.");
    samples.put("gift-card", new Sample(true, "gift-card", gift));
    samples.put("gift-card-receipt", new Sample(true, "gift-card-receipt", gift));
    Map<String, Object> offer = new HashMap<>();
    offer.put("name", "Asha");
    offer.put("subject", "We miss you at " + NAME);
    offer.put("message", "It has been a while since your last order.\nHere is something for you.");
    offer.put("menuLink", "https://namche.example/menu?coupon=K7QXM4TP");
    offer.put("stopLink", "https://namche.example/offers/stop?token=abc");
    offer.put("address", "214 Alder Street, Springfield, IL 62701");
    samples.put("offer-words-only", new Sample(true, "offer", Map.copyOf(offer)));
    offer.put("gift", "15% off your next order");
    offer.put("rule", "On orders of $20 or more");
    offer.put("code", "K7QXM4TP");
    offer.put("ends", "January 28, 2027");
    samples.put("offer", new Sample(true, "offer", offer));
    Map<String, Object> event = new HashMap<>();
    event.put("name", "Asha Rai");
    event.put("locationName", NAME);
    event.put("locationPhone", "(217) 555-0123");
    event.put("time", time);
    event.put("guests", 50);
    event.put("handover", "DELIVERY");
    event.put("subject", "Parking");
    event.put("message", "Is there parking?\nWe are coming with two vans.");
    event.put("phone", "(217) 555-0199");
    event.put("email", "asha@example.test");
    samples.put("catering-inquiry", new Sample(true, "catering-inquiry", event));
    samples.put("contact-message", new Sample(true, "contact-message", event));
    samples.put("catering-inquiry-notice", new Sample(false, "catering-inquiry-notice", event));
    samples.put("contact-message-notice", new Sample(false, "contact-message-notice", event));
    samples.put(
        "reservation-notice",
        new Sample(
            false,
            "reservation-notice",
            Map.of(
                "update", "LOCATION_BOOKED",
                "name", "Asha Rai",
                "locationName", NAME,
                "startsAt", time,
                "partySize", 4,
                "phone", "(217) 555-0199",
                "note", "A table by the window")));
    Map<String, Object> owner = new HashMap<>();
    owner.put("name", "Asha");
    owner.put("link", LINK);
    owner.put("role", "manager");
    owner.put("days", 7);
    owner.put("hours", 24);
    owner.put("location", NAME);
    owner.put("amount", "$38.34");
    owner.put("orderNumber", "MS-1042");
    owner.put("inquiry", false);
    owner.put("dueBy", "January 20, 2027");
    owner.put("reason", "CANCELED");
    owner.put("endsAt", "January 31, 2027");
    owner.put("disconnected", false);
    owner.put("problem", "");
    owner.put("program", "Kitchen PC");
    owner.put("since", time);
    owner.put("readsEmail", true);
    owner.put("sentBy", "Asha Rai");
    owner.put("restaurant", NAME);
    owner.put("note", "Please make the logo bigger.");
    owner.put("operatorName", "Sam");
    owner.put("operatorEmail", "sam@example.test");
    owner.put("event", "has a new authenticator");
    owner.put("at", time);
    owner.put("actor", "Alex");
    for (String template :
        List.of(
            "design-request",
            "dispute-opened",
            "fee-waiver",
            "invitation",
            "operator-invitation",
            "operator-password-reset",
            "operator-security-alert",
            "payment-account-stopped",
            "program-stopped")) {
      samples.put(template, new Sample(false, template, owner));
    }
    return samples;
  }

  private static Map<String, Object> refund(
      boolean cancelled, boolean inFull, String amount, List<String> items) {
    Map<String, Object> refund = new HashMap<>();
    refund.put("name", "Asha");
    refund.put("orderNumber", "MS-1042");
    refund.put("locationName", NAME);
    refund.put("placedAt", "Friday, January 8 at 5:52 PM EST");
    refund.put("cancelled", cancelled);
    refund.put("inFull", inFull);
    refund.put("items", items);
    refund.put("amount", amount);
    refund.put("way", "Visa ending in 4242");
    refund.put("rows", List.of(Map.of("label", "Order total", "amount", "$57.62")));
    refund.put("byCard", true);
    refund.put("link", LINK);
    return refund;
  }

  private static Map<String, Object> order(boolean receipt) {
    Map<String, Object> order = new HashMap<>();
    order.put("name", receipt ? "" : "Asha");
    order.put("receipt", receipt);
    order.put("delivery", false);
    order.put("forHere", receipt);
    order.put("catering", false);
    order.put("paid", receipt);
    order.put("orderNumber", "MS-1042");
    order.put("locationName", NAME);
    order.put("placedAt", "Friday, January 8 at 5:52 PM EST");
    order.put("requestedTime", receipt ? "" : "Friday, January 8 at 6:30 PM EST");
    order.put("link", receipt ? "" : LINK);
    order.put(
        "lines",
        List.of(
            line(
                2, "Chicken momo", List.of("Style: Steamed", "Sauce: Extra hot"), "", "", "$25.98"),
            line(1, "Thali plate", List.of(), "Free: -$2.00", "No cilantro", "$16.50"),
            line(1, "Mango lassi", List.of(), "", "", "$4.95")));
    order.put(
        "totals",
        List.of(
            Map.of("label", "Subtotal", "amount", "$47.43"),
            Map.of("label", "Tax", "amount", "$3.08"),
            Map.of("label", "Tip", "amount", "$7.11"),
            Map.of("label", "Total", "amount", "$57.62")));
    return order;
  }

  private static Map<String, Object> line(
      int quantity, String name, List<String> choices, String off, String note, String total) {
    return Map.of(
        "quantity",
        quantity,
        "name",
        name,
        "choices",
        choices,
        "off",
        off,
        "note",
        note,
        "total",
        total);
  }

  private record Sample(boolean guest, String template, Map<String, Object> variables) {}
}
