package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import javax.naming.Context;
import javax.naming.NameNotFoundException;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;

/**
 * Reads DNS TXT records with the JDK's own JNDI DNS provider, so no DNS library is needed. Used to
 * check that a tenant controls a domain before it routes requests (KAN-158).
 */
public class DnsTxtRecords {

  private static final String TXT = "TXT";

  private final String server;

  /**
   * Creates the lookup.
   *
   * @param server the DNS server as a {@code dns://host:port} URL, or null for the system's
   *     resolvers
   */
  public DnsTxtRecords(String server) {
    this.server = server;
  }

  /**
   * The texts of a name's TXT records.
   *
   * @param name the DNS name
   * @return each record's text, empty when the name or its TXT records do not exist; a record made
   *     of several strings comes back as those strings separated by spaces
   * @throws DomainException with {@code SERVICE_UNAVAILABLE} when DNS cannot be asked
   */
  // The context factory is fixed to the JDK's DNS provider, which only returns record text and
  // never Java objects, and the name is a host name already checked by TenantDomain#canonical.
  // InitialDirContext only takes a Hashtable.
  @SuppressWarnings({"BanJNDI", "JdkObsolete"})
  public List<String> lookUp(String name) {
    Hashtable<String, String> environment = new Hashtable<>();
    environment.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.dns.DnsContextFactory");
    environment.put("com.sun.jndi.dns.timeout.initial", "2000");
    environment.put("com.sun.jndi.dns.timeout.retries", "2");
    if (server != null) {
      environment.put(Context.PROVIDER_URL, server);
    }
    try {
      DirContext context = new InitialDirContext(environment);
      try {
        return texts(context.getAttributes(name, new String[] {TXT}).get(TXT));
      } finally {
        context.close();
      }
    } catch (NameNotFoundException e) {
      return List.of();
    } catch (NamingException e) {
      throw new DomainException(
          PlatformErrorCode.SERVICE_UNAVAILABLE, "DNS could not be asked about %s".formatted(name));
    }
  }

  private static List<String> texts(Attribute records) throws NamingException {
    List<String> texts = new ArrayList<>();
    if (records == null) {
      return texts;
    }
    NamingEnumeration<?> values = records.getAll();
    while (values.hasMore()) {
      texts.add(values.next().toString());
    }
    return texts;
  }
}
