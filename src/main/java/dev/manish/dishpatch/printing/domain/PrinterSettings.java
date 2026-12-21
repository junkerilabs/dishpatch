package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A location's saved print options; a location without a row prints with the defaults. */
@Entity
@Table(name = "printer_settings")
public class PrinterSettings extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private AutoPrint autoPrint;

  @Column(nullable = false)
  private int customerCopies;

  @Column(nullable = false)
  private int kitchenCopies;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ReceiptCharset charset;

  @Column(nullable = false)
  private int codeTable;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private ReceiptOptions receipt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected PrinterSettings() {}

  /**
   * The first saved options of a location.
   *
   * @param locationId the location
   * @param options the options, already checked
   */
  public PrinterSettings(UUID locationId, PrintOptions options) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    apply(options);
  }

  /**
   * Replaces every option.
   *
   * @param options the new options, already checked
   */
  public void replace(PrintOptions options) {
    apply(options);
  }

  /** Copies the options in; private, so the constructor calls no method a proxy overrides. */
  private void apply(PrintOptions options) {
    this.autoPrint = options.autoPrint();
    this.customerCopies = options.customerCopies();
    this.kitchenCopies = options.kitchenCopies();
    this.charset = options.charset();
    this.codeTable = options.codeTable();
    this.receipt = options.receipt();
  }

  /**
   * The saved options.
   *
   * @return the options
   */
  public PrintOptions options() {
    return new PrintOptions(autoPrint, customerCopies, kitchenCopies, charset, codeTable, receipt);
  }

  /**
   * The location the options belong to.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The version If-Match compares.
   *
   * @return the row version
   */
  public long getVersion() {
    return version;
  }
}
