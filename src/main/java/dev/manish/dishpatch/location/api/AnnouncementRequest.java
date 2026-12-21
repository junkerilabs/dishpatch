package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;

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
 */
@Schema(name = "AnnouncementRequest")
record AnnouncementRequest(
    @Size(min = 1, max = 100) String title,
    @Size(min = 1, max = 1000) String body,
    @Size(max = 2048) @Pattern(regexp = "https://\\S+") String imageUrl,
    @Min(0) @Max(1000) Integer priority,
    Boolean published,
    Instant startsAt,
    Instant endsAt) {

  /**
   * The announcement's content.
   *
   * @return the content
   * @throws DomainException with {@code INVALID_ANNOUNCEMENT} when there is no text or it ends
   *     before it starts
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
          endsAt);
    } catch (IllegalArgumentException e) {
      throw new DomainException(LocationErrorCode.INVALID_ANNOUNCEMENT, e.getMessage());
    }
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text;
  }
}
