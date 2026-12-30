package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.AdminLocation;
import dev.manish.dishpatch.location.application.LocationManagement;
import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about the restaurant as a whole (KAN-396). */
@Component
public class RestaurantTools {

  private static final int MOST_LOCATIONS = 100;

  private final ToolCaller caller;
  private final RestaurantNames names;
  private final LocationManagement locations;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param names the restaurant's name
   * @param locations its locations
   */
  RestaurantTools(ToolCaller caller, RestaurantNames names, LocationManagement locations) {
    this.caller = caller;
    this.names = names;
    this.locations = locations;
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
              + " may ask about, with each one's time zone and currency. Start here when the person"
              + " names a location, or to see which there are.",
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
    Page<AdminLocation> page =
        locations.list(person, PageRequest.of(0, MOST_LOCATIONS, Sort.by("name", "id")));
    return new RestaurantAnswer(
        names.current(),
        person.everyLocation() ? "every location" : "only the locations this manager runs",
        page.map(LocationAnswer::of).getContent(),
        page.getTotalElements() - page.getNumberOfElements());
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
      String name, String covers, List<LocationAnswer> locations, long locationsLeftOut) {}

  /**
   * One location.
   *
   * @param name its name, which other tools take as their location
   * @param city where it is
   * @param timeZone the zone its days and times are in
   * @param currency the currency of its money
   */
  public record LocationAnswer(String name, String city, String timeZone, String currency) {

    static LocationAnswer of(AdminLocation location) {
      return new LocationAnswer(
          location.name(),
          location.address().city(),
          location.timeZone().getId(),
          location.currency().getCurrencyCode());
    }
  }
}
