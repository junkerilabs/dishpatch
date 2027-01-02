package dev.manish.dishpatch.marketing.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * One email a restaurant sends by itself, as its owner set it up (KAN-515). It is off until the
 * owner switches it on.
 */
@Entity
@Table(name = "automatic_emails")
public class AutomaticEmail extends TenantOwnedEntity {

  private static final int VALID_DAYS_MAX = 365;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private EmailKind kind;

  @Column(nullable = false)
  private boolean enabled;

  private Instant enabledAt;

  @Column(nullable = false)
  private String subject;

  @Column(nullable = false)
  private String message;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private EmailOffer.Type offer;

  private BigDecimal percentOff;
  private BigDecimal amountOff;
  private UUID freeItemId;
  private BigDecimal minimumOrder;

  @Column(nullable = false)
  private int validDays;

  @Column(nullable = false)
  private int afterCount;

  @Column(nullable = false)
  private boolean remind;

  @Column(nullable = false)
  private boolean includePast;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected AutomaticEmail() {}

  /**
   * An email as it is before the owner touches it: off, with words to start from.
   *
   * @param kind which email
   * @param restaurant the restaurant's name, for the subject
   */
  public AutomaticEmail(EmailKind kind, String restaurant) {
    this.kind = kind;
    this.subject = kind.subject(restaurant);
    this.message = kind.message();
    apply(kind.terms());
  }

  /**
   * Changes the email. Switching it on starts it from now: nobody is written to about what was
   * before, unless the owner asks for guests of the last months too.
   *
   * @param draft the email as it should be
   * @param now when
   * @throws DomainException with {@link MarketingErrorCode#AUTOMATIC_EMAIL_INVALID} or {@link
   *     MarketingErrorCode#AUTOMATIC_EMAIL_NEEDS_OFFER}
   */
  public void change(EmailDraft draft, Instant now) {
    EmailTerms terms = draft.terms();
    if (!kind.accepts(terms.afterCount())
        || terms.validDays() < 1
        || terms.validDays() > VALID_DAYS_MAX
        || (draft.includePast() && kind != EmailKind.WIN_BACK)
        || (terms.minimumOrder() != null
            && (terms.minimumOrder().signum() <= 0
                || terms.offer().type() == EmailOffer.Type.NONE))) {
      throw new DomainException(
          MarketingErrorCode.AUTOMATIC_EMAIL_INVALID, "The days, orders or amounts don't fit.");
    }
    boolean missing =
        terms.offer().type() == EmailOffer.Type.NONE
            ? kind.needsOffer()
            : !terms.offer().isComplete();
    if (draft.enabled() && missing) {
      throw new DomainException(
          MarketingErrorCode.AUTOMATIC_EMAIL_NEEDS_OFFER,
          "Choose what guests get before you switch this email on.");
    }
    if (draft.enabled() && !enabled) {
      enabledAt = now;
    }
    enabled = draft.enabled();
    subject = draft.subject().strip();
    message = draft.message().strip();
    remind = draft.remind();
    includePast = draft.includePast();
    apply(terms);
  }

  private void apply(EmailTerms terms) {
    offer = terms.offer().type();
    percentOff = terms.offer().percentOff();
    amountOff = terms.offer().amountOff();
    freeItemId = terms.offer().freeItemId();
    minimumOrder = terms.minimumOrder();
    validDays = terms.validDays();
    afterCount = terms.afterCount();
  }

  /**
   * Which email it is.
   *
   * @return the kind
   */
  public EmailKind getKind() {
    return kind;
  }

  /**
   * Whether it goes out.
   *
   * @return true while it is on
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Since when it was last switched on.
   *
   * @return when, or empty when it never was
   */
  public Optional<Instant> getEnabledAt() {
    return Optional.ofNullable(enabledAt);
  }

  /**
   * The subject line.
   *
   * @return the text
   */
  public String getSubject() {
    return subject;
  }

  /**
   * The restaurant's words.
   *
   * @return the text, with its line breaks
   */
  public String getMessage() {
    return message;
  }

  /**
   * What it gives, and its days.
   *
   * @return the terms
   */
  public EmailTerms terms() {
    return new EmailTerms(
        new EmailOffer(offer, percentOff, amountOff, freeItemId),
        minimumOrder,
        validDays,
        afterCount);
  }

  /**
   * Whether a guest is reminded before an unused code ends.
   *
   * @return true when they are
   */
  public boolean isRemind() {
    return remind;
  }

  /**
   * For a win-back: whether it also goes to guests whose days were over before it was switched on.
   *
   * @return true when it does, a limited number a day
   */
  public boolean isIncludePast() {
    return includePast;
  }

  /**
   * The version, for a conditional change.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * An automatic email as its owner writes it.
   *
   * @param enabled whether it goes out
   * @param subject the subject line
   * @param message the restaurant's words
   * @param terms what it gives, and its days
   * @param remind whether guests are reminded before an unused code ends
   * @param includePast for a win-back: whether guests of the last six months get it too
   */
  public record EmailDraft(
      boolean enabled,
      String subject,
      String message,
      EmailTerms terms,
      boolean remind,
      boolean includePast) {}
}
