package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AnnouncementTest {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
  private static final ZoneId AUSTIN = ZoneId.of("America/Chicago");
  private static final AnnouncementDisplay BAR =
      AnnouncementDisplay.defaultsFor(AnnouncementType.BAR);

  @Test
  void showsAt_onlyWhilePublishedAndInsideItsTimes() {
    assertThat(content(true, null, null).showsAt(NOW, AUSTIN)).isTrue();
    assertThat(content(false, null, null).showsAt(NOW, AUSTIN)).isFalse();
    assertThat(content(true, NOW, null).showsAt(NOW, AUSTIN)).isTrue();
    assertThat(content(true, NOW.plusSeconds(1), null).showsAt(NOW, AUSTIN)).isFalse();
    assertThat(content(true, null, NOW).showsAt(NOW, AUSTIN)).isFalse();
    assertThat(content(true, null, NOW.plusSeconds(1)).showsAt(NOW, AUSTIN)).isTrue();
  }

  @Test
  void showsAt_onItsDays_changesAtMidnightWhereTheLocationIs() {
    Announcement.Content mondays =
        content(
            new AnnouncementDisplay(
                AnnouncementType.OFFER,
                AnnouncementPlacement.HOME_PAGE,
                AnnouncementFrequency.ONCE_PER_VISIT,
                Set.of(DayOfWeek.MONDAY)),
            null);
    // Monday, December 21 in Austin runs from 06:00 UTC that day to 06:00 UTC the next.
    Instant mondayStarts = Instant.parse("2026-12-21T06:00:00Z");
    Instant tuesdayStarts = Instant.parse("2026-12-22T06:00:00Z");

    assertThat(mondays.showsAt(mondayStarts.minusSeconds(1), AUSTIN)).isFalse();
    assertThat(mondays.showsAt(mondayStarts, AUSTIN)).isTrue();
    assertThat(mondays.showsAt(tuesdayStarts.minusSeconds(1), AUSTIN)).isTrue();
    assertThat(mondays.showsAt(tuesdayStarts, AUSTIN)).isFalse();
    assertThat(mondays.showsAt(tuesdayStarts.minusSeconds(1), ZoneId.of("UTC"))).isFalse();
  }

  @Test
  void content_promoCodeOnlyOnAnOffer() {
    assertThat(content(AnnouncementDisplay.defaultsFor(AnnouncementType.OFFER), "MOMO10"))
        .extracting(Announcement.Content::promoCode)
        .isEqualTo("MOMO10");
    assertThatThrownBy(
            () -> content(AnnouncementDisplay.defaultsFor(AnnouncementType.ALERT), "MOMO10"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void button_opensOnlyThisSitesPages() {
    assertThat(new AnnouncementButton("Menu", "/menu?category=momo#top").path())
        .isEqualTo("/menu?category=momo#top");
    assertThat(new AnnouncementButton("Home", "/").path()).isEqualTo("/");
    for (String path :
        Arrays.asList(
            null,
            "https://evil.example",
            "//evil.example",
            "/\\evil.example",
            "/\t/evil",
            "menu")) {
      assertThatThrownBy(() -> new AnnouncementButton("Go", path))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void content_withoutTextOrBackwardsTimes_isRefused() {
    assertThatThrownBy(
            () -> new Announcement.Content(null, null, null, 0, true, null, null, BAR, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> content(true, NOW, NOW)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void change_replacesTheContent() {
    Announcement announcement = new Announcement(UUID.randomUUID(), content(true, null, null));
    Announcement.Content body =
        new Announcement.Content(
            null,
            "Text",
            null,
            3,
            false,
            null,
            null,
            new AnnouncementDisplay(
                AnnouncementType.OFFER,
                AnnouncementPlacement.MENU_PAGE,
                AnnouncementFrequency.ONCE,
                Set.of(DayOfWeek.SUNDAY, DayOfWeek.MONDAY)),
            "MOMO10",
            new AnnouncementButton("Menu", "/menu"));

    announcement.change(body);

    assertThat(announcement.getContent()).isEqualTo(body);
    assertThat(announcement.getLocationId()).isNotNull();
  }

  private static Announcement.Content content(boolean published, Instant starts, Instant ends) {
    return new Announcement.Content(
        "Title", null, null, 0, published, starts, ends, BAR, null, null);
  }

  private static Announcement.Content content(AnnouncementDisplay display, String promoCode) {
    return new Announcement.Content(
        "Title", null, null, 0, true, null, null, display, promoCode, null);
  }
}
