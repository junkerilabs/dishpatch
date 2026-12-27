package dev.manish.dishpatch.shared.privacy;

import java.util.List;
import java.util.Map;

/**
 * One module's records about a customer (KAN-69). Every module that keeps personal data about
 * customers has one bean of this type; the account export and deletion in {@code identity} call
 * them all, so they need not know the modules, which depend on {@code identity} and not the other
 * way round (ADR 0002).
 *
 * <p>Both methods run inside the caller's transaction, with the customer's tenant bound.
 */
public interface CustomerRecords {

  /**
   * What the module holds about the customer, in a form they can read: no internal notes and no
   * secrets.
   *
   * @param customer the customer
   * @return the records by section name, such as {@code orders}; no two modules share a name
   */
  Map<String, List<?>> export(CustomerIdentity customer);

  /**
   * Removes the customer's personal data for good. Rows kept for the restaurant's accounts, such as
   * orders, keep their amounts and lose who they were for.
   *
   * @param customer the customer
   * @throws dev.manish.dishpatch.shared.error.DomainException when the account can't be deleted
   *     yet, such as while an order is on its way; nothing is erased then, in any module
   */
  void erase(CustomerIdentity customer);
}
