package dev.manish.dishpatch.location;

import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The locations a person works at, by the names they call them, for answers that hold no ids
 * (KAN-397). Someone else's location reads as one that doesn't exist.
 */
public interface NamedLocations {

  /**
   * All of a person's locations that are open for business.
   *
   * @param person who is asking
   * @return the locations by name; none when they have none
   */
  List<NamedLocation> all(StaffMember person);

  /**
   * The locations to answer about.
   *
   * @param person who is asking
   * @param name the location they named, or nothing for all of theirs
   * @return the locations by name, at least one
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} when they have
   *     none, or when none or more than one of theirs fits the name; it says which there are
   */
  List<NamedLocation> choose(StaffMember person, @Nullable String name);

  /**
   * The same with archived locations, for history that outlives them.
   *
   * @param person who is asking
   * @param name the location they named, or nothing for all of theirs
   * @return the locations by name, at least one, the archived ones last
   * @throws dev.manish.dishpatch.shared.error.DomainException as {@link #choose} does
   */
  List<NamedLocation> chooseWithArchived(StaffMember person, @Nullable String name);

  /**
   * One location.
   *
   * @param id its id, to read it with
   * @param name its name, with something to tell it apart when another has the same
   * @param city where it is
   * @param timeZone the zone its days and times are in
   * @param currency the currency of its money
   * @param archived whether it is closed for good
   */
  record NamedLocation(
      UUID id, String name, String city, ZoneId timeZone, Currency currency, boolean archived) {}
}
