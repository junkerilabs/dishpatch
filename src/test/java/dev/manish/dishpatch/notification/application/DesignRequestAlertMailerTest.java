package dev.manish.dishpatch.notification.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.OperatorContacts;
import dev.manish.dishpatch.identity.OperatorContacts.OperatorContact;
import dev.manish.dishpatch.platform.DesignRequestNotices;
import dev.manish.dishpatch.platform.DesignRequestNotices.DesignRequestNotice;
import dev.manish.dishpatch.support.TestData;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The email itself is checked over SMTP in {@code DesignRequestE2eIT}. */
class DesignRequestAlertMailerTest {

  private final OperatorContacts operators = mock(OperatorContacts.class);
  private final DesignRequestNotices requests = mock(DesignRequestNotices.class);
  private final Mailer mailer = mock(Mailer.class);
  private final DesignRequestAlertTask task =
      new DesignRequestAlertTask(UUID.randomUUID(), UUID.randomUUID(), "req-1");

  @Test
  void disabledOperators_andFinishedRequests_getNoEmail() {
    DesignRequestAlertMailer alerts = new DesignRequestAlertMailer(operators, requests, mailer);
    when(operators.activeOperator(task.operatorId())).thenReturn(Optional.empty());
    when(requests.open(task.designRequestId()))
        .thenReturn(Optional.of(new DesignRequestNotice("Pasta Palace", "Ana", "New colors")));
    alerts.send(task);

    when(operators.activeOperator(task.operatorId()))
        .thenReturn(Optional.of(new OperatorContact(TestData.email(), TestData.fullName())));
    when(requests.open(task.designRequestId())).thenReturn(Optional.empty());
    alerts.send(task);

    verifyNoInteractions(mailer);
  }
}
