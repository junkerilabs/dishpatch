package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.order.application.Customers;
import dev.manish.dishpatch.order.application.Customers.Customer;
import dev.manish.dishpatch.order.application.Customers.CustomerFilter;
import dev.manish.dishpatch.order.application.Customers.CustomerPage;
import dev.manish.dishpatch.order.application.Customers.CustomerSort;
import dev.manish.dishpatch.order.application.Customers.Segment;
import dev.manish.dishpatch.shared.mcp.RestaurantDefaults;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about guests (KAN-398): who they are, not how to reach them. */
@Component
public class GuestTools {

  private static final int PAGE_SIZE = 20;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final RestaurantDefaults defaults;
  private final Customers customers;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param defaults the restaurant's time zone
   * @param customers reads the guests
   */
  GuestTools(
      ToolCaller caller,
      NamedLocations locations,
      RestaurantDefaults defaults,
      Customers customers) {
    this.caller = caller;
    this.locations = locations;
    this.defaults = defaults;
    this.customers = customers;
  }

  /**
   * The people who ordered.
   *
   * @param location only those who ordered there
   * @param who which of them
   * @param sortBy who comes first
   * @param cursor where the page starts
   * @return the guests
   */
  @McpTool(
      name = "dishpatch_list_guests",
      title = "Guests who ordered",
      description =
          "Lists the people who ordered, twenty to a page: name, number of orders, what they spent,"
              + " first and last order, and their rewards points and tier. Also counts regulars,"
              + " new guests and those not seen lately. It never has emails, phone numbers or"
              + " addresses: these are in the restaurant's admin.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Guests who ordered",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public GuestsAnswer listGuests(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location,
      @McpToolParam(
              required = false,
              description =
                  "Which guests: REGULARS ordered three times or more in six months,"
                      + " NOT_SEEN_LATELY not for 60 days, MEMBERS are in the rewards program."
                      + " Leave it out for all.")
          @Nullable Segment who,
      @McpToolParam(
              required = false,
              description = "Who comes first: the last to order, unless SPENT or ORDERS.")
          @Nullable CustomerSort sortBy,
      @McpToolParam(
              required = false,
              description =
                  "The nextCursor of the previous answer, for the page after it. Keep the rest the"
                      + " same.")
          @Nullable String cursor) {
    StaffMember person = caller.person();
    List<NamedLocation> chosen = locations.choose(person, location);
    boolean one = location != null && !location.isBlank();
    ZoneId zone = one ? chosen.getFirst().timeZone() : defaults.of(person).timeZone();
    int page = ToolCursor.page(cursor, person);
    CustomerPage found =
        customers.page(
            person,
            new CustomerFilter(
                Objects.requireNonNullElse(who, Segment.ALL),
                Optional.empty(),
                one ? Optional.of(chosen.getFirst().id()) : Optional.empty(),
                Objects.requireNonNullElse(sortBy, CustomerSort.LAST_ORDER)),
            page,
            PAGE_SIZE);
    Currency currency =
        found.currency().map(Currency::getInstance).orElse(chosen.getFirst().currency());
    return new GuestsAnswer(
        "everything on record",
        chosen.stream().map(NamedLocation::name).toList(),
        zone.getId(),
        found.counts().all(),
        found.counts().newThisMonth(),
        found.counts().regulars(),
        found.counts().notSeenLately(),
        found.counts().members(),
        found.customers().stream().map(guest -> ListedGuest.of(guest, zone, currency)).toList(),
        found.customers().size() == PAGE_SIZE
            ? ToolCursor.write(Integer.toString(page + 1), person)
            : null);
  }

  /**
   * Guests.
   *
   * @param period the time their orders and spending are counted over
   * @param locations the locations whose orders count
   * @param timeZone the zone of the days
   * @param count how many guests ever ordered
   * @param newThisMonth how many ordered for the first time this month
   * @param regulars how many ordered three times or more in six months
   * @param notSeenLately how many did not order for 60 days
   * @param rewardsMembers how many are in the rewards program
   * @param guests this page of the ones asked for
   * @param nextCursor gets the next page; left out on the last
   */
  public record GuestsAnswer(
      String period,
      List<String> locations,
      String timeZone,
      long count,
      long newThisMonth,
      long regulars,
      long notSeenLately,
      long rewardsMembers,
      List<ListedGuest> guests,
      @Nullable String nextCursor) {}

  /**
   * One guest.
   *
   * @param guestName their name; left out when a till took their orders without one
   * @param orders how often they ordered; cancelled and unpaid orders don't count
   * @param spent what they spent, less refunds
   * @param firstOrder the day of their first order
   * @param lastOrder the day of their last
   * @param rewardsPoints the points they hold; left out when they are no member
   * @param rewardsTier their tier; left out when they have none
   */
  public record ListedGuest(
      @Nullable String guestName,
      int orders,
      String spent,
      String firstOrder,
      String lastOrder,
      @Nullable Integer rewardsPoints,
      @Nullable String rewardsTier) {

    static ListedGuest of(Customer guest, ZoneId zone, Currency currency) {
      return new ListedGuest(
          guest.row().name(),
          guest.row().orders(),
          ToolText.money(guest.row().spent(), currency),
          guest.row().firstOrderAt().atZone(zone).toLocalDate().toString(),
          guest.row().lastOrderAt().atZone(zone).toLocalDate().toString(),
          guest.standing().map(standing -> standing.points()).orElse(null),
          guest.standing().flatMap(standing -> standing.tier()).orElse(null));
    }
  }
}
