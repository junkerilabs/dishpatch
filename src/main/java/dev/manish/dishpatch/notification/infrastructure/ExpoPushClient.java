package dev.manish.dishpatch.notification.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** Expo's push service, which passes messages on to Apple's and Google's (KAN-371). */
@HttpExchange("/--/api/v2/push")
interface ExpoPushClient {

  /** Hands over at most 100 messages for one app. The tickets come back in the same order. */
  @PostExchange("/send")
  Tickets send(@RequestBody List<Message> messages);

  /** What became of at most 1,000 messages; a receipt that is not there yet is left out. */
  @PostExchange("/getReceipts")
  Receipts receipts(@RequestBody Wanted wanted);

  /**
   * One message to one phone.
   *
   * @param to the phone's token
   * @param title the first line
   * @param body the second line
   * @param data what the app gets with it
   * @param sound the sound on an iPhone: a file in the app, or {@code default}
   * @param channelId the channel on Android, which sets the sound there; {@code null} for the app's
   *     usual one. Android shows nothing when the app has not made the channel
   * @param priority delivered at once, also to a phone at rest
   * @param ttl how many seconds a phone that is off still gets it
   */
  record Message(
      String to,
      String title,
      String body,
      Map<String, String> data,
      String sound,
      @JsonInclude(JsonInclude.Include.NON_NULL) String channelId,
      String priority,
      long ttl) {

    /** Leaves out the token, which is enough to write to the phone. */
    @Override
    public String toString() {
      return "Message[title=%s]".formatted(title);
    }
  }

  /** The receipts asked for. */
  record Wanted(List<String> ids) {}

  /** The answer to {@link #send}. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Tickets(List<Result> data) {

    /** Reads a missing list as an empty one. */
    public Tickets {
      data = data == null ? List.of() : List.copyOf(data);
    }
  }

  /** The answer to {@link #receipts}. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Receipts(Map<String, Result> data) {

    /** Reads a missing map as an empty one. */
    public Receipts {
      data = data == null ? Map.of() : Map.copyOf(data);
    }
  }

  /**
   * What became of one message.
   *
   * @param status {@code ok} or {@code error}
   * @param id what to ask for the receipt with; only on a ticket that is {@code ok}
   * @param details why it failed
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Result(String status, String id, Details details) {

    boolean isOk() {
      return "ok".equals(status);
    }

    /** Expo's word for what went wrong. */
    String error() {
      return details == null || details.error() == null ? "unknown" : details.error();
    }
  }

  /** Why a message failed. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Details(String error) {}
}
