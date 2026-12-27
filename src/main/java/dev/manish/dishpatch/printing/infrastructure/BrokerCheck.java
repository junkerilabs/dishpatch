package dev.manish.dishpatch.printing.infrastructure;

import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException;
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3SubAckException;
import com.hivemq.client.mqtt.mqtt3.message.connect.connack.Mqtt3ConnAck;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Tests a restaurant's own broker before anything prints through it (KAN-210): connects once, signs
 * in and subscribes to the topics its printers answer on. It cannot tell whether the broker's rules
 * let the account send jobs, because MQTT 3.1.1 never reports a refused publish; a test page shows
 * that.
 */
@Component
public class BrokerCheck {

  private static final Logger LOG = LoggerFactory.getLogger(BrokerCheck.class);

  /** How long the whole test may take; someone is waiting for the answer. */
  static final Duration TIMEOUT = Duration.ofSeconds(10);

  private final BrokerAddresses addresses;

  /**
   * Creates the check.
   *
   * @param addresses looks up and vets the broker's address
   */
  public BrokerCheck(BrokerAddresses addresses) {
    this.addresses = addresses;
  }

  /**
   * Tests a broker. It blocks for up to {@link #TIMEOUT}, so call it outside any transaction.
   *
   * @param broker the broker's settings
   * @throws DomainException {@code PRINTER_BROKER_REFUSED}, saying what failed
   */
  public void requireWorking(PrintingSettings broker) {
    Mqtt3AsyncClient client =
        MqttPrinterConnection.client(broker, addresses.resolve(broker)).buildAsync();
    CompletableFuture<Mqtt3ConnAck> connection = client.connectWith().cleanSession(true).send();
    try {
      connection
          .thenCompose(connected ->
              client
                  .subscribeWith()
                  .addSubscription()
                  .topicFilter(broker.replyTopic())
                  .qos(MqttQos.AT_LEAST_ONCE)
                  .applySubscription()
                  .addSubscription()
                  .topicFilter(broker.heartbeatTopic())
                  .qos(MqttQos.AT_MOST_ONCE)
                  .applySubscription()
                  .send())
          .get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw refused("The connection test was interrupted.");
    } catch (TimeoutException e) {
      throw refused("The broker did not answer in time.");
    } catch (ExecutionException e) {
      LOG.info("A restaurant's own printer broker failed its test: {}", e.getCause().toString());
      throw refused(reason(e.getCause()));
    } finally {
      // Ends the connection, also one that is only made after the test gave up.
      var unused = connection.thenCompose(connected -> client.disconnect());
    }
  }

  /** What to tell the owner about a failed test. */
  static String reason(Throwable cause) {
    if (cause instanceof Mqtt3ConnAckException) {
      return "The broker refused to sign this account in. Check the user name and password.";
    }
    if (cause instanceof Mqtt3SubAckException) {
      return "The broker does not let this account read the reply or heartbeat topic.";
    }
    return "No connection to the broker. Check its host, port and certificate.";
  }

  private static DomainException refused(String detail) {
    return new DomainException(PrintingErrorCode.PRINTER_BROKER_REFUSED, detail);
  }
}
