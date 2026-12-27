package dev.manish.dishpatch.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.support.TestData;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LocationEmailSettingsTest {

  @Test
  void newSettings_sendEverything_untilTheLocationChooses() {
    LocationEmailSettings settings = new LocationEmailSettings(UUID.randomUUID());

    assertThat(settings.choice()).isEqualTo(Choice.DEFAULT);

    String replyTo = TestData.email();
    settings.choose(new Choice(false, true, false, Optional.of("  %s ".formatted(replyTo))));
    assertThat(settings.choice()).isEqualTo(new Choice(false, true, false, Optional.of(replyTo)));
    settings.choose(new Choice(true, true, true, Optional.of("  ")));
    assertThat(settings.choice().replyTo()).isEmpty();
  }

  @Test
  void eachStatus_mapsToItsEmail_onlyWhenTheLocationSendsIt() {
    // A location cannot turn cancellations off: the customer must learn the order will not come.
    final Choice allUpdatesOff = new Choice(false, false, false, Optional.empty());

    assertThat(Choice.DEFAULT.emailFor(OrderStatus.CONFIRMED)).contains(StatusEmail.CONFIRMED);
    assertThat(Choice.DEFAULT.emailFor(OrderStatus.READY_FOR_PICKUP)).contains(StatusEmail.READY);
    assertThat(Choice.DEFAULT.emailFor(OrderStatus.OUT_FOR_DELIVERY))
        .contains(StatusEmail.OUT_FOR_DELIVERY);
    assertThat(Choice.DEFAULT.emailFor(OrderStatus.CANCELLED)).contains(StatusEmail.CANCELLED);
    for (OrderStatus quiet :
        new OrderStatus[] {
          OrderStatus.PENDING,
          OrderStatus.PREPARING,
          OrderStatus.READY,
          OrderStatus.PICKED_UP,
          OrderStatus.DELIVERED
        }) {
      assertThat(Choice.DEFAULT.emailFor(quiet)).as(quiet.name()).isEmpty();
    }
    assertThat(allUpdatesOff.emailFor(OrderStatus.CONFIRMED)).isEmpty();
    assertThat(allUpdatesOff.emailFor(OrderStatus.READY_FOR_PICKUP)).isEmpty();
    assertThat(allUpdatesOff.emailFor(OrderStatus.OUT_FOR_DELIVERY)).isEmpty();
    assertThat(allUpdatesOff.emailFor(OrderStatus.CANCELLED)).contains(StatusEmail.CANCELLED);
    assertThat(StatusEmail.CANCELLED.optional()).isFalse();
    assertThat(StatusEmail.READY.optional()).isTrue();
  }

  @Test
  void customerPreference_canBeChangedBackAndForth() {
    CustomerEmailPreference preference =
        new CustomerEmailPreference(UUID.randomUUID(), false, false);
    assertThat(preference.wantsOrderUpdates()).isFalse();
    preference.choose(true, true);
    assertThat(preference.wantsOrderUpdates()).isTrue();
    assertThat(preference.wantsMarketingEmails()).isTrue();
  }
}
