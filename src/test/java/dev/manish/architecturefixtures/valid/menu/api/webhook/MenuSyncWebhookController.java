package dev.manish.architecturefixtures.valid.menu.api.webhook;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MenuSyncWebhookController {

  @PostMapping("/webhooks/menu-sync")
  public void receive(@RequestBody byte[] body) {
    // A real controller checks the signature over these bytes before parsing them.
  }
}
