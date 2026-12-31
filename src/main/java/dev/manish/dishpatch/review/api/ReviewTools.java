package dev.manish.dishpatch.review.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.review.application.Reviews;
import dev.manish.dishpatch.review.domain.Review;
import dev.manish.dishpatch.review.domain.ReviewSource;
import dev.manish.dishpatch.shared.mcp.PrivateDetails;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about reviews (KAN-398). */
@Component
public class ReviewTools {

  private static final int PAGE_SIZE = 20;
  private static final int MOST_LOCATIONS = 10;
  private static final int EACH_OF_SEVERAL = 5;

  /** The longest part of a review in a list, which keeps a page of them short. */
  private static final int LONGEST_TEXT = 1000;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final Reviews reviews;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param reviews reads the reviews
   */
  ReviewTools(ToolCaller caller, NamedLocations locations, Reviews reviews) {
    this.caller = caller;
    this.locations = locations;
    this.reviews = reviews;
  }

  /**
   * What guests wrote about the locations.
   *
   * @param location only this location
   * @param cursor where the page starts
   * @return the reviews, newest first
   */
  @McpTool(
      name = "dishpatch_list_reviews",
      title = "Guests' reviews",
      description =
          "Shows what guests wrote about each location, newest first, with the stars they"
              + " gave and where they wrote it. These are the reviews kept in this system, hidden"
              + " ones included. With several locations it gives the latest five of each, so name"
              + " one to read more.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Guests' reviews",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public ReviewsAnswer listReviews(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location,
      @McpToolParam(
              required = false,
              description =
                  "The nextCursor of the previous answer, for the page after it. Keep the rest the"
                      + " same.")
          @Nullable String cursor) {
    StaffMember person = caller.person();
    List<NamedLocation> chosen = locations.choose(person, location);
    boolean one = chosen.size() == 1;
    int page = one ? ToolCursor.page(cursor, person) : 0;
    return new ReviewsAnswer(
        chosen.stream()
            .limit(MOST_LOCATIONS)
            .map(place ->
                LocationReviews.of(
                    place,
                    reviews.list(
                        place.id(),
                        true,
                        PageRequest.of(
                            page,
                            one ? PAGE_SIZE : EACH_OF_SEVERAL,
                            Sort.by(Sort.Order.desc("reviewedAt"), Sort.Order.desc("id")))),
                    one ? person : null))
            .toList(),
        Math.max(0, chosen.size() - MOST_LOCATIONS));
  }

  /**
   * Reviews by location.
   *
   * @param locations each location's
   * @param locationsLeftOut how many more there are; name one to read its reviews
   */
  public record ReviewsAnswer(List<LocationReviews> locations, int locationsLeftOut) {}

  /**
   * One location's reviews.
   *
   * @param location the location
   * @param count how many it has in all
   * @param reviews some of them, newest first
   * @param nextCursor gets the next page; left out on the last and when several locations are shown
   */
  public record LocationReviews(
      String location, long count, List<GuestReview> reviews, @Nullable String nextCursor) {

    static LocationReviews of(
        NamedLocation place, Page<Review> page, @Nullable StaffMember reader) {
      return new LocationReviews(
          place.name(),
          page.getTotalElements(),
          page.getContent().stream().map(review -> GuestReview.of(review, place)).toList(),
          reader == null ? null : ToolCursor.nextPage(page, reader));
    }
  }

  /**
   * One review.
   *
   * @param guestName who wrote it
   * @param stars from 1 to 5
   * @param guestWrittenReview what they wrote, or the start of it
   * @param cutShort whether they wrote more than is told here
   * @param writtenAt when, on the location's clock
   * @param writtenOn where
   * @param hidden whether the website leaves it out
   */
  public record GuestReview(
      String guestName,
      int stars,
      String guestWrittenReview,
      boolean cutShort,
      String writtenAt,
      ReviewSource writtenOn,
      boolean hidden) {

    static GuestReview of(Review review, NamedLocation place) {
      String body = PrivateDetails.without(review.getBody());
      boolean cutShort = body.length() > LONGEST_TEXT;
      return new GuestReview(
          review.getReviewerName(),
          review.getRating(),
          cutShort ? body.substring(0, LONGEST_TEXT) : body,
          cutShort,
          ToolText.time(review.getReviewedAt(), place.timeZone()),
          review.getSource(),
          review.isHidden());
    }
  }
}
