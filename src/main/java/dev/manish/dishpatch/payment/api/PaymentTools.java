package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.payment.application.LocationDisputes;
import dev.manish.dishpatch.payment.application.LocationDisputes.LocationDispute;
import dev.manish.dishpatch.payment.application.Payouts;
import dev.manish.dishpatch.payment.application.Payouts.Overview;
import dev.manish.dishpatch.payment.application.Payouts.PayoutList;
import dev.manish.dishpatch.payment.application.Payouts.PayoutParts;
import dev.manish.dishpatch.payment.application.Payouts.PayoutSummary;
import dev.manish.dishpatch.payment.application.RecentRefunds;
import dev.manish.dishpatch.payment.application.RecentRefunds.Position;
import dev.manish.dishpatch.payment.application.RecentRefunds.RecentRefund;
import dev.manish.dishpatch.payment.application.RecentRefunds.RefundPage;
import dev.manish.dishpatch.payment.domain.DisputeOutcome;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.Payout;
import dev.manish.dishpatch.payment.domain.PayoutStatus;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;

/**
 * What a chat assistant may ask about money going to the bank and back to guests (KAN-398). Bank
 * accounts, cards and Stripe's own ids are in no answer.
 */
@Component
public class PaymentTools {

  static final int PAGE_SIZE = 20;

  /** Stripe is asked several times for each location. */
  private static final int MOST_PAYOUT_LOCATIONS = 5;

  private static final int PAYOUTS_LISTED = 5;
  private static final int MOST_DISPUTE_LOCATIONS = 20;
  private static final int DISPUTES_LISTED = 10;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final Payouts payouts;
  private final RecentRefunds refunds;
  private final LocationDisputes disputes;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param payouts asks Stripe for payouts
   * @param refunds reads the refunds
   * @param disputes reads the disputes
   */
  PaymentTools(
      ToolCaller caller,
      NamedLocations locations,
      Payouts payouts,
      RecentRefunds refunds,
      LocationDisputes disputes) {
    this.caller = caller;
    this.locations = locations;
    this.payouts = payouts;
    this.refunds = refunds;
    this.disputes = disputes;
  }

