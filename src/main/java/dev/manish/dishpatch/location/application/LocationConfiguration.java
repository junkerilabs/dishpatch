package dev.manish.dishpatch.location.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.infrastructure.AnnouncementRepository;
import dev.manish.dishpatch.location.infrastructure.ArchivedLocations;
import dev.manish.dishpatch.location.infrastructure.DeliveryZoneMatches;
import dev.manish.dishpatch.location.infrastructure.DeliveryZoneRepository;
import dev.manish.dishpatch.location.infrastructure.GeocodedAddressRepository;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocoding;
import dev.manish.dishpatch.location.infrastructure.LocationCategoryAssignmentRepository;
import dev.manish.dishpatch.location.infrastructure.LocationCategoryRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationSubscriptionRepository;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.location.infrastructure.SubscriptionEventRepository;
import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.shared.media.ImageUploads;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Wires the location use cases. */
@Configuration(proxyBeanMethods = false)
class LocationConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The storefront's cached copies of locations.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @return the cache
   */
  @Bean
  PublicLocationCache publicLocationCache(
      LocationRepository locations, SpecialHoursRepository specialHours) {
    return new PublicLocationCache(locations, specialHours, CLOCK);
  }

  /**
   * Staff location use cases.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @param archived the archived locations
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  LocationManagement locationManagement(
      LocationRepository locations,
      SpecialHoursRepository specialHours,
      ArchivedLocations archived,
      ApplicationEventPublisher events) {
    return new LocationManagement(locations, specialHours, archived, events, CLOCK);
  }

  /**
   * Each location's plan and billing state.
   *
   * @param locations the location table
   * @param subscriptions the billing records
   * @param events the billing history
   * @param plans the platform's plans
   * @param waivers whether a plan turns the Dishpatch fee off
   * @param names the names of the operators who made changes
   * @param scheduler schedules the end of a paid period
   * @param audit publishes audit events and the owners' notices
   * @return the use cases
   */
  @Bean
  LocationBilling locationBilling(
      LocationRepository locations,
      LocationSubscriptionRepository subscriptions,
      SubscriptionEventRepository events,
      PlanCatalog plans,
      FeeWaivers waivers,
      AccountNames names,
      SchedulerClient scheduler,
      ApplicationEventPublisher audit) {
    return new LocationBilling(
        locations, subscriptions, events, plans, waivers, names, scheduler, audit, CLOCK);
  }

  /**
   * The location photo use cases.
   *
   * @param locations the location table
   * @param uploads signs, checks and deletes uploads
   * @param events publishes audit events
   * @param transactions runs the change around the upload check
   * @return the use cases
   */
  @Bean
  LocationImages locationImages(
      LocationRepository locations,
      ImageUploads uploads,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    return new LocationImages(locations, uploads, events, transactions);
  }

  /**
   * Public location reads with their open-now status.
   *
   * @param cache the cached copies
   * @param catering when the locations cater
   * @param payments how customers may pay a location now
   * @param fees tells whether a credit card pays a surcharge
   * @return the use cases
   */
  @Bean
  PublicLocations publicLocations(
      PublicLocationCache cache,
      CateringSchedule catering,
      AcceptedPayments payments,
      LocationOrderFees fees) {
    return new PublicLocations(cache, catering, payments, fees, CLOCK);
  }

  /**
   * Finds where addresses are, with stored answers.
   *
   * @param stored the stored answers
   * @param google looks addresses up
   * @param properties the Google Maps settings
   * @param transactionManager stores each answer in its own transaction
   * @return the geocoder
   */
  @Bean
  Geocoder geocoder(
      GeocodedAddressRepository stored,
      GoogleGeocoding google,
      GeocodeBudget budget,
      MapsProperties properties,
      PlatformTransactionManager transactionManager) {
    return new Geocoder(stored, google, budget, properties, CLOCK, transactionManager);
  }

  /**
   * Puts locations on the map and gives the staff map its key.
   *
   * @param locations the staff location use cases
   * @param geocoder finds where addresses are
   * @param properties the Google Maps settings
   * @return the use cases
   */
  @Bean
  LocationGeocoding locationGeocoding(
      LocationManagement locations, Geocoder geocoder, MapsProperties properties) {
    return new LocationGeocoding(locations, geocoder, properties);
  }

  /**
   * Delivery zones and delivery checks.
   *
   * @param zones the zone table
   * @param matches finds the zones that cover a point
   * @param locations the location table
   * @param geocoder finds where addresses are
   * @param events publishes audit events
   * @param transactionManager runs the read-only part of an address check
   * @return the use cases
   */
  @Bean
  DeliveryZones deliveryZones(
      DeliveryZoneRepository zones,
      DeliveryZoneMatches matches,
      LocationRepository locations,
      Geocoder geocoder,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactionManager) {
    TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
    readOnly.setReadOnly(true);
    return new DeliveryZones(zones, matches, locations, geocoder, events, readOnly);
  }

  /**
   * Location announcements.
   *
   * @param announcements the announcement table
   * @param locations the location table
   * @param uploads deletes replaced pictures
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  Announcements announcements(
      AnnouncementRepository announcements,
      LocationRepository locations,
      ImageUploads uploads,
      ApplicationEventPublisher events) {
    return new Announcements(announcements, locations, uploads, events, CLOCK);
  }

  /**
   * Announcements' uploaded pictures.
   *
   * @param announcements the announcement use cases
   * @param uploads signs and checks uploads
   * @return the use cases
   */
  @Bean
  AnnouncementImages announcementImages(Announcements announcements, ImageUploads uploads) {
    return new AnnouncementImages(announcements, uploads);
  }

  /**
   * Operators' location categories.
   *
   * @param categories the category table
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  LocationCategories locationCategories(
      LocationCategoryRepository categories, ApplicationEventPublisher events) {
    return new LocationCategories(categories, events, CLOCK);
  }

  /**
   * Which categories locations are in.
   *
   * @param locations the location table
   * @param categories the category table
   * @param assignments the assignment table
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  LocationCategoryAssignments locationCategoryAssignments(
      LocationRepository locations,
      LocationCategoryRepository categories,
      LocationCategoryAssignmentRepository assignments,
      ApplicationEventPublisher events) {
    return new LocationCategoryAssignments(locations, categories, assignments, events);
  }
}
