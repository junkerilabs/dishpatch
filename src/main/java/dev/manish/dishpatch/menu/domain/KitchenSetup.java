package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * How a location's kitchen works (KAN-369): when a ticket counts as late, and the colors of the
 * comments under a dish. Its version stands for the whole setup, the stations and what each makes
 * included, so every change goes through {@link #change}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "kitchen_setups")
public class KitchenSetup extends TenantOwnedEntity {

  /** The longest time before a ticket is late, in minutes. */
  public static final int LATE_MAX = 240;

  /**
   * The words that color a comment until a manager chooses others: how spicy the guest wants it.
   */
  public static final List<WordColor> USUAL_WORDS =
      List.of(
          new WordColor("mild", KitchenColor.BLUE),
          new WordColor("medium", KitchenColor.ORANGE),
          new WordColor("spicy", KitchenColor.RED),
          new WordColor("hot", KitchenColor.RED));

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private int lateYellowMinutes;

  @Column(nullable = false)
  private int lateRedMinutes;

  @Enumerated(EnumType.STRING)
  private KitchenColor commentColor;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private List<WordColor> commentWords = USUAL_WORDS;

  @Column(nullable = false)
  private boolean expoMarksReady = true;

  // Raises the version when only the stations changed.
  @Column(nullable = false)
  private Instant changedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected KitchenSetup() {}

  /**
   * The setup of a location that had none.
   *
   * @param locationId the location
   */
  public KitchenSetup(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Changes when a ticket is late, or records that the stations changed.
   *
   * @param yellowMinutes the minutes until a ticket turns yellow, from 1
   * @param redMinutes the minutes until it turns red, more than the yellow ones
   * @param now the time
   */
  public void change(int yellowMinutes, int redMinutes, Instant now) {
    if (yellowMinutes < 1 || redMinutes <= yellowMinutes || redMinutes > LATE_MAX) {
      throw new IllegalArgumentException("A ticket turns yellow, then red, within 240 minutes");
    }
    this.lateYellowMinutes = yellowMinutes;
    this.lateRedMinutes = redMinutes;
    this.changedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * Chooses the colors of the comments under a dish.
   *
   * @param all the color of a comment that nothing else colors, or empty for the usual one
   * @param words the words that color a comment, the first that fits winning
   */
  public void colorComments(Optional<KitchenColor> all, List<WordColor> words) {
    this.commentColor = all.orElse(null);
    this.commentWords = List.copyOf(words);
  }

  /**
   * Chooses what expo's bump means for the order.
   *
   * @param ready whether it makes the order ready; otherwise staff do that at the till
   */
  public void letExpoMarkReady(boolean ready) {
    this.expoMarksReady = ready;
  }

  /**
   * How long until a ticket turns yellow.
   *
   * @return the minutes
   */
  public int getLateYellowMinutes() {
    return lateYellowMinutes;
  }

  /**
   * How long until a ticket turns red.
   *
   * @return the minutes
   */
  public int getLateRedMinutes() {
    return lateRedMinutes;
  }

  /**
   * The color of a comment that nothing else colors.
   *
   * @return the color, or empty for the usual one
   */
  public Optional<KitchenColor> getCommentColor() {
    return Optional.ofNullable(commentColor);
  }

  /**
   * The words that color a comment.
   *
   * @return the words, the first that fits winning
   */
  public List<WordColor> getCommentWords() {
    return List.copyOf(commentWords);
  }

  /**
   * Whether expo's bump makes an order ready.
   *
   * @return false when staff do that at the till
   */
  public boolean isExpoMarksReady() {
    return expoMarksReady;
  }

  /**
   * The version that {@code If-Match} checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
