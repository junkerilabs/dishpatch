package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaves as Stripe's simulated card reader does, by Stripe's documentation of server-driven
 * Terminal payments: what a reader is asked stays with it until somebody holds a card to it,
 * presses cancel, or asks it something else, and a payment can be charged once. Tests play the
 * guest. Switch it on with {@link #standIn}; resetting WireMock switches it off.
 */
final class SimulatedTerminal implements ResponseDefinitionTransformerV2 {

  /** The code that Stripe's own simulated S710 would be paired with. */
  static final String CODE = "simulated-s710";

  private static final String NAME = "simulated-terminal";
  private static final JsonMapper JSON = JsonMapper.shared();

  private final AtomicInteger ids = new AtomicInteger();
  private final Map<String, Map<String, Object>> intents =
      Collections.synchronizedMap(new LinkedHashMap<>());
  private final Map<String, Map<String, Object>> readers =
      Collections.synchronizedMap(new LinkedHashMap<>());
  private final Map<String, Object> byKey = new HashMap<>();
  private final List<String> calls = new CopyOnWriteArrayList<>();
  private final ReentrantLock turns = new ReentrantLock();
  private volatile String refundStatus = "succeeded";
  private volatile String account;
  private volatile boolean silent;

  /**
   * Answers for Stripe from now on, with no readers and no payments.
   *
   * @param stripeApi the stand-in for Stripe's API
   * @param accountId the only account that calls may name
   */
  void standIn(WireMockServer stripeApi, String accountId) {
    intents.clear();
    readers.clear();
    byKey.clear();
    calls.clear();
    refundStatus = "succeeded";
    account = accountId;
    silent = false;
    stripeApi.stubFor(
        any(urlPathMatching("/v1/(payment_intents|refunds|terminal)(/.*)?"))
            .willReturn(aResponse().withTransformers(NAME)));
  }

  /** The guest holds a card that is approved to the reader, with a tip they picked before. */
  void tap(String readerId, int tip) {
    Map<String, Object> intent = intent(readerId);
    intent.put("status", "succeeded");
    intent.put("amount", (Integer) intent.get("amount") + tip);
    if (tip > 0) {
      intent.put("amount_details", Map.of("tip", Map.of("amount", tip)));
    }
    intent.put(
        "latest_charge",
        Map.of(
            "id",
            "ch_%s".formatted(intent.get("id")),
            "object",
            "charge",
            "payment_method_details",
            Map.of(
                "type",
                "card_present",
                "card_present",
                Map.of(
                    "brand",
                    "visa",
                    "last4",
                    "4242",
                    "receipt",
                    Map.of(
                        "application_preferred_name",
                        "Visa Credit",
                        "dedicated_file_name",
                        "A0000000031010")))));
    act(readerId, "succeeded", null, null);
  }

  /** The guest holds a card that the bank declines to the reader. */
  void declined(String readerId) {
    act(readerId, "failed", "card_declined", "Your card was declined.");
  }

  /** The guest presses cancel on the reader. */
  void guestCancels(String readerId) {
    act(readerId, "failed", "customer_canceled", "The customer canceled the payment.");
  }

  /** The reader lost the internet, or is back. */
  void online(String readerId, boolean online) {
    readers.get(readerId).put("status", online ? "online" : "offline");
  }

  /** The reader was switched off and on: it shows its start page. */
  void restarted(String readerId) {
    readers.get(readerId).put("action", null);
  }

  /** Stripe's word on refunds from now on. */
  void refunds(String status) {
    refundStatus = status;
  }

  /** Stripe passes the next question on to the reader, and its own answer gets lost. */
  void answersNoMore(boolean now) {
    silent = now;
  }

  /** Stripe's event about a payment, as it stands. */
  String event(String intentId) {
    Map<String, Object> intent = intents.get(intentId);
    return JSON.writeValueAsString(
        Map.of(
            "id",
            "evt_%d".formatted(ids.incrementAndGet()),
            "object",
            "event",
            "type",
            "payment_intent.%s".formatted(intent.get("status")),
            "created",
            1_800_000_000L,
            "data",
            Map.of("object", intent)));
  }

  /** The payments that a card was charged for. */
  List<Map<String, Object>> charged() {
    return intents.values().stream()
        .filter(intent -> "succeeded".equals(intent.get("status")))
        .toList();
  }

  /** The newest payment's id. */
  String newest() {
    return new ArrayList<>(intents.keySet()).getLast();
  }

  /** What was asked of a payment. */
  Map<String, Object> payment(String intentId) {
    return Map.copyOf(intents.get(intentId));
  }

  /** What was asked of Stripe so far, such as {@code POST /v1/refunds}. */
  List<String> calls() {
    return List.copyOf(calls);
  }

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public boolean applyGlobally() {
    return false;
  }

  @Override
  public ResponseDefinition transform(ServeEvent event) {
    turns.lock();
    try {
      return serve(event.getRequest());
    } finally {
      turns.unlock();
    }
  }

  private ResponseDefinition serve(Request request) {
    String[] address = request.getUrl().split("\\?", 2);
    String path = address[0];
    calls.add("%s %s".formatted(request.getMethod().getName(), path));
    if (!account.equals(request.getHeader("Stripe-Account"))) {
      return error("account_invalid", "Another account.");
    }
    Map<String, String> body = form(request.getBodyAsString());
    String key = request.getHeader("Idempotency-Key");
    if (key != null && byKey.containsKey(key)) {
      return ok(byKey.get(key));
    }
    ResponseDefinition answer =
        answer(
            request.getMethod().getName(),
            path.substring("/v1/".length()).split("/"),
            body,
            address.length > 1 ? form(address[1]) : Map.of());
    if (key != null && answer.getStatus() == 200) {
      byKey.put(key, JSON.readValue(answer.getBody(), Object.class));
    }
    return answer;
  }

  private ResponseDefinition answer(
      String method, String[] path, Map<String, String> body, Map<String, String> query) {
    return switch (path[0]) {
      case "payment_intents" ->
          path.length == 1 ? newIntent(body) : onIntent(path[1], path.length > 2);
      case "refunds" -> refund(body);
      default ->
          switch (path[1]) {
            case "configurations" ->
                ok(Map.of("id", next("tmc"), "object", "terminal.configuration"));
            case "locations" -> ok(Map.of("id", next("tml"), "object", "terminal.location"));
            default ->
                path.length == 2
                    ? readers(method, body, query)
                    : onReader(method, path[2], path.length > 3 ? path[3] : "", body);
          };
    };
  }

  private ResponseDefinition newIntent(Map<String, String> body) {
    Map<String, Object> intent = new TreeMap<>();
    intent.put("id", next("pi"));
    intent.put("object", "payment_intent");
    intent.put("client_secret", "secret");
    intent.put("status", "requires_payment_method");
    intent.put("amount", Integer.valueOf(body.get("amount")));
    intent.put("currency", body.get("currency"));
    intent.put("types", body.getOrDefault("allowed_payment_method_types[0]", ""));
    intent.put("fee", body.getOrDefault("application_fee_amount", ""));
    Map<String, String> metadata = new HashMap<>();
    body.forEach((name, value) -> {
      if (name.startsWith("metadata[")) {
        metadata.put(name.substring("metadata[".length(), name.length() - 1), value);
      }
    });
    intent.put("metadata", metadata);
    intents.put((String) intent.get("id"), intent);
    return ok(intent);
  }

  private ResponseDefinition onIntent(String id, boolean cancel) {
    Map<String, Object> intent = intents.get(id);
    if (intent == null) {
      return error("resource_missing", "No such payment_intent.");
    }
    if (cancel) {
      if (!"requires_payment_method".equals(intent.get("status"))) {
        return error("payment_intent_unexpected_state", "It can't be canceled.");
      }
      intent.put("status", "canceled");
    }
    return ok(intent);
  }

  private ResponseDefinition refund(Map<String, String> body) {
    Map<String, Object> refund = new TreeMap<>();
    refund.put("id", next("re"));
    refund.put("object", "refund");
    refund.put("status", refundStatus);
    refund.put("amount", Integer.valueOf(body.get("amount")));
    if ("failed".equals(refundStatus)) {
      refund.put("failure_reason", "expired_or_canceled_card");
    }
    return ok(refund);
  }

  private ResponseDefinition readers(
      String method, Map<String, String> body, Map<String, String> query) {
    if ("GET".equals(method)) {
      return ok(
          Map.of(
              "object",
              "list",
              "data",
              readers.values().stream()
                  .filter(reader -> reader.get("location").equals(query.get("location")))
                  .toList()));
    }
    if (!CODE.equals(body.get("registration_code"))) {
      return error("resource_missing", "No such reader registration code.");
    }
    Map<String, Object> reader = new TreeMap<>();
    reader.put("id", next("tmr"));
    reader.put("object", "terminal.reader");
    reader.put("label", body.get("label"));
    reader.put("device_type", "simulated_stripe_s710");
    reader.put("serial_number", "SIM-%d".formatted(ids.get()));
    reader.put("status", "online");
    reader.put("location", body.get("location"));
    readers.put((String) reader.get("id"), reader);
    return ok(reader);
  }

  private ResponseDefinition onReader(
      String method, String id, String what, Map<String, String> body) {
    Map<String, Object> reader = readers.get(id);
    if (reader == null) {
      return error("resource_missing", "No such terminal.reader.");
    }
    boolean offline = !"online".equals(reader.get("status"));
    switch (what) {
      case "process_payment_intent" -> {
        if (offline) {
          return error("terminal_reader_offline", "Reader is currently offline.");
        }
        String intentId = body.get("payment_intent");
        if (!"requires_payment_method".equals(intents.get(intentId).get("status"))) {
          return error("intent_invalid_state", "It can't be processed.");
        }
        Map<String, Object> action = new HashMap<>();
        action.put("type", "process_payment_intent");
        action.put("status", "in_progress");
        action.put("process_payment_intent", Map.of("payment_intent", intentId));
        action.put("skip_tipping", body.getOrDefault("process_config[skip_tipping]", ""));
        reader.put("action", action);
        if (silent) {
          return error("terminal_reader_timeout", "The reader did not answer in time.");
        }
      }
      case "cancel_action" -> {
        if (offline) {
          return error("terminal_reader_offline", "Reader is currently offline.");
        }
        reader.put("action", null);
      }
      default -> {
        if ("DELETE".equals(method)) {
          readers.remove(id);
          return ok(Map.of("id", id, "object", "terminal.reader", "deleted", true));
        }
      }
    }
    return ok(reader);
  }

  private Map<String, Object> intent(String readerId) {
    @SuppressWarnings("unchecked")
    Map<String, Object> action = (Map<String, Object>) readers.get(readerId).get("action");
    @SuppressWarnings("unchecked")
    Map<String, Object> asked = (Map<String, Object>) action.get("process_payment_intent");
    return intents.get((String) asked.get("payment_intent"));
  }

  private void act(String readerId, String status, String code, String message) {
    @SuppressWarnings("unchecked")
    Map<String, Object> action = (Map<String, Object>) readers.get(readerId).get("action");
    action.put("status", status);
    action.put("failure_code", code);
    action.put("failure_message", message);
  }

  private String next(String prefix) {
    return "%s_%d".formatted(prefix, ids.incrementAndGet());
  }

  private static Map<String, String> form(String encoded) {
    Map<String, String> fields = new HashMap<>();
    for (String pair : StringUtils.tokenizeToStringArray(encoded, "&")) {
      String[] parts = pair.split("=", 2);
      fields.put(
          URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
          parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
    }
    return fields;
  }

  private static ResponseDefinition ok(Object body) {
    return respond(200, body);
  }

  private static ResponseDefinition error(String code, String message) {
    return respond(
        400,
        Map.of("error", Map.of("type", "invalid_request_error", "code", code, "message", message)));
  }

  private static ResponseDefinition respond(int status, Object body) {
    return aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/json")
        .withBody(JSON.writeValueAsString(body))
        .build();
  }
}
