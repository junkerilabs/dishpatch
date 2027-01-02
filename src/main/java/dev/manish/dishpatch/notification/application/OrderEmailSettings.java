package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.CustomerEmailPreference;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.notification.domain.OfferConsent;
import dev.manish.dishpatch.notification.infrastructure.CustomerEmailPreferenceRepository;
import dev.manish.dishpatch.notification.infrastructure.LocationEmailSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which order emails go out (KAN-106): each location's choice of status updates and reply-to
 * address, set by its owner or manager, and each signed-in customer's choice about optional
 * updates.
 */
@Service
public class OrderEmailSettings {

  private final LocationEmailSettingsRepository locationSettings;
  private final CustomerEmailPreferenceRepository preferences;
  private final LocationProfiles locations;
  private final CustomerContacts customers;
  private final OfferConsents offers;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param locationSettings the locations' settings
   * @param preferences the customers' choices
   * @param locations tells whether a location exists
   * @param customers tells whether a customer's account is still on, and its address
   * @param offers keeps who wants the restaurant's offers
   * @param events publishes the audit events
   */
  OrderEmailSettings(
      LocationEmailSettingsRepository locationSettings,
      CustomerEmailPreferenceRepository preferences,
      LocationProfiles locations,
      CustomerContacts customers,
      OfferConsents offers,
      ApplicationEventPublisher events) {
    this.locationSettings = locationSettings;
    this.preferences = preferences;
    this.locations = locations;
    this.customers = customers;
    this.offers = offers;
    this.events = events;
  }

  /**
   * A location's settings, as its staff see them.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @return the choice and its version, 0 for a location that keeps the defaults
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or
   *     with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a
   *     manager of another location
   */
  @Transactional(readOnly = true)
  public Versioned forStaff(StaffMember staff, UUID locationId) {
    requireLocation(staff, locationId);
    return locationSettings
        .findByLocationId(locationId)
        .map(OrderEmailSettings::versioned)
        .orElse(new Versioned(Choice.DEFAULT, 0));
  }

  /**
   * Changes a location's settings.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param choice the new choice
   * @return the choice and its new version
   * @throws DomainException as {@link #forStaff} does, or with {@link
   *     PlatformErrorCode#PRECONDITION_FAILED} when the settings changed since the caller read them
   */
  @Transactional
  public Versioned change(StaffMember staff, UUID locationId, IfMatch precondition, Choice choice) {
    requireLocation(staff, locationId);
    Optional<LocationEmailSettings> stored = locationSettings.findByLocationId(locationId);
    precondition.check(
        stored.map(OrderEmailSettings::versioned).map(Versioned::version).orElse(0L));
    LocationEmailSettings settings = stored.orElseGet(() -> new LocationEmailSettings(locationId));
    settings.choose(choice);
    // Two first writes at once both find no row; the unique constraint lets one win, and the other
    // reads again. A clash on an existing row fails the version check, which the shared handler
    // answers the same way.
    LocationEmailSettings saved =
        UniqueConstraints.save(
            () -> locationSettings.saveAndFlush(settings),
            "uq_location_email_settings_tenant_id_location_id",
            OrderEmailSettings::changedMeanwhile);
    events.publishEvent(
        new AuditEvent(
            "ORDER_EMAIL_SETTINGS_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "location",
            locationId.toString()));
    return versioned(saved);
  }

  /**
   * What a location sends, for the email tasks.
   *
   * @param locationId the location
   * @return the choice, the defaults for a location without settings
   */
  @Transactional(readOnly = true)
  public Choice forLocation(UUID locationId) {
    return locationSettings
        .findByLocationId(locationId)
        .map(LocationEmailSettings::choice)
        .orElse(Choice.DEFAULT);
  }

  /**
   * Whether a signed-in customer gets order status updates.
   *
   * @param userId the customer
   * @return true unless they turned them off
   */
  @Transactional(readOnly = true)
  public boolean wantsOrderUpdates(UUID userId) {
    return preferences
        .findByUserId(userId)
        .map(CustomerEmailPreference::wantsOrderUpdates)
        .orElse(true);
  }

  /**
   * Which optional emails a signed-in customer gets. Offers go by their address, so what they chose
   * there before they had the account counts too.
   *
   * @param userId the customer
   * @return their choices, or the defaults when they never chose
   */
  @Transactional(readOnly = true)
  public EmailChoices choicesOf(UUID userId) {
    return new EmailChoices(
        wantsOrderUpdates(userId),
        customers.find(userId).map(customer -> offers.wants(customer.email())).orElse(false));
  }

  /**
   * Records a signed-in customer's choices about optional emails. A change to the offers is
   * audited, since it is their consent or its withdrawal.
   *
   * @param userId the customer
   * @param orderUpdates whether they want order status updates
   * @param marketingEmails whether they want the restaurant's offers, or {@code null} to keep what
   *     they chose before
   * @return the choices now
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the account is gone or
   *     turned off, though its access token has not run out yet
   */
  @Transactional
  public EmailChoices choose(UUID userId, boolean orderUpdates, @Nullable Boolean marketingEmails) {
    String email =
        customers
            .find(userId)
            .map(CustomerContacts.Contact::email)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such customer"));
    Optional<CustomerEmailPreference> stored = preferences.findByUserId(userId);
    EmailChoices before = choicesOf(userId);
    EmailChoices chosen =
        new EmailChoices(
            orderUpdates, marketingEmails == null ? before.marketingEmails() : marketingEmails);
    stored.ifPresentOrElse(
        preference -> preference.choose(chosen.orderUpdates(), chosen.marketingEmails()),
        () ->
            UniqueConstraints.save(
                () ->
                    preferences.saveAndFlush(
                        new CustomerEmailPreference(
                            userId, chosen.orderUpdates(), chosen.marketingEmails())),
                "uq_customer_email_preferences_tenant_id_user_id",
                OrderEmailSettings::changedMeanwhile));
    if (chosen.marketingEmails() != before.marketingEmails()) {
      UniqueConstraints.save(
          () -> {
            offers.choose(email, chosen.marketingEmails(), OfferConsent.Place.ACCOUNT);
            return chosen;
          },
          "uq_offer_consents_tenant_id_email",
          OrderEmailSettings::changedMeanwhile);
      events.publishEvent(
          AuditEvent.onUser(
              chosen.marketingEmails() ? "MARKETING_EMAILS_ACCEPTED" : "MARKETING_EMAILS_STOPPED",
              userId));
    }
    return chosen;
  }

  private static DomainException changedMeanwhile() {
    return new DomainException(
        PlatformErrorCode.STALE_VERSION,
        "Another request changed these settings. Read them again.");
  }

  // The defaults read as version 0, so a stored row counts from 1 and the two never share a tag.
  private static Versioned versioned(LocationEmailSettings settings) {
    return new Versioned(settings.choice(), settings.getVersion() + 1);
  }

  private void requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    if (locations.find(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  /**
   * A location's choice with its version.
   *
   * @param choice which updates it sends, and the reply-to address
   * @param version the version, for a conditional change
   */
  public record Versioned(Choice choice, long version) {}
}
