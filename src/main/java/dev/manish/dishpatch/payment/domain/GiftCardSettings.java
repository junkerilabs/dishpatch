package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Whether a restaurant sells gift cards (KAN-500). One row per tenant, saved the first time an
 * owner decides; until then it sells none.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "gift_card_settings")
public class GiftCardSettings extends TenantOwnedEntity {

  @Column(nullable = false)
  private boolean soldAtTills;

  @Column(nullable = false)
  private boolean soldOnline;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** Settings that sell none yet, also for Hibernate. */
  public GiftCardSettings() {}

  /**
   * Whether tills sell cards.
   *
   * @return true when they do
   */
  public boolean isSoldAtTills() {
    return soldAtTills;
  }

  /**
   * Decides whether tills sell cards.
   *
   * @param sold true when they do
   */
  public void sellAtTills(boolean sold) {
    soldAtTills = sold;
  }

  /**
   * Whether the website sells cards.
   *
   * @return true when it does
   */
  public boolean isSoldOnline() {
    return soldOnline;
  }

  /**
   * Decides whether the website sells cards.
   *
   * @param sold true when it does
   */
  public void sellOnline(boolean sold) {
    soldOnline = sold;
  }

  /**
   * How often it was changed.
   *
   * @return the version, from 0
   */
  public long getVersion() {
    return version;
  }
}
