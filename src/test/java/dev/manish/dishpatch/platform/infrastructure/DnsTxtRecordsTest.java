package dev.manish.dishpatch.platform.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.support.TestData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Reads TXT records from a small DNS server run by the test on a local port. */
class DnsTxtRecordsTest {

  private static final String RECORD_TEXT = "dishpatch-verification=%s".formatted(TestData.hex(32));

  private static final Map<String, List<String>> RECORDS =
      Map.of(
          "_dishpatch-verification.pasta.example", List.of(RECORD_TEXT, "other"),
          "split.pasta.example", List.of(RECORD_TEXT.substring(0, 10), RECORD_TEXT.substring(10)),
          "empty.pasta.example", List.of());

  private DatagramSocket socket;
  private Thread server;

  @BeforeEach
  void startServer() throws SocketException {
    socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
    server = Thread.ofVirtual().start(this::serve);
  }

  @AfterEach
  void stopServer() throws InterruptedException {
    socket.close();
    server.join();
  }

  @Test
  void lookUp_name_givesEachRecordText() {
    assertThat(dns().lookUp("_dishpatch-verification.pasta.example"))
        .containsExactlyInAnyOrder(RECORD_TEXT, "other");
  }

  @Test
  void lookUp_recordInSeveralStrings_givesThemSeparatedBySpaces() {
    assertThat(dns().lookUp("split.pasta.example"))
        .containsExactly(
            "%s %s".formatted(RECORD_TEXT.substring(0, 10), RECORD_TEXT.substring(10)));
  }

  @Test
  void lookUp_nameWithoutTxtRecords_isEmpty() {
    assertThat(dns().lookUp("empty.pasta.example")).isEmpty();
  }

  @Test
  void lookUp_unknownName_isEmpty() {
    assertThat(dns().lookUp("missing.pasta.example")).isEmpty();
  }

  @Test
  void lookUp_serverNotAnswering_isUnavailable() {
    socket.close();

    assertThatThrownBy(() -> dns().lookUp("_dishpatch-verification.pasta.example"))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.SERVICE_UNAVAILABLE));
  }

  @Test
  void lookUp_withSystemResolvers_answersOrSaysDnsIsUnavailable() {
    // Whether this machine can reach a resolver varies; either answer is the documented one.
    try {
      assertThat(new DnsTxtRecords(null).lookUp("missing.invalid")).isEmpty();
    } catch (DomainException e) {
      assertThat(e.code()).isEqualTo(PlatformErrorCode.SERVICE_UNAVAILABLE);
    }
  }

  private DnsTxtRecords dns() {
    return new DnsTxtRecords(
        "dns://%s:%d"
            .formatted(InetAddress.getLoopbackAddress().getHostAddress(), socket.getLocalPort()));
  }

  private void serve() {
    byte[] buffer = new byte[512];
    while (!socket.isClosed()) {
      DatagramPacket request = new DatagramPacket(buffer, buffer.length);
      try {
        socket.receive(request);
        byte[] reply = answer(ByteBuffer.wrap(request.getData(), 0, request.getLength()));
        socket.send(new DatagramPacket(reply, reply.length, request.getSocketAddress()));
      } catch (IOException e) {
        return;
      }
    }
  }

  /** Answers one query with the name's TXT records, or with "no such name". */
  private static byte[] answer(ByteBuffer query) {
    final short id = query.getShort();
    query.position(12);
    int questionStart = query.position();
    StringBuilder name = new StringBuilder();
    for (int length = query.get(); length > 0; length = query.get()) {
      byte[] label = new byte[length];
      query.get(label);
      name.append(name.isEmpty() ? "" : ".").append(new String(label, StandardCharsets.US_ASCII));
    }
    query.position(query.position() + 4);
    byte[] question = new byte[query.position() - questionStart];
    query.get(questionStart, question);
    List<String> texts = RECORDS.get(name.toString());

    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteBuffer header = ByteBuffer.allocate(12);
    header.putShort(id);
    header.putShort((short) (texts == null ? 0x8183 : 0x8180));
    header.putShort((short) 1);
    header.putShort((short) (texts == null || texts.isEmpty() ? 0 : 1));
    header.putShort((short) 0).putShort((short) 0);
    out.writeBytes(header.array());
    out.writeBytes(question);
    if (texts != null && !texts.isEmpty()) {
      boolean split = name.toString().startsWith("split.");
      if (split) {
        out.writeBytes(record(texts));
      } else {
        // One record per text; the header's answer count is patched below.
        for (String text : texts) {
          out.writeBytes(record(List.of(text)));
        }
      }
    }
    byte[] reply = out.toByteArray();
    int answers =
        texts == null || texts.isEmpty()
            ? 0
            : name.toString().startsWith("split.") ? 1 : texts.size();
    reply[6] = (byte) (answers >> 8);
    reply[7] = (byte) answers;
    return reply;
  }

  private static byte[] record(List<String> strings) {
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    for (String text : strings) {
      byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
      data.write(bytes.length);
      data.writeBytes(bytes);
    }
    ByteBuffer record = ByteBuffer.allocate(12 + data.size());
    record.putShort((short) 0xC00C).putShort((short) 16).putShort((short) 1).putInt(60);
    record.putShort((short) data.size()).put(data.toByteArray());
    return record.array();
  }
}
