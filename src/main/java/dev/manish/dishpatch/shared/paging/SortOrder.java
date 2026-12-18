package dev.manish.dishpatch.shared.paging;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.Sort;

/**
 * The sort a client asked for, read from repeatable {@code ?sort=createdAt,desc} parameters and
 * checked against the endpoint's allow-list.
 *
 * <p>The last key is always the id, so rows with equal values keep a fixed order and pages neither
 * repeat nor skip items. The id takes the direction of the key before it, which keeps keyset
 * queries to a single comparison direction per index.
 *
 * @param fields the sort keys in order, ending with the id
 */
public record SortOrder(List<SortField> fields) {

  /** The property that ends every sort. */
  public static final String ID = "id";

  private static final String PARAMETER = "sort";

  /** Copies the keys so the sort cannot change after it is built. */
  public SortOrder {
    fields = List.copyOf(fields);
  }

  /**
   * Reads and checks the sort parameters of a request.
   *
   * @param parameters the values of the {@code sort} parameter, each {@code property} or {@code
   *     property,asc|desc}; empty to use the default
   * @param allowed the properties the endpoint allows
   * @param defaultSort the endpoint's default sort, keys separated by semicolons
   * @return the sort, ending with the id
   * @throws InvalidPageRequestException if a property is not allowed, repeats, or the direction is
   *     not asc or desc
   */
  public static SortOrder parse(List<String> parameters, Set<String> allowed, String defaultSort) {
    List<String> keys = parameters;
    if (keys.isEmpty() && !defaultSort.isEmpty()) {
      keys = List.of(defaultSort.split(";"));
    }
    List<SortField> fields = new ArrayList<>(keys.size() + 1);
    Set<String> seen = new HashSet<>();
    for (String key : keys) {
      SortField field = parseKey(key, allowed);
      if (!seen.add(field.property())) {
        throw new InvalidPageRequestException(PARAMETER, "a property is listed more than once");
      }
      fields.add(field);
    }
    if (!seen.contains(ID)) {
      SortField.Direction direction =
          fields.isEmpty() ? SortField.Direction.ASC : fields.getLast().direction();
      fields.add(new SortField(ID, direction));
    }
    return new SortOrder(fields);
  }

  /**
   * Parses one {@code property} or {@code property,direction} sort key.
   *
   * @param key the raw key from the request
   * @param allowed the properties the endpoint can sort by
   * @return the parsed field, ascending when no direction is given
   * @throws InvalidPageRequestException if the property is not allowed or the direction is invalid
   */
  private static SortField parseKey(String key, Set<String> allowed) {
    String[] parts = key.split(",", -1);
    if (parts.length > 2) {
      throw new InvalidPageRequestException(PARAMETER, "expected property or property,direction");
    }
    String property = parts[0].strip();
    if (!ID.equals(property) && !allowed.contains(property)) {
      throw new InvalidPageRequestException(PARAMETER, "the property is not sortable here");
    }
    SortField.Direction direction = SortField.Direction.ASC;
    if (parts.length == 2) {
      direction =
          switch (parts[1].strip().toLowerCase(Locale.ROOT)) {
            case "asc" -> SortField.Direction.ASC;
            case "desc" -> SortField.Direction.DESC;
            default ->
                throw new InvalidPageRequestException(PARAMETER, "direction must be asc or desc");
          };
    }
    return new SortField(property, direction);
  }

  /**
   * The same sort for a Spring Data query.
   *
   * @return the Spring Data sort
   */
  public Sort toSort() {
    return Sort.by(
        fields.stream()
            .map(field ->
                new Sort.Order(
                    field.direction() == SortField.Direction.DESC
                        ? Sort.Direction.DESC
                        : Sort.Direction.ASC,
                    field.property()))
            .toList());
  }
}
