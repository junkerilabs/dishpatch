package dev.manish.dishpatch.reservation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Set;

/**
 * What a location accepts as a booking (KAN-299). There is no floor plan: one limit on the guests
 * booked at the same time stands in for a table list, and the restaurant decides who sits where.
 *
 * @param enabled whether guests may book at all
 * @param slotMinutes the gap between bookable times
 * @param stayMinutes how long a party usually stays, and so how long it counts toward the limit
 * @param minPartySize the smallest party that may book
 * @param maxPartySize the largest party that may book; larger ones contact the restaurant
 * @param guestLimit the most guests booked at the same time; 0 until the location sets it
 * @param minNoticeMinutes how long before its time a booking must be made
 * @param maxDaysAhead how many days ahead of today a guest may book
 */
@Embeddable
public record BookingRules(
    @Column(nullable = false) boolean enabled,
    @Column(nullable = false) int slotMinutes,
    @Column(nullable = false) int stayMinutes,
    @Column(nullable = false) int minPartySize,
    @Column(nullable = false) int maxPartySize,
    @Column(nullable = false) int guestLimit,
    @Column(nullable = false) int minNoticeMinutes,
    @Column(nullable = false) int maxDaysAhead) {

  /** The gaps a location may choose between bookable times, as other reservation systems offer. */
  public static final Set<Integer> SLOT_CHOICES = Set.of(15, 30, 60);

  /**
   * What a location without settings has: reservations off, a time every 30 minutes, 90 minute
   * stays, parties of 1 to 8, an hour's notice and two weeks ahead.
   */
  public static final BookingRules DEFAULT = new BookingRules(false, 30, 90, 1, 8, 0, 60, 14);
}
