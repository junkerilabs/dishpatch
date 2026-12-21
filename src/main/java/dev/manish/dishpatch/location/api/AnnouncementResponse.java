package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.domain.Announcement;
import java.time.Instant;
import java.util.UUID;

/**
 * An announcement. Text is plain; encode it when showing it, and treat a line break as a new line.
 *
 * @param id the announcement id
 * @param title the heading, left out when there is none
 * @param body the text, left out when there is none
 * @param imageUrl an https image address, left out when there is none
 * @param priority higher shows first
 * @param published whether it may show at all
 * @param startsAt when it starts showing, left out for from the start
 * @param endsAt when it stops showing, left out for never
 */
public record AnnouncementResponse(
    UUID id,
    String title,
    String body,
    String imageUrl,
    int priority,
    boolean published,
    Instant startsAt,
    Instant endsAt) {

  static AnnouncementResponse of(Announcement announcement) {
    Announcement.Content content = announcement.getContent();
    return new AnnouncementResponse(
        announcement.getId(),
        content.title(),
        content.body(),
        content.imageUrl(),
        content.priority(),
        content.published(),
        content.startsAt(),
        content.endsAt());
  }
}
