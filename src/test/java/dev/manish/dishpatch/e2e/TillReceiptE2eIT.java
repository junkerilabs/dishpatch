package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.Mailbox;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/** Someone at the counter gives an address for their receipt (KAN-493). */
class TillReceiptE2eIT extends TillE2eTest {

  @Test
  void walkInWithoutDetails_getsTheReceiptAtTheAddressTheyGive_andItIsNotSaved() throws Exception {
    String order = takeOrder(cashier);
    openDrawer(cashier, "100.00");
    payCash(cashier, order, "10.00").expectStatus().is2xxSuccessful();
    String address = newEmail();

    send(order, address).expectStatus().isAccepted();

    JsonNode shown = order(cashier, order);
    String subject = "Your receipt for order %s".formatted(shown.get("orderNumber").asString());
    String body = Mailbox.text(mailbox().await(subject, address));
    assertThat(body)
        .contains("Here is your receipt from Main Street", "2 x Cola", "Total: $6.40", "Paid")
        .contains("For here")
        .doesNotContain("we will let you know", "Check your order");
    assertThat(shown.toString()).doesNotContain(address);
  }

  @Test
  void mistypedAddress_isRefused() {
    String order = takeOrder(cashier);

    for (String wrong : new String[] {"sara", "sara@example", "sara@example.c", "sara@@x.com"}) {
      send(order, wrong).expectStatus().isBadRequest();
    }
  }

  private ResponseSpec send(String order, String email) {
    return cashier.post(
        "/api/v1/orders/%s/receipt-emails".formatted(order), Map.of("email", email));
  }
}
