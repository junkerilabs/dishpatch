package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.location.domain.AnnouncementButton;
import dev.manish.dishpatch.location.domain.AnnouncementDisplay;
import dev.manish.dishpatch.location.domain.AnnouncementFrequency;
import dev.manish.dishpatch.location.domain.AnnouncementPlacement;
import dev.manish.dishpatch.location.domain.AnnouncementType;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.List;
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
 * @param type an offer pop-up, an alert pop-up or the bar
 * @param placement the pages it shows on
 * @param frequency how often one guest sees it
 * @param daysOfWeek the days it shows, in the location's time zone; empty for every day
 * @param promoCode the code to use at checkout, left out when there is none
 * @param button a button to a page of the same site, left out when there is none
 */
public record AnnouncementResponse(
    UUID id,
    String title,
    String body,
    String imageUrl,
    int priority,
    boolean published,
    Instant startsAt,
    Instant endsAt,
    AnnouncementType type,
    AnnouncementPlacement placement,
    AnnouncementFrequency frequency,
    List<DayOfWeek> daysOfWeek,
    String promoCode,
    AnnouncementButton button) {

  static AnnouncementResponse of(Announcement announcement) {
    Announcement.Content content = announcement.getContent();
    AnnouncementDisplay display = content.display();
    // skipcq: JAVA-W1035 a record with many fields, not a class of static members
    return new AnnouncementResponse(
        announcement.getId(),
        content.title(),
        content.body(),
        content.imageUrl(),
        content.priority(),
        content.published(),
        content.startsAt(),
        content.endsAt(),
        display.type(),
        display.placement(),
        display.frequency(),
        display.daysOfWeek().stream().sorted().toList(),
        content.promoCode(),
        content.button());
  }
}
