package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A location's own way to pay at its tills, such as a house gift voucher (KAN-461). It is never
 * deleted, only hidden, because the payments made with it name it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "custom_tenders")
public class CustomTender extends TenantOwnedEntity {

  /** The longest name, which still fits a till's button. */
  public static final int NAME_MAX = 24;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private boolean shown;

  @Column(nullable = false)
  private int sortOrder;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CustomTender() {}

  /**
   * A new way to pay.
   *
   * @param locationId the location
   * @param name what staff call it, 1 to {@value #NAME_MAX} characters
   * @param shown whether tills offer it
   * @param sortOrder its position
   */
  public CustomTender(UUID locationId, String name, boolean shown, int sortOrder) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    set(name, shown, sortOrder);
  }

  /**
   * Changes how it shows. Orders paid with it keep the name they were paid under.
   *
   * @param name what staff call it, 1 to {@value #NAME_MAX} characters
   * @param shown whether tills offer it
   * @param sortOrder its position
   */
  public void change(String name, boolean shown, int sortOrder) {
    set(name, shown, sortOrder);
  }

  // Private, so the constructor can call it and Hibernate can still proxy the class.
  private void set(String name, boolean shown, int sortOrder) {
    String stripped = name.strip();
    if (stripped.isEmpty() || stripped.length() > NAME_MAX || sortOrder < 0) {
      throw new IllegalArgumentException("A name has 1 to %d characters".formatted(NAME_MAX));
    }
    this.name = stripped;
    this.shown = shown;
    this.sortOrder = sortOrder;
  }

  /**
   * What staff call it.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * Whether tills offer it.
   *
   * @return false once a manager hid it
   */
  public boolean isShown() {
    return shown;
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
