package dev.manish.dishpatch.loyalty.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The points an order earns, row by row: the order's own points and each campaign's bonus, with
 * what gave them. Saved with the order when it is placed, so later changes to the program never
 * change what the order earns.
 *
 * @param rows the rows, in the order the rules gave them; none for an order that earns nothing
 */
public record EarnBreakdown(List<Row> rows) {

  /** An order that earns nothing. */
  public static final EarnBreakdown NONE = new EarnBreakdown(List.of());

  /** Copies the rows. */
  public EarnBreakdown {
    rows = List.copyOf(rows);
  }

  /**
   * All the points the order earns.
   *
   * @return the sum of the rows
   */
  public int total() {
    return rows.stream().mapToInt(Row::points).sum();
  }

  /**
   * The order's own points, before campaign bonuses: what a multiplier campaign multiplies.
   *
   * @return the sum of the {@link Kind#EARN} rows
   */
  public int orderPoints() {
    return rows.stream().filter(row -> row.kind() == Kind.EARN).mapToInt(Row::points).sum();
  }

  /**
   * This breakdown followed by more rows.
   *
   * @param more the rows to add
   * @return the longer breakdown
   */
  public EarnBreakdown plus(List<Row> more) {
    List<Row> all = new ArrayList<>(rows);
    all.addAll(more);
    return new EarnBreakdown(all);
  }

  /** Where a row's points come from; the ledger posts each kind as its own entry type. */
  public enum Kind {
    /** The order's own points, with the tier multiplier. */
    EARN,
    /** A campaign's bonus. */
    CAMPAIGN_BONUS
  }

  /**
   * One row of the breakdown.
   *
   * @param kind where the points come from
   * @param points the points, at least 1
   * @param campaignId the campaign that gave a bonus, or {@code null} for the order's own points
   * @param label what the member sees, such as "Order points" or the campaign's name
   */
  public record Row(Kind kind, int points, UUID campaignId, String label) {

    /**
     * Checks the row.
     *
     * @throws IllegalArgumentException if the points are under 1, or a bonus has no campaign
     */
    public Row {
      Objects.requireNonNull(kind, "kind");
      Objects.requireNonNull(label, "label");
      if (points < 1 || (kind == Kind.CAMPAIGN_BONUS) != (campaignId != null)) {
        throw new IllegalArgumentException(
            "A row needs 1 or more points, and a campaign exactly when it is a bonus");
      }
    }
  }
}
