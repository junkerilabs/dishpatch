package dev.manish.dishpatch.inquiry.domain;

import dev.manish.dishpatch.inquiry.ContactMessageView.Sender;
import dev.manish.dishpatch.inquiry.ContactSubject;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** What a guest wrote to a location from its contact page (KAN-314). It never changes. */
@Entity
@Table(name = "contact_messages")
public class ContactMessage extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private ContactSubject subject;

  @Column(nullable = false, updatable = false)
  private String message;

  @Column(nullable = false, updatable = false)
  private String guestName;

  @Column(nullable = false, updatable = false)
  private String guestEmail;

  @Column(updatable = false)
  private String guestPhone;

  @Column(nullable = false, updatable = false)
  private Instant receivedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ContactMessage() {}

  /**
   * A new message.
   *
   * @param locationId the location it is for
   * @param subject what it is about
   * @param message the guest's words
   * @param sender who sent it
   * @param receivedAt when it was sent
   */
  public ContactMessage(
      UUID locationId, ContactSubject subject, String message, Sender sender, Instant receivedAt) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.subject = Objects.requireNonNull(subject, "subject");
    this.message = message.strip();
    this.guestName = sender.name().strip();
    this.guestEmail = sender.email().strip().toLowerCase(Locale.ROOT);
    this.guestPhone = sender.phone();
    this.receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
  }

  /**
   * The location it is for.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * What it is about.
   *
   * @return the subject
   */
  public ContactSubject getSubject() {
    return subject;
  }

  /**
   * The guest's words.
   *
   * @return the message
   */
  public String getMessage() {
    return message;
  }

  /**
   * Who sent it.
   *
   * @return the contact details
   */
  public Sender getSender() {
    return new Sender(guestName, guestEmail, guestPhone);
  }

  /**
   * When it was sent.
   *
   * @return the moment
   */
  public Instant getReceivedAt() {
    return receivedAt;
  }
}