  /**
   * What goes to each location's bank.
   *
   * @param location only this location
   * @param cursor where the page of payouts starts
   * @return the payouts
   */
  @McpTool(
      name = "dishpatch_list_payouts",
      title = "Payouts to the bank",
      description =
          "Tells when the next payout to the bank arrives and how much it is, what is still"
              + " processing, and this month's totals of card payments, by location. With one"
              + " location it also lists the latest payouts and what each is made of. Only an owner"
              + " can ask.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Payouts to the bank",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  @PreAuthorize("hasRole('OWNER')")
  public PayoutsAnswer listPayouts(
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
    return new PayoutsAnswer(
        chosen.stream()
            .limit(MOST_PAYOUT_LOCATIONS)
            .map(place -> payoutsOf(place, one, cursor, person))
            .toList(),
        Math.max(0, chosen.size() - MOST_PAYOUT_LOCATIONS));
  }

  /** One location without a Stripe account must not hide what the others are paid. */
  private LocationPayouts payoutsOf(
      NamedLocation place, boolean listed, @Nullable String cursor, StaffMember person) {
    Optional<String> after = listed ? ToolCursor.readText(cursor, person) : Optional.empty();
    try {
      Overview overview = payouts.overview(place.id());
      PayoutList page =
          listed
              ? payouts.list(place.id(), after, PAYOUTS_LISTED)
              : new PayoutList(List.of(), false);
      return LocationPayouts.of(
          place,
          overview,
          listed ? page.payouts().stream().map(ListedPayout::of).toList() : null,
          page.hasMore() && !page.payouts().isEmpty()
              ? ToolCursor.write(page.payouts().getLast().payout().id(), person)
              : null);
    } catch (DomainException unanswered) {
      return LocationPayouts.unknown(place, unanswered.getBody().getDetail());
    }
  }

  /**
   * Money given back.
   *
   * @param location only this location
   * @param cursor where the page starts
   * @return the refunds, newest first
   */
  @McpTool(
      name = "dishpatch_list_refunds",
      title = "Refunds",
      description =
          "Lists refunds, newest first, twenty to a page: the order, how much, why, and"
              + " whether the money has gone back. For the refunds of a period in one figure, use"
              + " the sales summary.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Refunds",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public RefundsAnswer listRefunds(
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
    List<NamedLocation> chosen = locations.chooseWithArchived(person, location);
    RefundPage page =
        refunds.list(
            person,
            location == null || location.isBlank()
                ? Optional.empty()
                : Optional.of(chosen.getFirst().id()),
            ToolCursor.read(cursor, person).map(end -> new Position(end.at(), end.id())),
            PAGE_SIZE);
    Map<UUID, NamedLocation> byId =
        chosen.stream().collect(Collectors.toMap(NamedLocation::id, Function.identity()));
    return new RefundsAnswer(
        chosen.stream().map(NamedLocation::name).toList(),
        page.refunds().stream()
            .map(refund -> ListedRefund.of(refund, byId.get(refund.refund().getLocationId())))
            .toList(),
        page.next()
            .map(end -> ToolCursor.write(new TimeIdCursor(end.at(), end.id()), person))
            .orElse(null));
  }

  /**
   * Card payments that guests dispute with their bank.
   *
   * @param location only this location
   * @param cursor where the page starts, with one location
   * @return the disputes, newest first
   */
  @McpTool(
      name = "dishpatch_list_disputes",
      title = "Card disputes",
      description =
          "Lists card payments that guests disputed with their bank, newest first, by location: the"
              + " order, the amount, the reason, where it stands, and until when evidence can be"
              + " sent. The latest ten of each location, or with one location all of them, twenty"
              + " to a page.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Card disputes",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public DisputesAnswer listDisputes(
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
    List<NamedLocation> chosen = locations.chooseWithArchived(person, location);
    boolean one = chosen.size() == 1;
    int start = one ? ToolCursor.page(cursor, person) : 0;
    int size = one ? PAGE_SIZE : DISPUTES_LISTED;
    List<ListedDispute> found = new ArrayList<>();
    long count = 0;
    String next = null;
    for (NamedLocation place : chosen.stream().limit(MOST_DISPUTE_LOCATIONS).toList()) {
      Page<LocationDispute> page =
          disputes.list(
              place.id(),
              person,
              PageRequest.of(
                  start, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
      page.forEach(dispute -> found.add(ListedDispute.of(dispute, place)));
      count += page.getTotalElements();
      next = one ? ToolCursor.nextPage(page, person) : null;
    }
    return new DisputesAnswer(
        chosen.stream().limit(MOST_DISPUTE_LOCATIONS).map(NamedLocation::name).toList(),
        count,
        found,
        next,
        Math.max(0, chosen.size() - MOST_DISPUTE_LOCATIONS));
  }

  private static List<String> text(List<Money> amounts) {
    return amounts.stream().map(ToolText::money).toList();
  }

  /**
   * Payouts by location.
   *
   * @param locations each location's
   * @param locationsLeftOut how many more there are; name one to see its payouts
   */
  public record PayoutsAnswer(List<LocationPayouts> locations, int locationsLeftOut) {}

  /**
   * What goes to one location's bank.
   *
   * @param location the location
   * @param timeZone the zone of its days
   * @param notKnown why nothing can be told; left out when it can
   * @param nextPayout the next to arrive; left out when none is on its way
   * @param stillProcessing card payments that are not ready to be paid out
   * @param readyForPayout what the next payouts are made from
   * @param month this month so far
   * @param latest the latest payouts, newest first; left out when the answer covers more locations
   * @param nextCursor gets the payouts before these; left out on the last page
   */
  public record LocationPayouts(
      String location,
      String timeZone,
      @Nullable String notKnown,
      @Nullable NextPayout nextPayout,
      List<String> stillProcessing,
      List<String> readyForPayout,
      @Nullable Month month,
      @Nullable List<ListedPayout> latest,
      @Nullable String nextCursor) {

    static LocationPayouts of(
        NamedLocation place,
        Overview overview,
        @Nullable List<ListedPayout> latest,
        @Nullable String nextCursor) {
      return new LocationPayouts(
          place.name(),
          place.timeZone().getId(),
          null,
          overview.nextPayout().map(NextPayout::of).orElse(null),
          text(overview.processing()),
          text(overview.available()),
          new Month(
              overview.month().from().toString(),
              overview.month().payouts(),
              ToolText.money(overview.month().paidOut()),
              ToolText.money(overview.month().cardSales()),
              ToolText.money(overview.month().processingFees())),
          latest,
          nextCursor);
    }

    static LocationPayouts unknown(NamedLocation place, String why) {
      return new LocationPayouts(
          place.name(),
          place.timeZone().getId(),
          why,
          null,
          List.of(),
          List.of(),
          null,
          null,
          null);
    }
  }

  /**
   * A payout on its way.
   *
   * @param arrives the day the bank should have it
   * @param amount how much
   * @param status whether it was sent
   */
  public record NextPayout(String arrives, String amount, PayoutStatus status) {

    static NextPayout of(Payout payout) {
      return new NextPayout(
          payout.arrivalDate().toString(), ToolText.money(payout.amount()), payout.status());
    }
  }

  /**
   * A month so far.
   *
   * @param from its first day
   * @param payouts how many payouts arrived
   * @param paidOut what they came to
   * @param cardSales card payments taken
   * @param processingFees what card processing cost on them
   */
  public record Month(
      String from, int payouts, String paidOut, String cardSales, String processingFees) {}

  /**
   * One payout.
   *
   * @param arrives the day the bank has or should have it
   * @param amount how much
   * @param status where it stands
   * @param problem why it failed; left out when it didn't
   * @param madeOf what adds up to it; left out for one made by hand or too large to add up here
   */
  public record ListedPayout(
      String arrives,
      String amount,
      PayoutStatus status,
      @Nullable String problem,
      @Nullable MadeOf madeOf) {

    static ListedPayout of(PayoutSummary summary) {
      Payout payout = summary.payout();
      return new ListedPayout(
          payout.arrivalDate().toString(),
          ToolText.money(payout.amount()),
          payout.status(),
          payout.failure().orElse(null),
          summary.parts().map(MadeOf::of).orElse(null));
    }
  }

  /**
   * What adds up to a payout. Money taken off is negative.
   *
   * @param payments how many card payments
   * @param sales what they came to
   * @param refunds given back
   * @param disputes taken or returned for disputes
   * @param fees card processing and service fees
   * @param other anything else
   */
  public record MadeOf(
      int payments, String sales, String refunds, String disputes, String fees, String other) {

    static MadeOf of(PayoutParts parts) {
      return new MadeOf(
          parts.payments(),
          ToolText.money(parts.sales()),
          ToolText.money(parts.refunds()),
          ToolText.money(parts.disputes()),
          ToolText.money(parts.fees()),
          ToolText.money(parts.other()));
    }
  }

  /**
   * Refunds.
   *
   * @param locations the locations looked at
   * @param refunds this page of them, newest first
   * @param nextCursor gets the next page; left out on the last
   */
  public record RefundsAnswer(
      List<String> locations, List<ListedRefund> refunds, @Nullable String nextCursor) {}

  /**
   * One refund.
   *
   * @param orderNumber the order it is for
   * @param location where that was placed
   * @param amount how much
   * @param status whether the money went back
   * @param reason why, as staff wrote it
   * @param madeAt when, on the location's clock
   */
  public record ListedRefund(
      String orderNumber,
      String location,
      String amount,
      RefundStatus status,
      String reason,
      String madeAt) {

    static ListedRefund of(RecentRefund listed, NamedLocation place) {
      return new ListedRefund(
          listed.orderNumber(),
          place.name(),
          ToolText.money(listed.refund().getAmount()),
          listed.refund().getStatus(),
          listed.refund().getReason(),
          ToolText.time(listed.refund().getCreatedAt(), place.timeZone()));
    }
  }

  /**
   * Disputes.
   *
   * @param locations the locations looked at
   * @param count how many disputes these ever had
   * @param disputes each location's latest, newest first; name a location to see all of its own
   * @param nextCursor gets the next page of the one location; left out on the last
   * @param locationsLeftOut how many more locations there are; name one to see its disputes
   */
  public record DisputesAnswer(
      List<String> locations,
      long count,
      List<ListedDispute> disputes,
      @Nullable String nextCursor,
      int locationsLeftOut) {}

  /**
   * One dispute.
   *
   * @param orderNumber the order it is about
   * @param location where that was placed
   * @param amount what is disputed
   * @param reason why, in the card network's words
   * @param status where it stands
   * @param openedAt when it was opened, on the location's clock
   * @param evidenceDueBy until when evidence can be sent; left out when none is asked for
   * @param outcome how it ended; left out while it is open
   */
  public record ListedDispute(
      String orderNumber,
      String location,
      String amount,
      String reason,
      DisputeStatus status,
      String openedAt,
      @Nullable String evidenceDueBy,
      @Nullable DisputeOutcome outcome) {

    static ListedDispute of(LocationDispute listed, NamedLocation place) {
      return new ListedDispute(
          listed.orderNumber(),
          place.name(),
          ToolText.money(listed.dispute().amount()),
          listed.dispute().reason(),
          listed.dispute().status(),
          ToolText.time(listed.dispute().openedAt(), place.timeZone()),
          listed
              .dispute()
              .evidenceDueBy()
              .map(due -> ToolText.time(due, place.timeZone()))
              .orElse(null),
          listed.dispute().outcome().orElse(null));
    }
  }
}
