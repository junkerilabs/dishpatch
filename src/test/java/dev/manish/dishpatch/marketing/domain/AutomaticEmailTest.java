package dev.manish.dishpatch.marketing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.marketing.domain.AutomaticEmail.EmailDraft;
import dev.manish.dishpatch.marketing.domain.EmailOffer.Type;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** What an owner can set up in an automatic email (KAN-515 to KAN-518). */
class AutomaticEmailTest {

  private static final Instant MONDAY = Instant.parse("2027-01-04T15:00:00Z");
  private static final Instant TUESDAY = Instant.parse("2027-01-05T15:00:00Z");
  private static final BigDecimal TEN = new BigDecimal("10.00");

  @ParameterizedTest
  @EnumSource(EmailKind.class)
  void everyKind_startsOff_withWordsAndDaysThatFit(EmailKind kind) {
    AutomaticEmail email = new AutomaticEmail(kind, "Momo House");

    assertThat(email.isEnabled()).isFalse();
    assertThat(email.getEnabledAt()).isEmpty();
    assertThat(email.getSubject()).contains("Momo House");
    assertThat(email.getMessage()).isNotBlank();
    assertThat(kind.accepts(email.terms().afterCount())).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "WIN_BACK, 30, true", "WIN_BACK, 45, true", "WIN_BACK, 60, true", "WIN_BACK, 90, true",
    "WIN_BACK, 29, false", "BIRTHDAY, 1, true", "BIRTHDAY, 30, true", "BIRTHDAY, 31, false",
    "THANK_YOU, 2, true", "THANK_YOU, 50, true", "THANK_YOU, 1, false", "THANK_YOU, 51, false",
    "WELCOME, 1, true", "WELCOME, 2, false"
  })
  void counts_thatMakeNoSense_areRefused(EmailKind kind, int count, boolean fits) {
    assertThat(kind.accepts(count)).isEqualTo(fits);
  }

  @Test
  void switchingOnAgain_startsFromThen_andAnEditDoesNot() {
    AutomaticEmail email = new AutomaticEmail(EmailKind.WIN_BACK, "Momo House");
    email.change(draft(true, percent(), 30), MONDAY);
    email.change(draft(true, percent(), 60), TUESDAY);
    assertThat(email.getEnabledAt()).contains(MONDAY);
    assertThat(email.terms().afterCount()).isEqualTo(60);

    email.change(draft(false, percent(), 60), TUESDAY);
    email.change(draft(true, percent(), 60), TUESDAY);
    assertThat(email.getEnabledAt()).contains(TUESDAY);
  }

  @Test
  void winBackAndBirthday_needAnOffer_theOthersDoNot() {
    EmailOffer dishNotPicked = new EmailOffer(Type.FREE_DISH, null, null, null);
    refusedOn(EmailKind.WIN_BACK, EmailOffer.NONE, 30);
    refusedOn(EmailKind.BIRTHDAY, dishNotPicked, 7);
    refusedOn(EmailKind.WELCOME, dishNotPicked, 1);

    AutomaticEmail welcome = new AutomaticEmail(EmailKind.WELCOME, "Momo House");
    welcome.change(draft(true, EmailOffer.NONE, 1), MONDAY);
    assertThat(welcome.isEnabled()).isTrue();
    AutomaticEmail birthday = new AutomaticEmail(EmailKind.BIRTHDAY, "Momo House");
    birthday.change(draft(false, dishNotPicked, 7), MONDAY);
    assertThat(birthday.terms().offer().isComplete()).isFalse();
  }

  @Test
  void termsThatDoNotFit_areRefused() {
    invalid(EmailKind.WELCOME, new EmailTerms(EmailOffer.NONE, TEN, 14, 1), false);
    invalid(EmailKind.WIN_BACK, new EmailTerms(percent(), null, 0, 30), false);
    invalid(EmailKind.WIN_BACK, new EmailTerms(percent(), null, 366, 30), false);
    invalid(EmailKind.WIN_BACK, new EmailTerms(percent(), BigDecimal.ZERO, 14, 30), false);
    invalid(EmailKind.WELCOME, new EmailTerms(percent(), null, 14, 1), true);
  }

  @Test
  void offer_takesOnlyItsOwnAmounts() {
    UUID dish = UUID.randomUUID();
    assertThat(new EmailOffer(Type.AMOUNT_OFF, null, TEN, null).isComplete()).isTrue();
    assertThat(new EmailOffer(Type.FREE_DISH, null, null, dish).isComplete()).isTrue();
    assertThat(EmailOffer.NONE.isComplete()).isFalse();

    misfit(Type.NONE, TEN, null, null);
    misfit(Type.PERCENT_OFF, null, null, null);
    misfit(Type.PERCENT_OFF, new BigDecimal("100.01"), null, null);
    misfit(Type.PERCENT_OFF, BigDecimal.ZERO, null, null);
    misfit(Type.PERCENT_OFF, TEN, TEN, null);
    misfit(Type.AMOUNT_OFF, null, BigDecimal.ZERO, null);
    misfit(Type.AMOUNT_OFF, null, null, null);
    misfit(Type.AMOUNT_OFF, null, TEN, dish);
    misfit(Type.FREE_DISH, TEN, null, dish);
  }

  private static void misfit(Type type, BigDecimal percent, BigDecimal amount, UUID dish) {
    assertThatThrownBy(() -> new EmailOffer(type, percent, amount, dish))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MarketingErrorCode.AUTOMATIC_EMAIL_INVALID);
  }

  private static void refusedOn(EmailKind kind, EmailOffer offer, int count) {
    AutomaticEmail email = new AutomaticEmail(kind, "Momo House");
    assertThatThrownBy(() -> email.change(draft(true, offer, count), MONDAY))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MarketingErrorCode.AUTOMATIC_EMAIL_NEEDS_OFFER);
    assertThat(email.isEnabled()).isFalse();
  }

  private static void invalid(EmailKind kind, EmailTerms terms, boolean includePast) {
    AutomaticEmail email = new AutomaticEmail(kind, "Momo House");
    EmailDraft draft = new EmailDraft(true, "Hi", "Come by.", terms, false, includePast);
    assertThatThrownBy(() -> email.change(draft, MONDAY))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MarketingErrorCode.AUTOMATIC_EMAIL_INVALID);
  }

  private static EmailOffer percent() {
    return new EmailOffer(Type.PERCENT_OFF, TEN, null, null);
  }

  private static EmailDraft draft(boolean enabled, EmailOffer offer, int count) {
    return new EmailDraft(
        enabled, " Hi ", "Come by.\n", new EmailTerms(offer, null, 14, count), false, false);
  }
}
