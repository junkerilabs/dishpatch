package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteContent.Section;
import dev.manish.dishpatch.platform.domain.SiteDesign;
import dev.manish.dishpatch.platform.domain.SiteDesign.Change;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.platform.domain.SiteSectionOrder;
import dev.manish.dishpatch.platform.infrastructure.SiteDesignRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The bound tenant's website design (KAN-311). A platform operator's look is live as soon as it is
 * saved; the owner's content waits as a draft until they publish it. The two never overwrite each
 * other: each change touches only its own part.
 *
 * <p>Until the first change a restaurant has the default design, read at version 0 without writing
 * a row. A saved row reads at its version plus one, so a client that read the default cannot
 * overwrite the first saved design.
 */
@Service
public class SiteDesigns {

  private static final String ONE_PER_TENANT = "uq_site_designs_tenant_id";
  private static final String TARGET = "site_design";

  private final SiteDesignRepository designs;
  private final AccountNames names;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param designs the design table
   * @param names the names of the people who changed a design
   * @param events publishes audit events
   * @param clock when a change is made
   */
  public SiteDesigns(
      SiteDesignRepository designs,
      AccountNames names,
      ApplicationEventPublisher events,
      Clock clock) {
    this.designs = designs;
    this.names = names;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The design as staff and operators see it.
   *
   * @return the design, or the default at version 0
   */
  @Transactional(readOnly = true)
  public DesignView view() {
    return designs.findCurrent().map(this::viewOf).orElseGet(SiteDesigns::defaultView);
  }

  /**
   * What visitors see, without looking up who changed it.
   *
   * @return the look, the published content and when it was published
   */
  @Transactional(readOnly = true)
  public PublishedDesign published() {
    SiteDesign design = designs.findCurrent().orElseGet(SiteDesign::defaults);
    return new PublishedDesign(
        design.getLook(), design.getPublished().shown(), design.getPublishedAt());
  }

  /**
   * Replaces the owner's draft. Visitors keep seeing the published content.
   *
   * @param precondition the version the caller read
   * @param content the new draft
   * @param ownerId who saves it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public DesignView saveDraft(IfMatch precondition, SiteContent content, UUID ownerId) {
    return viewOf(change(precondition, design -> design.saveDraft(content, by(ownerId, false))));
  }

  /**
   * Shows the draft to visitors.
   *
   * @param precondition the version the caller read, so nobody publishes a draft they have not seen
   * @param ownerId who publishes it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public DesignView publish(IfMatch precondition, UUID ownerId) {
    SiteDesign saved = change(precondition, design -> design.publish(by(ownerId, false)));
    events.publishEvent(event("SITE_DESIGN_PUBLISHED", saved));
    return viewOf(saved);
  }

  /**
   * Picks another look, live at once.
   *
   * @param precondition the version the caller read
   * @param look the look
   * @param operatorId the operator who picks it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public DesignView changeLook(IfMatch precondition, SiteLook look, UUID operatorId) {
    SiteLook before = designs.findCurrent().map(SiteDesign::getLook).orElse(SiteLook.DEFAULT);
    SiteDesign saved =
        change(precondition, design -> design.changeLook(look, by(operatorId, true)));
    events.publishEvent(
        event("SITE_LOOK_CHANGED", saved)
            .withDetail(
                new ChangeSummary()
                    .add("Theme", before.theme(), look.theme())
                    .add("Header", before.header(), look.header())
                    .add("Top", before.top(), look.top())
                    .add("Footer", before.footer(), look.footer())
                    .add("Menu page", before.menu(), look.menu())
                    .text()));
    return viewOf(saved);
  }

  /**
   * Shows, hides, moves and adds home page sections, live at once. What the owner has not published
   * stays unpublished.
   *
   * @param precondition the version the caller read
   * @param order every published section in its new place, and any new ones
   * @param operatorId the operator who saves it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, {@code SITE_SECTIONS_MISMATCH} when the order does not
   *     name every published section once, or {@code SITE_SECTIONS_FULL} when the owner's draft has
   *     no room for a new one
   */
  @Transactional
  public DesignView arrangeSections(IfMatch precondition, SiteSectionOrder order, UUID operatorId) {
    SiteContent before =
        designs.findCurrent().map(SiteDesign::getPublished).orElse(SiteContent.NONE);
    SiteDesign saved =
        change(precondition, design -> design.arrangeSections(order, by(operatorId, true)));
    events.publishEvent(
        event("SITE_SECTIONS_CHANGED", saved).withDetail(whatChanged(order, before)));
    return viewOf(saved);
  }

  private static String whatChanged(SiteSectionOrder order, SiteContent before) {
    ChangeSummary summary = new ChangeSummary();
    for (SiteSectionOrder.Place place : order.sections()) {
      if (place.from() == null) {
        summary.note(
            "%s added, %s".formatted(place.type(), place.enabled() ? "shown" : "hidden"));
      } else if (!place.enabled().equals(before.sections().get(place.from()).enabled())) {
        summary.note("%s %s".formatted(place.type(), place.enabled() ? "shown" : "hidden"));
      }
    }
    return summary
        .add(
            "Order",
            before.sections().stream().map(Section::type).toList(),
            order.sections().stream().map(SiteSectionOrder.Place::type).toList())
        .text();
  }

  private SiteDesign change(IfMatch precondition, Consumer<SiteDesign> edit) {
    Optional<SiteDesign> saved = designs.findCurrent();
    precondition.check(saved.map(SiteDesigns::versionOf).orElse(0L));
    SiteDesign design = saved.orElseGet(SiteDesign::defaults);
    edit.accept(design);
    // Two first changes at the same moment: the second one's row is refused.
    return UniqueConstraints.save(
        () -> designs.saveAndFlush(design),
        ONE_PER_TENANT,
        () ->
            new DomainException(
                PlatformErrorCode.STALE_VERSION, "The design was changed by another request."));
  }

  private Change by(UUID accountId, boolean operator) {
    return new Change(clock.instant(), accountId, operator);
  }

  private static AuditEvent event(String action, SiteDesign design) {
    return new AuditEvent(
        action, AuditEvent.Outcome.SUCCESS, null, TARGET, design.getId().toString());
  }

  private static long versionOf(SiteDesign saved) {
    return saved.getVersion() + 1;
  }

  private static DesignView defaultView() {
    SiteDesign none = SiteDesign.defaults();
    return new DesignView(
        none.getLook(),
        none.getDraft(),
        none.getPublished(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        0);
  }

  private DesignView viewOf(SiteDesign saved) {
    return new DesignView(
        saved.getLook(),
        saved.getDraft(),
        saved.getPublished(),
        saved.getPublishedAt(),
        saved.getLastChange(),
        saved
            .getLastChange()
            .flatMap(change ->
                change.operator() ? names.ofOperator(change.by()) : names.ofUser(change.by())),
        versionOf(saved));
  }

  /**
   * A design as visitors see it.
   *
   * @param look the look
   * @param content the published sections that are switched on
   * @param publishedAt when content was last published, if it ever was
   */
  public record PublishedDesign(
      SiteLook look, SiteContent content, Optional<Instant> publishedAt) {}

  /**
   * A design as staff and operators see it.
   *
   * @param look the look visitors see
   * @param draft the content the owner is working on
   * @param published the content visitors see
   * @param publishedAt when content was last published, if it ever was
   * @param lastChange who changed the design last, and when, if anyone did
   * @param lastChangeName that person's name, while their account exists
   * @param version the version a change must name; 0 for the default design
   */
  public record DesignView(
      SiteLook look,
      SiteContent draft,
      SiteContent published,
      Optional<Instant> publishedAt,
      Optional<Change> lastChange,
      Optional<String> lastChangeName,
      long version) {

    /**
     * Whether the owner saved something visitors do not see yet.
     *
     * @return true when the draft differs from the published content
     */
    public boolean hasUnpublishedChanges() {
      return !draft.equals(published);
    }
  }
}
