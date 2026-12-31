package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about the restaurant as a whole (KAN-396). */
@Component
public class RestaurantTools {

  private static final int MOST_LOCATIONS = 100;

  private final ToolCaller caller;
  private final RestaurantNames names;
  private final NamedLocations locations;
  private final Clock clock;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param names the restaurant's name
   * @param locations its locations
   * @param clock the current time
   */
  RestaurantTools(ToolCaller caller, RestaurantNames names, NamedLocations locations, Clock clock) {
    this.caller = caller;
    this.names = names;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * Which restaurant this is, and which of its locations the person may ask about.
   *
   * @return the restaurant
   */
  @McpTool(
      name = "dishpatch_get_restaurant",
      title = "Restaurant and its locations",
      description =
          "Names the restaurant this chat is connected to and the locations the signed-in person"
              + " may ask about, with each one's time zone, the time there now and its currency."
              + " Start here when the person names a location, or to see which there are.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Restaurant and its locations",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public RestaurantAnswer getRestaurant() {
    StaffMember person = caller.person();
    List<NamedLocation> theirs = locations.all(person);
    return new RestaurantAnswer(
        names.currentName(),
        person.everyLocation() ? "every location" : "only the locations this manager runs",
        theirs.stream().limit(MOST_LOCATIONS).map(this::answer).toList(),
        Math.max(0, theirs.size() - MOST_LOCATIONS));
  }

  private LocationAnswer answer(NamedLocation location) {
    return new LocationAnswer(
        location.name(),
        location.city(),
        location.timeZone().getId(),
        ToolText.time(clock.instant(), location.timeZone()),
        location.currency().getCurrencyCode());
  }

  /**
   * The restaurant.
   *
   * @param name its name
   * @param covers which locations the person may ask about
   * @param locations these locations, by name
   * @param locationsLeftOut how many more there are than are listed
   */
  public record RestaurantAnswer(
      String name, String covers, List<LocationAnswer> locations, int locationsLeftOut) {}

  /**
   * One location.
   *
   * @param name its name, which other tools take as their location
   * @param city where it is
   * @param timeZone the zone its days and times are in
   * @param timeNow what its clock shows now
   * @param currency the currency of its money
   */
  public record LocationAnswer(
      String name, String city, String timeZone, String timeNow, String currency) {}
}
