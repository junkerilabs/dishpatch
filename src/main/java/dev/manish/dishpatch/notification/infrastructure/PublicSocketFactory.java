package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.shared.net.PrivateNetworks;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.util.function.Predicate;
import javax.net.SocketFactory;

/**
 * Sockets that connect to public addresses only. The address is checked as the socket connects to
 * it, so a host that changes its DNS answer after an earlier check gains nothing. Jakarta Mail puts
 * TLS on top of these sockets itself.
 *
 * <p>Jakarta Mail asks for an unconnected socket; the ways to get a connected one are refused, so
 * that none goes around the check.
 */
final class PublicSocketFactory extends SocketFactory {

  private final Predicate<InetAddress> refused;

  /** Creates a factory that refuses private addresses. */
  PublicSocketFactory() {
    this(PrivateNetworks::contains);
  }

  /**
   * Creates a factory with a rule of its own, for tests whose server is on this computer.
   *
   * @param refused whether an address may not be connected to
   */
  PublicSocketFactory(Predicate<InetAddress> refused) {
    this.refused = refused;
  }

  @Override
  public Socket createSocket() {
    return new PublicSocket(refused);
  }

  @Override
  public Socket createSocket(String host, int port) {
    throw connected();
  }

  @Override
  public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
    throw connected();
  }

  @Override
  public Socket createSocket(InetAddress host, int port) {
    throw connected();
  }

  @Override
  public Socket createSocket(
      InetAddress address, int port, InetAddress localAddress, int localPort) {
    throw connected();
  }

  private static UnsupportedOperationException connected() {
    return new UnsupportedOperationException("Create the socket first, then connect it");
  }

  /** A socket that refuses to connect to a private address. */
  private static final class PublicSocket extends Socket {

    private final Predicate<InetAddress> refused;

    PublicSocket(Predicate<InetAddress> refused) {
      this.refused = refused;
    }

    @Override
    public void connect(SocketAddress endpoint) throws IOException {
      connect(endpoint, 0);
    }

    @Override
    public void connect(SocketAddress endpoint, int timeout) throws IOException {
      if (endpoint instanceof InetSocketAddress address
          && !address.isUnresolved()
          && refused.test(address.getAddress())) {
        throw new IOException("The address is on a private network");
      }
      super.connect(endpoint, timeout);
    }
  }
}
