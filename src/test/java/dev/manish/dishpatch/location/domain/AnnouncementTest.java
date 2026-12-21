package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AnnouncementTest {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

  @Test
  void showsAt_onlyWhilePublishedAndInsideItsTimes() {
    assertThat(content(true, null, null).showsAt(NOW)).isTrue();
    assertThat(content(false, null, null).showsAt(NOW)).isFalse();
    assertThat(content(true, NOW, null).showsAt(NOW)).isTrue();
    assertThat(content(true, NOW.plusSeconds(1), null).showsAt(NOW)).isFalse();
    assertThat(content(true, null, NOW).showsAt(NOW)).isFalse();
    assertThat(content(true, null, NOW.plusSeconds(1)).showsAt(NOW)).isTrue();
  }

  @Test
  void content_withoutTextOrBackwardsTimes_isRefused() {
    assertThatThrownBy(() -> new Announcement.Content(null, null, null, 0, true, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> content(true, NOW, NOW)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void change_replacesTheContent() {
    Announcement announcement = new Announcement(UUID.randomUUID(), content(true, null, null));
    Announcement.Content body = new Announcement.Content(null, "Text", null, 3, false, null, null);

    announcement.change(body);

    assertThat(announcement.getContent()).isEqualTo(body);
    assertThat(announcement.getLocationId()).isNotNull();
  }

  private static Announcement.Content content(boolean published, Instant starts, Instant ends) {
    return new Announcement.Content("Title", null, null, 0, published, starts, ends);
  }
}
