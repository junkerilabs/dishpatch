package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.infrastructure.LocationNameRows;
import dev.manish.dishpatch.location.infrastructure.LocationNameRows.Row;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds a person's locations by name (KAN-397). */
@Service
public class LocationNames implements NamedLocations {

  /** How many names a refusal lists; a longer list helps nobody choose. */
  static final int NAMES_LISTED = 30;

  private final LocationNameRows rows;

  /**
   * Creates the lookup.
   *
   * @param rows reads the names
   */
  LocationNames(LocationNameRows rows) {
    this.rows = rows;
  }

  @Override
  @Transactional(readOnly = true)
  public List<NamedLocation> all(StaffMember person) {
    List<Row> theirs = theirs(person, false);
    Map<String, Long> namesakes = namesakes(theirs);
    return theirs.stream().map(row -> named(row, namesakes)).toList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<NamedLocation> choose(StaffMember person, @Nullable String name) {
    return chosen(theirs(person, false), name);
  }

  @Override
  @Transactional(readOnly = true)
  public List<NamedLocation> chooseWithArchived(StaffMember person, @Nullable String name) {
    return chosen(theirs(person, true), name);
  }

  private List<Row> theirs(StaffMember person, boolean withArchived) {
    return rows.all().stream()
        .filter(row -> person.worksAt(row.id()))
        .filter(row -> withArchived || !row.archived())
        .sorted(Comparator.comparing(Row::archived))
        .toList();
  }

  private static List<NamedLocation> chosen(List<Row> theirs, @Nullable String name) {
    if (theirs.isEmpty()) {
      throw new DomainException(
          PlatformErrorCode.NOT_FOUND, "This person has no location to ask about");
    }
    Map<String, Long> namesakes = namesakes(theirs);
    if (name == null || name.isBlank()) {
      return theirs.stream().map(row -> named(row, namesakes)).toList();
    }
    String asked = name.strip().toLowerCase(Locale.ROOT);
    // The whole name wins over a part of one, so "Main" finds "Main" beside "Main Street".
    return Stream.<Predicate<Row>>of(
            row -> label(row, namesakes).toLowerCase(Locale.ROOT).equals(asked),
            row -> row.name().toLowerCase(Locale.ROOT).equals(asked) || row.slug().equals(asked),
            row -> row.name().toLowerCase(Locale.ROOT).contains(asked))
        .map(fits -> theirs.stream().filter(fits).toList())
        .filter(found -> !found.isEmpty())
        .findFirst()
        .filter(found -> found.size() == 1)
        .map(found -> List.of(named(found.getFirst(), namesakes)))
        .orElseThrow(() -> notOne(theirs, namesakes));
  }

  private static DomainException notOne(List<Row> theirs, Map<String, Long> namesakes) {
    return new DomainException(
        PlatformErrorCode.NOT_FOUND,
        "Not exactly one location has that name. The ones to choose from: %s"
            .formatted(
                theirs.stream()
                    .limit(NAMES_LISTED)
                    .map(row -> label(row, namesakes))
                    .collect(Collectors.joining("; "))));
  }

  private static Map<String, Long> namesakes(List<Row> theirs) {
    return theirs.stream().collect(Collectors.groupingBy(Row::name, Collectors.counting()));
  }

  private static NamedLocation named(Row row, Map<String, Long> namesakes) {
    return new NamedLocation(
        row.id(),
        label(row, namesakes),
        row.city(),
        row.timeZone(),
        row.currency(),
        row.archived());
  }

  private static String label(Row row, Map<String, Long> namesakes) {
    return namesakes.get(row.name()) == 1
        ? row.name()
        : "%s (%s)".formatted(row.name(), row.slug());
  }
}
