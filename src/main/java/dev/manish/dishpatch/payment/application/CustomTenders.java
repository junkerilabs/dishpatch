package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.identity.TillDeliveryServices;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CustomTender;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.TillDeliveryService;
import dev.manish.dishpatch.payment.infrastructure.CustomTenderRepository;
import dev.manish.dishpatch.payment.infrastructure.TillDeliveryServiceRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ways to pay that a location's managers add for its tills (KAN-461), such as a local delivery
 * service or a house gift voucher. A manager reads the whole list, changes it and saves it whole,
 * so one version covers all of it. None is ever deleted: a hidden one leaves the tills, and what
 * was paid with it stays as it is. The list also says which of Grubhub, DoorDash and Uber Eats the
 * tills have a button for, since few restaurants sell through all three.
 */
@Service
public class CustomTenders implements TillDeliveryServices {

  /** The most a location has, the hidden ones too. */
  public static final int MAX = 50;

  /** The most its tills show, so the pay screen still fits a tablet. */
  public static final int SHOWN_MAX = 15;

  /** What the tills have a button for already, or can have. */
  private static final Set<String> TAKEN =
      Set.of("cash", "card", "credit card", "grubhub", "doordash", "uber eats");

  private final CustomTenderRepository tenders;
  private final TillDeliveryServiceRepository services;
  private final ApplicationEventPublisher events;

  CustomTenders(
      CustomTenderRepository tenders,
      TillDeliveryServiceRepository services,
      ApplicationEventPublisher events) {
    this.tenders = tenders;
    this.services = services;
    this.events = events;
  }

  /**
   * A location's own ways to pay.
   *
   * @param staff who asks: someone who works at the location
   * @param locationId the location
   * @return all of them in order, with their version
   */
  @Transactional(readOnly = true)
  public Tenders read(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    return stored(locationId);
  }

  /**
   * Replaces a location's own ways to pay.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param wanted all of them, in order; one without an id is added
   * @param shownServices every delivery service that tills offer, or empty to leave them as they
   *     are
   * @return the list with its new version
   * @throws DomainException with {@link PaymentErrorCode#CUSTOM_TENDERS_INVALID} when a name is
   *     used twice or is one the tills have already, when too many are shown, or when one of the
   *     location's is missing
   */
  @Transactional
  public Tenders change(
      StaffMember staff,
      UUID locationId,
      IfMatch precondition,
      List<Tender> wanted,
      Optional<Set<PaymentProvider>> shownServices) {
    staff.requireWorksAt(locationId);
    precondition.check(stored(locationId).version());
    check(wanted);
    Map<UUID, CustomTender> left =
        tenders.findByLocationIdOrderBySortOrderAscIdAsc(locationId).stream()
            .collect(Collectors.toMap(CustomTender::getId, Function.identity()));
    for (int i = 0; i < wanted.size(); i++) {
      save(locationId, wanted.get(i), i, left);
    }
    if (!left.isEmpty()) {
      throw invalid("Hide a way to pay instead of leaving it out: past orders name it.");
    }
    shownServices.ifPresent(shown -> show(locationId, shown));
    events.publishEvent(
        new AuditEvent(
            "CUSTOM_TENDERS_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "location",
            locationId.toString()));
    return stored(locationId);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean usedAt(UUID locationId) {
    return services.existsByLocationIdAndShownIsTrue(locationId);
  }

  /** One that the location's tills offer now. */
  CustomTender offered(UUID id, UUID locationId) {
    return tenders
        .findByIdAndLocationIdAndShownIsTrue(id, locationId)
        .orElseThrow(() ->
            new DomainException(
                PaymentErrorCode.CUSTOM_TENDER_NOT_OFFERED,
                "The restaurant no longer takes this way to pay."));
  }

  /** What some ways to pay are called now, by id. */
  Map<UUID, String> names(Collection<UUID> ids) {
    return ids.isEmpty()
        ? Map.of()
        : tenders.findByIdIn(ids).stream()
            .collect(Collectors.toMap(CustomTender::getId, CustomTender::getName));
  }

  private Tenders stored(UUID locationId) {
    return Tenders.of(
        tenders.findByLocationIdOrderBySortOrderAscIdAsc(locationId),
        services.findByLocationId(locationId));
  }

  private void show(UUID locationId, Set<PaymentProvider> shown) {
    Set<PaymentProvider> added = new HashSet<>(shown);
    for (TillDeliveryService known : services.findByLocationId(locationId)) {
      known.show(added.remove(known.getService()));
      services.saveAndFlush(known);
    }
    for (PaymentProvider service : added) {
      UniqueConstraints.save(
          () -> services.saveAndFlush(new TillDeliveryService(locationId, service)),
          "uq_till_delivery_services_tenant_id_location_id_service",
          () -> invalid("Someone else just switched this delivery service on."));
    }
  }

  private void save(UUID locationId, Tender wanted, int position, Map<UUID, CustomTender> left) {
    CustomTender tender;
    if (wanted.id().isEmpty()) {
      tender = new CustomTender(locationId, wanted.name(), wanted.shown(), position);
    } else {
      tender = left.remove(wanted.id().get());
      if (tender == null) {
        throw invalid("This location has no such way to pay, or it was named twice.");
      }
      tender.change(wanted.name(), wanted.shown(), position);
    }
    UniqueConstraints.save(
        () -> tenders.saveAndFlush(tender),
        "uq_custom_tenders_tenant_id_location_id_name",
        () -> usedTwice(wanted.name()));
  }

  private static void check(List<Tender> wanted) {
    Set<String> names = new HashSet<>();
    for (Tender tender : wanted) {
      String name = tender.name().strip().toLowerCase(Locale.ROOT);
      if (TAKEN.contains(name)) {
        throw invalid("Tills have a button for %s already.".formatted(tender.name().strip()));
      }
      if (!names.add(name)) {
        throw usedTwice(tender.name());
      }
    }
    if (wanted.stream().filter(Tender::shown).count() > SHOWN_MAX) {
      throw invalid("A till shows at most %d. Hide one first.".formatted(SHOWN_MAX));
    }
  }

  private static DomainException usedTwice(String name) {
    return invalid("There is a way to pay called %s already.".formatted(name.strip()));
  }

  private static DomainException invalid(String detail) {
    return new DomainException(PaymentErrorCode.CUSTOM_TENDERS_INVALID, detail);
  }

  /**
   * A location's own ways to pay.
   *
   * @param tenders all of them, in order
   * @param services the delivery services that tills offer beside them
   * @param version the version that {@code If-Match} checks
   */
  public record Tenders(List<Tender> tenders, Set<PaymentProvider> services, long version) {

    /** Copies the lists. */
    public Tenders {
      tenders = List.copyOf(tenders);
      services = Set.copyOf(services);
    }

    // No row is ever deleted and each change adds one to its row, so the sum only grows.
    private static Tenders of(List<CustomTender> stored, List<TillDeliveryService> services) {
      return new Tenders(
          stored.stream()
              .map(tender ->
                  new Tender(Optional.of(tender.getId()), tender.getName(), tender.isShown()))
              .toList(),
          services.stream()
              .filter(TillDeliveryService::isShown)
              .map(TillDeliveryService::getService)
              .collect(Collectors.toSet()),
          stored.stream().mapToLong(tender -> tender.getVersion() + 1).sum()
              + services.stream().mapToLong(service -> service.getVersion() + 1).sum());
    }
  }

  /**
   * One way to pay.
   *
   * @param id its id, or empty for a new one
   * @param name what staff call it
   * @param shown whether tills offer it
   */
  public record Tender(Optional<UUID> id, String name, boolean shown) {}
}
