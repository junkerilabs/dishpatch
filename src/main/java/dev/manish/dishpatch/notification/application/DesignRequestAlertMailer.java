package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OperatorContacts;
import dev.manish.dishpatch.identity.OperatorContacts.OperatorContact;
import dev.manish.dishpatch.platform.DesignRequestNotices;
import dev.manish.dishpatch.platform.DesignRequestNotices.DesignRequestNotice;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Sends the {@code design-request} email when its task runs. Nothing is sent when the operator is
 * no longer active or the request is already done.
 */
@Service
public class DesignRequestAlertMailer {

  private static final Logger LOG = LoggerFactory.getLogger(DesignRequestAlertMailer.class);

  private final OperatorContacts operators;
  private final DesignRequestNotices requests;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param operators the platform's operators
   * @param requests the design requests
   * @param mailer renders and sends the message
   */
  public DesignRequestAlertMailer(
      OperatorContacts operators, DesignRequestNotices requests, Mailer mailer) {
    this.operators = operators;
    this.requests = requests;
    this.mailer = mailer;
  }

  /**
   * Sends the email of one task.
   *
   * @param task the design request and the operator
   */
  public void send(DesignRequestAlertTask task) {
    Optional<OperatorContact> operator = operators.activeOperator(task.operatorId());
    Optional<DesignRequestNotice> notice = requests.open(task.designRequestId());
    if (operator.isEmpty() || notice.isEmpty()) {
      LOG.info(
          "Skipped the email about design request {}: it is done, or the operator is gone",
          task.designRequestId());
      return;
    }
    DesignRequestNotice request = notice.get();
    mailer.send(
        MailMessage.toTeam(
            operator.get().email(),
            "Design request from %s".formatted(request.restaurant()),
            "design-request",
            Map.of(
                "name", operator.get().name(),
                "restaurant", request.restaurant(),
                "sentBy", request.sentBy(),
                "note", request.note())));
  }
}
