package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * A menu item's uploaded picture (KAN-317). The upload is checked before the change's transaction
 * starts, so neither the menu's lock nor a database connection waits on the picture store.
 */
@Service
public class MenuItemImages {

  private final MenuItems items;
  private final ImageUploads uploads;

  /**
   * Creates the service.
   *
   * @param items reads and changes items
   * @param uploads signs and checks uploads
   */
  MenuItemImages(MenuItems items, ImageUploads uploads) {
    this.items = items;
    this.uploads = uploads;
  }

  /**
   * Signs one picture upload for an item.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param file the file's type and size
   * @return the signed upload
   */
  public UploadTicket ticket(StaffMember staff, UUID itemId, ImageUploadRequest file) {
    items.requireEditor(staff, itemId);
    return uploads.ticket(purpose(itemId), file);
  }

  /**
   * Shows an uploaded picture on an item, after checking the upload.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @param publicId the upload's id
   * @return the changed item
   */
  public MenuItem attach(StaffMember staff, UUID itemId, IfMatch precondition, String publicId) {
    items.requireEditor(staff, itemId);
    return items.showUpload(
        staff, itemId, precondition, uploads.confirm(purpose(itemId), publicId));
  }

  private static String purpose(UUID itemId) {
    return "menu-items/%s".formatted(itemId);
  }
}
