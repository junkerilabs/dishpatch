package dev.manish.dishpatch.inquiry.domain;

import dev.manish.dishpatch.inquiry.CateringInquiryView.Contact;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Event;
import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * A guest's request for an event too large or too custom to order online (KAN-300). Staff take it
 * from there by phone or email and note how far they got.
 */
@Entity
@Table(name = "catering_inquiries")
public class CateringInquiry extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private InquiryStatus status = InquiryStatus.NEW;

  @Column(nullable = false, updatable = false)
  private String guestName;

  @Column(nullable = false, updatable = false)
  private String guestEmail;

  @Column(nullable = false, updatable = false)
  private String guestPhone;

  @Column(nullable = false, updatable = false)
  private Instant eventAt;

  @Column(nullable = false, updatable = false)
  private int guests;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Handover handover;

  @Column(nullable = false, updatable = false)
  private String message;

  @Column(nullable = false, updatable = false)
  private Instant receivedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CateringInquiry() {}

  /**
   * A new inquiry.
   *
   * @param locationId the location asked
   * @param event what is asked for
   * @param contact who asked
   * @param receivedAt when it was sent
   */
  public CateringInquiry(UUID locationId, Event event, Contact contact, Instant receivedAt) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.eventAt = Objects.requireNonNull(event.at(), "at");
    this.guests = event.guests();
    this.handover = Objects.requireNonNull(event.handover(), "handover");
    this.message = event.message().strip();
    this.guestName = contact.name().strip();
    this.guestEmail = contact.email().strip().toLowerCase(Locale.ROOT);
    this.guestPhone = contact.phone();
    this.receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
  }

  /**
   * Notes how far staff got. Any status may follow any other, so a wrong mark can be corrected.
   *
   * @param next the status
   */
  public void mark(InquiryStatus next) {
    this.status = Objects.requireNonNull(next, "next");
  }

  /**
   * The location asked.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * How far staff got.
   *
   * @return the status
   */
  public InquiryStatus getStatus() {
    return status;
  }

  /**
   * What is asked for.
   *
   * @return the event
   */
  public Event getEvent() {
    return new Event(eventAt, guests, handover, message);
  }

  /**
   * Who asked.
   *
   * @return the contact details
   */
  public Contact getContact() {
    return new Contact(guestName, guestEmail, guestPhone);
  }

  /**
   * When it was sent.
   *
   * @return the moment
   */
  public Instant getReceivedAt() {
    return receivedAt;
  }

  /**
   * The version, for a conditional change.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
