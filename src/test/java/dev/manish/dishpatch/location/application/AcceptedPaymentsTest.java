package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.CardPayments;
import dev.manish.dishpatch.location.CardPayments.CardSetup;
import dev.manish.dishpatch.location.application.AcceptedPayments.Accepted;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.LocationSettings.PaymentMethods;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AcceptedPaymentsTest {

  private static final CardSetup CARD = new CardSetup("pk_test_1", "acct_1");

  private final UUID location = UUID.randomUUID();
  private final CardPayments cards = mock(CardPayments.class);
  private final AcceptedPayments payments = new AcceptedPayments(cards);

  @Test
  void online_isAccepted_onceTheAccountCanCharge() {
    when(cards.setup(location)).thenReturn(Optional.of(CARD));

    Accepted accepted = payments.now(location, taking(new PaymentMethods(true, false, true)));

    assertThat(accepted.methods()).isEqualTo(new PaymentMethods(true, false, true));
    assertThat(accepted.card()).contains(CARD);
  }

  @Test
  void online_isLeftOut_whileTheAccountCannotCharge_andCashStays() {
    when(cards.setup(location)).thenReturn(Optional.empty());

    Accepted accepted = payments.now(location, taking(new PaymentMethods(true, true, true)));

    assertThat(accepted.methods()).isEqualTo(new PaymentMethods(false, true, true));
    assertThat(accepted.card()).isEmpty();
  }

  @Test
  void online_switchedOff_staysOff_withoutAskingAboutTheAccount() {
    Accepted accepted = payments.now(location, taking(new PaymentMethods(false, false, true)));

    assertThat(accepted.methods()).isEqualTo(new PaymentMethods(false, false, true));
    assertThat(accepted.card()).isEmpty();
    verifyNoInteractions(cards);
  }

  private static LocationSettings taking(PaymentMethods methods) {
    return new LocationSettings(methods, null, null, true, null);
  }
}
