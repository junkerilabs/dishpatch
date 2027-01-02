package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Adds rows to the current tenant's points ledger, finds them by their unique key, and reads a
 * member's history and qualifying points and an order's rows still to reverse.
 */
public interface LedgerEntryRepository extends Repository<LedgerEntry, UUID> {

  /**
   * Adds a row and writes it at once, so a duplicate key fails here rather than at commit.
   *
   * @param entry the new row
   * @return the saved row
   */
  LedgerEntry saveAndFlush(LedgerEntry entry);

  /**
   * Finds a row by id.
   *
   * @param id the row's id
   * @return the row, or empty when the current tenant has none with that id
   */
  Optional<LedgerEntry> findById(UUID id);

  /**
   * Finds the row with a unique key (V400), to answer a repeated posting with the first row.
   *
   * @param key the key
   * @return the row, or empty when nothing was posted with that key
   */
  default Optional<LedgerEntry> findByKey(LedgerPosting.Key key) {
    return findByKey(key.source(), key.sourceId(), key.type(), key.sourceKey());
  }

  /**
   * Finds the row with a unique key, given as its parts.
   *
   * @param source what caused the row
   * @param sourceId the id of the record that caused it
   * @param type the kind of change
   * @param sourceKey the key that tells rows of one type from one source apart
   * @return the row, or empty when nothing was posted with that key
   */
  @Query(
      """
      select e from LedgerEntry e
       where e.sourceType = :source and e.sourceId = :sourceId
         and e.entryType = :type and e.sourceKey = :sourceKey
      """)
  Optional<LedgerEntry> findByKey(
      @Param("source") LedgerEntry.Source source,
      @Param("sourceId") UUID sourceId,
      @Param("type") LedgerEntry.Type type,
      @Param("sourceKey") String sourceKey);

  /**
   * One window of a member's history, scrolled by keyset so a long history pages in constant time
   * (ADR 0012). The member's index serves the order newest first.
   *
   * @param memberId the member
   * @param types the types to include
   * @param position where the previous window ended, or the start
   * @param sort the order, ending with the id so windows are stable
   * @param limit the most rows in the window
   * @return the rows, and whether more follow
   */
  Window<LedgerEntry> findByMemberIdAndEntryTypeIn(
      UUID memberId,
      Collection<LedgerEntry.Type> types,
      ScrollPosition position,
      Sort sort,
      Limit limit);

  /**
   * The sum of a member's rows of some types since a time: their qualifying points when the types
   * are those that count toward a tier.
   *
   * @param memberId the member
   * @param types the types to add up
   * @param since the start of the window
   * @return the sum, possibly below zero; zero when there are no rows
   */
  @Query(
      """
      select coalesce(sum(e.points), 0) from LedgerEntry e
       where e.memberId = :memberId and e.entryType in :types and e.createdAt >= :since
      """)
  long sumSince(
      @Param("memberId") UUID memberId,
      @Param("types") Collection<LedgerEntry.Type> types,
      @Param("since") Instant since);

  /**
   * The points a member of staff added by hand since a time, across all members (KAN-261).
   *
   * @param staffId the member of staff
   * @param since the start of the window
   * @return the sum of their positive adjustments; zero when there are none
   */
  default long addedBySince(UUID staffId, Instant since) {
    return sumAddedBySince(staffId, LedgerEntry.Type.ADJUSTMENT, since);
  }

  /**
   * The points of one type a member of staff added since a time; see {@link #addedBySince}.
   *
   * @param staffId the member of staff
   * @param type {@link LedgerEntry.Type#ADJUSTMENT}
   * @param since the start of the window
   * @return the sum of their positive rows of that type
   */
  @Query(
      """
      select coalesce(sum(e.points), 0) from LedgerEntry e
       where e.createdBy = :staffId and e.entryType = :type and e.points > 0
         and e.createdAt >= :since
      """)
  long sumAddedBySince(
      @Param("staffId") UUID staffId,
      @Param("type") LedgerEntry.Type type,
      @Param("since") Instant since);

  /**
   * How many adjustments a member of staff made since a time, either way (KAN-261).
   *
   * @param staffId the member of staff
   * @param since the start of the window
   * @return the count
   */
  default long adjustmentsBySince(UUID staffId, Instant since) {
    return countBySince(staffId, LedgerEntry.Type.ADJUSTMENT, since);
  }

  /**
   * How many rows of one type a member of staff made since a time; see {@link #adjustmentsBySince}.
   *
   * @param staffId the member of staff
   * @param type {@link LedgerEntry.Type#ADJUSTMENT}
   * @param since the start of the window
   * @return the count
   */
  @Query(
      """
      select count(e) from LedgerEntry e
       where e.createdBy = :staffId and e.entryType = :type and e.createdAt >= :since
      """)
  long countBySince(
      @Param("staffId") UUID staffId,
      @Param("type") LedgerEntry.Type type,
      @Param("since") Instant since);

  /**
   * How many rows of one type an order has, reversed ones included.
   *
   * @param orderId the order
   * @param entryType the type
   * @return the count
   */
  int countByOrderIdAndEntryType(UUID orderId, LedgerEntry.Type entryType);

  /**
   * An order's rows of some types, oldest first.
   *
   * @param orderId the order
   * @param types the types
   * @return the rows
   */
  @BoundedResult("the points rows of one order")
  @Query(
      """
      select e from LedgerEntry e
       where e.orderId = :orderId and e.entryType in :types
       order by e.createdAt, e.id
      """)
  List<LedgerEntry> findOfOrder(
      @Param("orderId") UUID orderId, @Param("types") Collection<LedgerEntry.Type> types);

  /**
   * An order's rows of some types that no row reverses yet, oldest first: what a cancel or refund
   * still has to reverse.
   *
   * @param orderId the order
   * @param types the types to include
   * @return the rows
   */
  @BoundedResult("one order's rows: its redemption, earn, bonuses and signup bonus")
  @Query(
      """
      select e from LedgerEntry e
       where e.orderId = :orderId and e.entryType in :types
         and not exists (select x.id from LedgerEntry x where x.reversesEntryId = e.id)
       order by e.createdAt, e.id
      """)
  List<LedgerEntry> findUnreversed(
      @Param("orderId") UUID orderId, @Param("types") Collection<LedgerEntry.Type> types);
}
