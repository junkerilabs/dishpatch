package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.location.domain.AnnouncementButton;
import dev.manish.dishpatch.location.domain.AnnouncementDisplay;
import dev.manish.dishpatch.location.domain.AnnouncementFrequency;
import dev.manish.dishpatch.location.domain.AnnouncementPlacement;
import dev.manish.dishpatch.location.domain.AnnouncementType;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * An announcement. Text is plain: it is stored as given and the client encodes it when showing it;
 * a line break is the only formatting. Give a title, a body or both.
 *
 * @param title the heading, up to 100 characters
 * @param body the text, up to 1,000 characters
 * @param imageUrl an https image address
 * @param priority higher shows first, from 0 to 1000; 0 when left out
 * @param published whether it may show at all; true when left out
 * @param startsAt when it starts showing; now when left out
 * @param endsAt when it stops showing; never when left out
 * @param type an offer pop-up, an alert pop-up or the bar; the bar when left out
 * @param placement the pages it shows on; when left out, the home page for an offer and every page
 *     for the others
 * @param frequency how often one guest sees it; when left out, once per visit for a pop-up and
 *     always for the bar
 * @param daysOfWeek the days it shows, in the location's time zone; every day when left out or
 *     empty
 * @param promoCode the code to use at checkout, for an offer only
 * @param button a button to a page of the same site
 */
@Schema(name = "AnnouncementRequest")
record AnnouncementRequest(
    @Size(min = 1, max = 100) String title,
    @Size(min = 1, max = 1000) String body,
    @Size(max = 2048) @Pattern(regexp = "https://\\S+") String imageUrl,
    @Min(0) @Max(1000) Integer priority,
    Boolean published,
    Instant startsAt,
    Instant endsAt,
    AnnouncementType type,
    AnnouncementPlacement placement,
    AnnouncementFrequency frequency,
    @Size(max = 7) Set<@NotNull DayOfWeek> daysOfWeek,
    @Schema(example = "MOMO10") @Size(max = 50) @Pattern(regexp = "\\S+") String promoCode,
    @Valid Button button) {

  /**
   * A button that opens a page of the same site.
   *
   * @param label the words on it, up to 40 characters
   * @param path the page's path, such as {@code /menu}; another site's address is refused
   */
  @Schema(name = "AnnouncementButtonRequest")
  record Button(
      @Schema(example = "See the menu") @NotBlank @Size(max = 40) String label,
      @Schema(example = "/menu")
          @NotNull @Size(max = 500) @Pattern(regexp = AnnouncementButton.LOCAL_PATH) String path) {}

  /**
   * The announcement's content.
   *
   * @return the content
   * @throws DomainException with {@code INVALID_ANNOUNCEMENT} when there is no text, it ends before
   *     it starts, or something other than an offer has a promo code
   */
  Announcement.Content toContent() {
    try {
      return new Announcement.Content(
          blankToNull(title),
          blankToNull(body),
          imageUrl,
          priority == null ? 0 : priority,
          published == null || published,
          startsAt,
          endsAt,
          display(),
          promoCode,
          button == null ? null : new AnnouncementButton(button.label(), button.path()));
    } catch (IllegalArgumentException e) {
      throw new DomainException(LocationErrorCode.INVALID_ANNOUNCEMENT, e.getMessage());
    }
  }

  private AnnouncementDisplay display() {
    AnnouncementType shown = Objects.requireNonNullElse(type, AnnouncementType.BAR);
    return new AnnouncementDisplay(
        shown,
        Objects.requireNonNullElse(placement, shown.defaultPlacement()),
        Objects.requireNonNullElse(frequency, shown.defaultFrequency()),
        Objects.requireNonNullElse(daysOfWeek, Set.of()));
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text;
  }
}
