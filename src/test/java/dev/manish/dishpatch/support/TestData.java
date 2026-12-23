package dev.manish.dishpatch.support;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import net.datafaker.Faker;

/**
 * Made-up values for tests: emails, names, IP addresses and fake keys and tokens, drawn from
 * Datafaker so no test holds a literal that looks like a secret or someone's address. Values are
 * random on every run, and no email repeats within a run. Tests check a value's shape or compare it
 * with the same variable, never with an exact generated value.
 *
 * <p>Use this class rather than writing values by hand or making another Faker. Its methods are
 * guarded by one lock because a Faker is not safe to share between threads.
 */
// skipcq: JAVA-W1088 A test-data helper, not a test class; the Test prefix names what it holds.
public final class TestData {

  private static final Faker FAKER = new Faker(Locale.ENGLISH, new SecureRandom());
  private static final AtomicLong COUNTER = new AtomicLong();
  private static final ReentrantLock LOCK = new ReentrantLock();

  private TestData() {}

  /**
   * An email address on the reserved {@code example.com} domain, different from every other one
   * this class has given in the run.
   *
   * @return the address in lower case
   */
  public static String email() {
    String name =
        locked(() -> FAKER.name().firstName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""));
    return "%s.%d@example.com".formatted(name, COUNTER.incrementAndGet());
  }

  /**
   * A person's full name.
   *
   * @return the name
   */
  public static String fullName() {
    return locked(() -> FAKER.name().fullName());
  }

  /**
   * A storefront host name on the reserved {@code .test} top-level domain, different from every
   * other one this class has given in the run.
   *
   * @return the host name, in lower case
   */
  public static String domain() {
    String word =
        locked(() -> FAKER.word().noun().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""));
    return "%s-%d.shop.test".formatted(word.isEmpty() ? "shop" : word, COUNTER.incrementAndGet());
  }

  /**
   * A short title, such as a tier, reward or campaign name, different from every other one this
   * class has given in the run.
   *
   * @return a few words and a number, at most 40 characters
   */
  public static String title() {
    String words = locked(() -> FAKER.commerce().productName());
    String suffix = " %d".formatted(COUNTER.incrementAndGet());
    return words.substring(0, Math.min(words.length(), 40 - suffix.length())).strip() + suffix;
  }

  /**
   * A password long enough for the sign-up rules and too random to be on a common-password list.
   *
   * @return twenty letters and digits
   */
  public static String password() {
    return locked(() -> FAKER.regexify("[A-Za-z0-9]{20}"));
  }

  /**
   * An IPv4 address, such as a client address in a request.
   *
   * @return the address in dotted form
   */
  public static String ipv4() {
    return locked(() -> FAKER.internet().ipV4Address());
  }

  /**
   * A public IPv4 address, never loopback, private or link-local, for a client that must not look
   * like a local proxy.
   *
   * @return the address in dotted form
   */
  public static String publicIpv4() {
    return locked(() -> FAKER.internet().publicIpV4Address());
  }

  /**
   * An IPv6 address.
   *
   * @return the address
   */
  public static String ipv6() {
    return locked(() -> FAKER.internet().ipV6Address());
  }

  /**
   * A random lower-case hexadecimal string, such as a token or a hash.
   *
   * @param length how many hex digits
   * @return the string
   */
  public static String hex(int length) {
    return locked(() -> FAKER.regexify("[0-9a-f]{%d}".formatted(length)));
  }

  /**
   * A random string of decimal digits, such as a one-time code.
   *
   * @param length how many digits
   * @return the string
   */
  public static String digits(int length) {
    return locked(() -> FAKER.number().digits(length));
  }

  /**
   * A fake key or secret of letters and digits after a prefix, such as {@code sk_test_}, for checks
   * that a value of the right shape is stored, masked or refused.
   *
   * @param prefix what the value starts with, possibly empty
   * @param length how many characters follow the prefix
   * @return the value
   */
  public static String secret(String prefix, int length) {
    return prefix.concat(locked(() -> FAKER.regexify("[A-Za-z0-9]{%d}".formatted(length))));
  }

  private static <T> T locked(Supplier<T> value) {
    LOCK.lock();
    try {
      return value.get();
    } finally {
      LOCK.unlock();
    }
  }
}
