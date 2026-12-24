package dev.manish.dishpatch.inquiry.application;

import dev.manish.dishpatch.inquiry.ContactMessageReceived;
import dev.manish.dishpatch.inquiry.ContactMessageView;
import dev.manish.dishpatch.inquiry.ContactMessageView.Sender;
import dev.manish.dishpatch.inquiry.ContactMessages;
import dev.manish.dishpatch.inquiry.ContactSubject;
import dev.manish.dishpatch.inquiry.domain.ContactMessage;
import dev.manish.dishpatch.inquiry.infrastructure.ContactMessageRepository;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Guests write to a location and its staff read what they wrote (KAN-314). */
@Service
public class ContactMessageService implements ContactMessages {

  private final ContactMessageRepository messages;
  private final LocationProfiles locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param messages the messages
   * @param locations tells whether a location exists
   * @param events publishes new messages
   * @param clock the source of the current time
   */
  ContactMessageService(
      ContactMessageRepository messages,
      LocationProfiles locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.messages = messages;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Takes a message. The guest and the location are emailed.
   *
   * @param locationId the location it is for
   * @param subject what it is about
   * @param message the guest's words
   * @param sender who sent it
   * @return the message
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location
   */
  @Transactional
  public ContactMessageView send(
      UUID locationId, ContactSubject subject, String message, Sender sender) {
    requireLocation(locationId);
    ContactMessage saved =
        messages.save(new ContactMessage(locationId, subject, message, sender, clock.instant()));
    events.publishEvent(new ContactMessageReceived(saved.getId()));
    return view(saved);
  }

  /**
   * Pages a location's messages.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of messages
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or
   *     with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for
   *     staff of another location
   */
  @Transactional(readOnly = true)
  public Page<ContactMessageView> page(StaffMember staff, UUID locationId, Pageable pageable) {
    staff.requireWorksAt(locationId);
    requireLocation(locationId);
    return messages.findByLocationId(locationId, pageable).map(ContactMessageService::view);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<ContactMessageView> find(UUID messageId) {
    return messages.findById(messageId).map(ContactMessageService::view);
  }

  private void requireLocation(UUID locationId) {
    if (locations.find(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  private static ContactMessageView view(ContactMessage message) {
    return new ContactMessageView(
        message.getId(),
        message.getLocationId(),
        message.getReceivedAt(),
        message.getSubject(),
        message.getMessage(),
        message.getSender());
  }
}
