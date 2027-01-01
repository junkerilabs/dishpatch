package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.EmailOrderSources;
import dev.manish.dishpatch.order.domain.EmailOrderComparison;
import dev.manish.dishpatch.pricing.OrderChannel;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Holds the orders that a program read in emails beside those that came in (KAN-443), so that a
 * restaurant sees for a while that both are the same before the emails bring its orders.
 */
@RestController
public class EmailOrderComparisonController {

  private final EmailOrderSources sources;

  /**
   * Creates the controller.
   *
   * @param sources compares them
   */
  public EmailOrderComparisonController(EmailOrderSources sources) {
    this.sources = sources;
  }

  /**
   * Compares the orders of a time, such as a day.
   *
   * @param locationId the program's location
   * @param request what the emails say
   * @return what doesn't match
   */
  @PostMapping("/api/v1/locations/{locationId}/email-order-comparisons")
  @PreAuthorize("hasRole('DEVICE_ORDER_READER')")
  @Operation(
      operationId = "compareEmailOrders",
      summary = "Hold the orders read in emails beside those that are here",
      description =
          "For the program that reads the emails, once a day. It names what is in an email and not"
              + " here, what is here and in no email, and what has other dishes or another total"
              + " here, whoever sent it in. Nothing is kept or changed.")
  @ApiResponse(responseCode = "200", description = "OK")
  public EmailOrderComparisonResponse compareEmailOrders(
      @PathVariable UUID locationId, @Valid @RequestBody EmailOrderComparisonRequest request) {
    return EmailOrderComparisonResponse.of(
        sources.compare(
            locationId,
            request.channels(),
            request.from(),
            request.to(),
            request.orders().stream().map(EmailedOrder::toEntry).toList()));
  }

  /**
   * What the emails of a time say.
   *
   * @param from orders placed from then on count
   * @param to and only those placed before then
   * @param channels the places whose emails were read
   * @param orders the orders in them
   */
  public record EmailOrderComparisonRequest(
      @NotNull Instant from,
      @Schema(description = "At most two days later; orders placed from then on don't count")
          @NotNull Instant to,
      @Schema(description = "The places whose emails were read") @NotEmpty @Size(max = 3) Set<@NotNull OrderChannel> channels,
      @Schema(
              description =
                  "The orders in them. Those placed up to a day before and after may be there too,"
                      + " so that one near midnight isn't taken for missing")
          @NotNull @Size(max = 5000) List<@NotNull @Valid EmailedOrder> orders) {

    private static final Duration LONGEST = Duration.ofDays(2);

    /** A time of at most two days, of places that send emails. */
    @AssertTrue(
        message =
            "to must be after from and at most two days later, and channels only DOORDASH, GRUBHUB"
                + " and OTHER_WEBSITE")
    @Schema(hidden = true)
    public boolean isConsistent() {
      return from == null
          || to == null
          || channels == null
          || (from.isBefore(to)
              && !to.isAfter(from.plus(LONGEST))
              && EmailOrderSources.CHANNELS.containsAll(channels));
    }
  }

  /**
   * An order as its email has it.
   *
   * @param channel where it was made
   * @param externalId its id there, as it is sent in with
   * @param number its number there
   * @param placedAt when it was made
   * @param dishes how many dishes it has
   * @param total what the guest pays
   */
  public record EmailedOrder(
      @NotNull OrderChannel channel,
      @NotNull @Pattern(regexp = "[A-Za-z0-9._:-]{1,100}") String externalId,
      @NotBlank @Size(max = 40) String number,
      @NotNull Instant placedAt,
      @PositiveOrZero int dishes,
      @Schema(type = "string", example = "31.48")
          @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal total) {

    EmailOrderComparison.Entry toEntry() {
      return new EmailOrderComparison.Entry(channel, externalId, number, placedAt, dishes, total);
    }

    static EmailedOrder of(EmailOrderComparison.Entry entry) {
      return new EmailedOrder(
          entry.channel(),
          entry.externalId(),
          entry.number(),
          entry.placedAt(),
          entry.dishes(),
          entry.total());
    }
  }

  /**
   * What doesn't match.
   *
   * @param read how many orders of that time the emails brought
   * @param missing in an email and not here
   * @param extra here and in no email
   * @param different with other dishes or another total here
   */
  public record EmailOrderComparisonResponse(
      @Schema(description = "How many orders of that time the emails brought") int read,
      @Schema(description = "In an email and not here") List<EmailedOrder> missing,
      @Schema(description = "Here and in no email, such as one that came in a second time")
          List<EmailedOrder> extra,
      @Schema(description = "With other dishes or another total here, as they are here")
          List<EmailedOrder> different) {

    static EmailOrderComparisonResponse of(EmailOrderComparison comparison) {
      return new EmailOrderComparisonResponse(
          comparison.read(),
          list(comparison.missing()),
          list(comparison.extra()),
          list(comparison.different()));
    }

    private static List<EmailedOrder> list(List<EmailOrderComparison.Entry> entries) {
      return entries.stream().map(EmailedOrder::of).toList();
    }
  }
}
