package dev.manish.architecturefixtures.webhookbinding.menu.api.webhook;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MenuSyncWebhookController {

  @PostMapping("/webhooks/menu-sync")
  public String receive(@RequestBody MenuSyncEvent event) {
    return event.menuId();
  }

  public record MenuSyncEvent(String menuId) {}
}
