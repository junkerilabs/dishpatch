package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.AuditLog.Filter;
import dev.manish.dishpatch.identity.application.RestaurantActivity;
import dev.manish.dishpatch.identity.application.RestaurantActivity.Done;
import dev.manish.dishpatch.identity.domain.ActorType;
import dev.manish.dishpatch.shared.mcp.RestaurantDefaults;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolPeriod;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;

/**
 * What a chat assistant may ask about who did what (KAN-398). From which address or device is in
 * the admin alone.
 */
@Component
public class ActivityTools {

  private static final int PAGE_SIZE = 30;

  private final ToolCaller caller;
  private final RestaurantDefaults defaults;
  private final RestaurantActivity activity;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param defaults the restaurant's time zone
   * @param activity reads the log
   */
  ActivityTools(ToolCaller caller, RestaurantDefaults defaults, RestaurantActivity activity) {
    this.caller = caller;
    this.defaults = defaults;
    this.activity = activity;
  }

  /**
   * What people did in the admin.
   *
   * @param from the first day
   * @param to the last day
   * @param action only this
   * @param cursor where the page starts
   * @return what was done, newest first
   */
  @McpTool(
      name = "dishpatch_list_activity",
      title = "Activity log",
      description =
          "Shows who did what in the restaurant's admin, newest first, thirty to a page: sign-ins,"
              + " changes to the menu, prices, staff and settings, refunds and more, with the"
              + " person's name and role. It says that something was changed and not what it was"
              + " before. Only an owner can ask.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Activity log",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  @PreAuthorize("hasRole('OWNER')")
  public ActivityAnswer listActivity(
      @McpToolParam(
              required = false,
              description = "The first day, such as 2026-03-01. Leave out both days for all.")
          @Nullable LocalDate from,
      @McpToolParam(required = false, description = "The last day.") @Nullable LocalDate to,
      @McpToolParam(
              required = false,
              description =
                  "Only this action, written as an earlier answer has it, such as"
                      + " MENU_PRICE_CHANGED.")
          @Nullable String action,
      @McpToolParam(
              required = false,
              description =
                  "The nextCursor of the previous answer, for the page after it. Keep the rest the"
                      + " same.")
          @Nullable String cursor) {
    StaffMember person = caller.person();
    ZoneId zone = defaults.of(person).timeZone();
    ToolPeriod period = ToolPeriod.of(from, to, List.of(zone));
    Page<Done> page =
        activity.page(
            new Filter(
                action == null || action.isBlank() ? null : action.strip(),
                null,
                period.start().orElse(null),
                period.end().orElse(null)),
            PageRequest.of(ToolCursor.page(cursor, person), PAGE_SIZE));
    return new ActivityAnswer(
        period.text(),
        zone.getId(),
        page.getTotalElements(),
        page.getContent().stream().map(done -> Activity.of(done, zone)).toList(),
        ToolCursor.nextPage(page, person));
  }

  /**
   * What was done.
   *
   * @param period the days asked about
   * @param timeZone the zone of the days and times
   * @param count how many entries there are in all
   * @param entries this page of them, newest first
   * @param nextCursor gets the next page; left out on the last
   */
  public record ActivityAnswer(
      String period,
      String timeZone,
      long count,
      List<Activity> entries,
      @Nullable String nextCursor) {}

  /**
   * One entry.
   *
   * @param at when
   * @param action what was done
   * @param outcome whether it worked
   * @param about what kind of thing it was done to; left out when to nothing in particular
   * @param doneBy the staff member's name, or what else did it; left out for a guest
   * @param role the staff member's role; left out for anyone else
   * @param guestName the guest who did it; left out for anyone else
   */
  public record Activity(
      String at,
      String action,
      AuditEvent.Outcome outcome,
      @Nullable String about,
      @Nullable String doneBy,
      @Nullable String role,
      @Nullable String guestName) {

    static Activity of(Done done, ZoneId zone) {
      boolean guest = done.name().isPresent() && done.staffRole().isEmpty();
      return new Activity(
          ToolText.time(done.entry().getCreatedAt(), zone),
          done.entry().getAction(),
          done.entry().getOutcome(),
          done.entry().getTargetType().orElse(null),
          guest ? null : done.name().orElseGet(() -> unnamed(done.entry().getActorType())),
          done.staffRole().orElse(null),
          guest ? done.name().get() : null);
    }

    private static String unnamed(ActorType type) {
      return switch (type) {
        case OPERATOR -> "the platform's support team";
        case DEVICE -> "a paired till or kitchen screen";
        case SYSTEM -> "nobody who was signed in";
        case USER -> "someone whose account is gone";
      };
    }
  }
}
