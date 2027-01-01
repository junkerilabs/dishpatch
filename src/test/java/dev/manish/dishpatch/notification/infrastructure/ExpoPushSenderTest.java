package dev.manish.dishpatch.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.notification.domain.PushMessage;
import dev.manish.dishpatch.notification.domain.PushSender.Handover;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Details;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Message;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Receipts;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Result;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Tickets;
import dev.manish.dishpatch.notification.infrastructure.ExpoPushClient.Wanted;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ExpoPushSenderTest {

  private static final Result GONE = new Result("error", null, new Details("DeviceNotRegistered"));
  private static final Result TOO_BIG = new Result("error", null, new Details("MessageTooBig"));

  private final ExpoPushClient client = mock(ExpoPushClient.class);
  private final ExpoPushSender sender = new ExpoPushSender(client);

  @Test
  void send_tellsWhatBecameOfEach_andOnlyAnUninstalledAppIsDead() {
    given(client.send(any()))
        .willReturn(new Tickets(List.of(new Result("ok", "ticket-1", null), GONE, TOO_BIG)));

    assertThat(sender.send(List.of(to("a"), to("b"), to("c"))))
        .containsExactly(
            new Handover(Optional.of("ticket-1"), false),
            new Handover(Optional.empty(), true),
            new Handover(Optional.empty(), false));
    verify(client).send(List.of(message("a"), message("b"), message("c")));
  }

  @Test
  void send_withASoundOfTheApps_namesItsFileForAniPhone_andItsChannelForAndroid() {
    given(client.send(any())).willReturn(new Tickets(List.of(new Result("ok", "1", null))));

    sender.send(List.of(new PushMessage("a", "Title", "Body", Map.of(), Optional.of("new-order"))));

    verify(client)
        .send(
            List.of(
                new Message(
                    "a", "Title", "Body", Map.of(), "new-order.wav", "new-order", "high", 3600)));
  }

  @Test
  void send_handsOverUpToHundredAtOnce_andKeepsTheOrder() {
    given(client.send(any()))
        .willAnswer(call -> {
          List<Message> batch = call.getArgument(0);
          return new Tickets(batch.stream().map(m -> new Result("ok", m.to(), null)).toList());
        });

    List<Handover> handovers =
        sender.send(IntStream.range(0, 201).mapToObj(i -> to("phone-" + i)).toList());

    verify(client, times(3)).send(any());
    assertThat(handovers).hasSize(201);
    assertThat(handovers.get(200).receipt()).contains("phone-200");
  }

  @Test
  void send_withAnAnswerThatFitsNoMessage_failsSoItIsSentAgain() {
    given(client.send(any())).willReturn(new Tickets(null));

    List<PushMessage> one = List.of(to("a"));
    assertThatIllegalStateException().isThrownBy(() -> sender.send(one));
  }

  @Test
  void deadAmong_readsReceipts_andLeavesOutThoseNotThereYet() {
    given(client.receipts(new Wanted(List.of("1", "2", "3", "4"))))
        .willReturn(
            new Receipts(Map.of("1", new Result("ok", null, null), "2", GONE, "3", TOO_BIG)));

    assertThat(sender.deadAmong(List.of("1", "2", "3", "4"))).containsExactly("2");
  }

  private static PushMessage to(String token) {
    return new PushMessage(
        token, "Title", "Body", Map.of("kind", "CANCELLED_ORDER"), Optional.empty());
  }

  private static Message message(String token) {
    return new Message(
        token, "Title", "Body", Map.of("kind", "CANCELLED_ORDER"), "default", null, "high", 3600);
  }
}
