package dev.manish.dishpatch.printing.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.printing.application.Printers;
import dev.manish.dishpatch.printing.application.Printers.PrinterStatus;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrinterState;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolText;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about printers (KAN-397). */
@Component
public class PrinterTools {

  private static final int MOST_LOCATIONS = 20;
  private static final int MOST_AT_LOCATION = 20;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final Printers printers;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param printers reads the printers
   */
  PrinterTools(ToolCaller caller, NamedLocations locations, Printers printers) {
    this.caller = caller;
    this.locations = locations;
    this.printers = printers;
  }

  /**
   * The printers and whether each can print.
   *
   * @param location only this location
   * @return the printers
   */
  @McpTool(
      name = "dishpatch_list_printers",
      title = "Printers",
      description =
          "Lists the kitchen and receipt printers and whether each is working now: online or not,"
              + " when it was last heard from, and problems such as no paper or an open cover.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Printers",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public PrintersAnswer listPrinters(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location) {
    List<NamedLocation> chosen = locations.choose(caller.person(), location);
    List<PrinterAnswer> found = new ArrayList<>();
    long leftOut = 0;
    for (NamedLocation place : chosen.stream().limit(MOST_LOCATIONS).toList()) {
      Page<PrinterStatus> page =
          printers.list(place.id(), PageRequest.of(0, MOST_AT_LOCATION, Sort.by("name", "id")));
      page.forEach(printer -> found.add(PrinterAnswer.of(place, printer)));
      leftOut += page.getTotalElements() - page.getNumberOfElements();
    }
    return new PrintersAnswer(
        chosen.stream().limit(MOST_LOCATIONS).map(NamedLocation::name).toList(),
        found,
        leftOut,
        Math.max(0, chosen.size() - MOST_LOCATIONS));
  }

  /**
   * Printers.
   *
   * @param locations the locations looked at
   * @param printers their printers; a location without one has none here
   * @param printersLeftOut how many more printers these locations have
   * @param locationsLeftOut how many more locations there are; name one to see its printers
   */
  public record PrintersAnswer(
      List<String> locations,
      List<PrinterAnswer> printers,
      long printersLeftOut,
      int locationsLeftOut) {}

  /**
   * One printer.
   *
   * @param name what staff call it
   * @param location where it stands
   * @param prints kitchen tickets or receipts
   * @param setUp whether its set-up was finished; it prints nothing before
   * @param online whether it was heard from just now
   * @param lastHeardFrom when it last was; left out when never
   * @param problems what keeps it from printing, as it last said
   */
  public record PrinterAnswer(
      String name,
      String location,
      PrinterRole prints,
      boolean setUp,
      boolean online,
      @Nullable String lastHeardFrom,
      List<PrinterState.Problem> problems) {

    static PrinterAnswer of(NamedLocation place, PrinterStatus status) {
      Printer printer = status.printer();
      return new PrinterAnswer(
          printer.getName(),
          place.name(),
          printer.getRole(),
          printer.isClaimed(),
          status.online(),
          printer.getLastSeenAt().map(at -> ToolText.time(at, place.timeZone())).orElse(null),
          printer.state().problems().stream().sorted().toList());
    }
  }
}
