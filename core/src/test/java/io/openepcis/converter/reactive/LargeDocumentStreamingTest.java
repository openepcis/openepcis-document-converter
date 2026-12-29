/*
 * Copyright 2022-2026 benelog GmbH & Co. KG
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 */
package io.openepcis.converter.reactive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.Conversion;
import io.openepcis.converter.VersionTransformer;
import io.openepcis.converter.util.PublisherInputStream;
import io.smallrye.mutiny.Multi;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** A document is read only as far as the reader of the result needs it, and many conversions can run at once. */
class LargeDocumentStreamingTest {

  private static final int EVENTS = 5_000;
  private static final byte[] XML = xmlDocument(EVENTS);
  private static final int ALLOWED_AHEAD = 512 * 1024;

  @ParameterizedTest
  @EnumSource(value = EPCISFormat.class, names = {"JSON_LD", "XML"})
  void onlyTheRequestedPartIsRead(final EPCISFormat target) {
    final CountingInput input = new CountingInput(XML);
    final Received<byte[]> received = new Received<>(3);

    ReactiveVersionTransformer.builder().build().convert(input, xmlTo(target, EPCISVersion.VERSION_2_0_0))
        .subscribe(received);

    assertEquals(3, received.items.size());
    assertTrue(input.count.get() < ALLOWED_AHEAD, "bytes read: " + input.count.get() + " of " + XML.length);

    received.subscription.cancel();
    assertTrue(input.closed.get());
  }

  @Test
  void onlyTheRequestedEventsAreRead() {
    final CountingInput input = new CountingInput(XML);
    final Received<Object> received = new Received<>(3);

    ReactiveVersionTransformer.builder().build()
        .convertToEvents(input, xmlTo(EPCISFormat.JSON_LD, EPCISVersion.VERSION_2_0_0))
        .subscribe(received);

    assertEquals(3, received.items.size());
    assertTrue(input.count.get() < ALLOWED_AHEAD, "bytes read: " + input.count.get() + " of " + XML.length);
  }

  /** The way the REST service reads a result, with a client that stops reading. */
  @ParameterizedTest
  @EnumSource(value = EPCISFormat.class, names = {"JSON_LD", "XML"})
  void slowReaderDoesNotFillTheMemory(final EPCISFormat target) throws Exception {
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    final CountingInput input = new CountingInput(XML);
    try (InputStream result = new VersionTransformer(executor)
        .convert(input, xmlTo(target, EPCISVersion.VERSION_2_0_0))) {
      assertFalse(result.read() == -1);

      long before;
      do {
        before = input.count.get();
        Thread.sleep(300);
      } while (before != input.count.get());
      // version detection reads up to 1 MB ahead
      assertTrue(before < 2L * 1024 * 1024, "bytes read: " + before + " of " + XML.length);
    } finally {
      executor.shutdownNow();
    }
  }

  @ParameterizedTest
  @EnumSource(value = EPCISFormat.class, names = {"JSON_LD", "XML"})
  void everyEventArrives(final EPCISFormat target) {
    final long events = ReactiveVersionTransformer.builder().build()
        .convert(new ByteArrayInputStream(XML), xmlTo(target, EPCISVersion.VERSION_2_0_0))
        .map(part -> new String(part, StandardCharsets.UTF_8))
        .filter(part -> part.contains("urn:epcglobal:cbv:bizstep") || part.contains("eventTime"))
        .collect().with(java.util.stream.Collectors.counting())
        .await().atMost(Duration.ofMinutes(1));

    assertEquals(EVENTS, events);
  }

  /** Every conversion to XML 1.2 used to need a second thread of the same executor, and all of them waited. */
  @Test
  void parallelConversionsToXml12DoNotBlockEachOther() {
    final byte[] document = xmlDocument(100);
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    final ExecutorService readers = Executors.newFixedThreadPool(8);
    try {
      assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
        final VersionTransformer transformer = new VersionTransformer(executor);
        final List<CompletableFuture<String>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
          results.add(CompletableFuture.supplyAsync(() -> {
            try (InputStream result = transformer.convert(new ByteArrayInputStream(document),
                xmlTo(EPCISFormat.XML, EPCISVersion.VERSION_1_2_0))) {
              return new String(result.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
              throw new java.io.UncheckedIOException(e);
            }
          }, readers));
        }
        for (final CompletableFuture<String> result : results) {
          assertEquals(101, result.get().split("<ObjectEvent>").length);
        }
      });
    } finally {
      executor.shutdownNow();
      readers.shutdownNow();
    }
  }

  @Test
  void closeWakesUpAWaitingReader() throws Exception {
    final PublisherInputStream stream = PublisherInputStream.from(Multi.createFrom().<ByteBuffer>nothing());
    final CompletableFuture<Integer> read = CompletableFuture.supplyAsync(() -> {
      try {
        return stream.read();
      } catch (IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    });
    Thread.sleep(200);
    assertFalse(read.isDone());
    stream.close();
    assertEquals(-1, read.get(10, TimeUnit.SECONDS));
  }

  // A document cut off by an executor that takes no more work must not look like a complete one
  @ParameterizedTest
  @EnumSource(value = EPCISFormat.class, names = {"XML", "JSON_LD"})
  void executorShutDownInTheMiddleIsReportedAsAnError(final EPCISFormat format) throws Exception {
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    final EPCISVersion version = format == EPCISFormat.XML ? EPCISVersion.VERSION_1_2_0 : EPCISVersion.VERSION_2_0_0;
    try (InputStream converted = new VersionTransformer(executor)
        .convert(new ByteArrayInputStream(xmlDocument(5_000)), xmlTo(format, version))) {
      assertTrue(converted.read() >= 0);
      executor.shutdown();
      final IOException error = assertThrows(IOException.class, converted::readAllBytes);
      assertInstanceOf(RejectedExecutionException.class, error.getCause());
    } finally {
      executor.shutdownNow();
    }
  }

  private static Conversion xmlTo(final EPCISFormat format, final EPCISVersion version) {
    return Conversion.of(EPCISFormat.XML, EPCISVersion.VERSION_2_0_0, format, version);
  }

  private static byte[] xmlDocument(final int events) {
    final String event = "<ObjectEvent><eventTime>2025-01-01T10:00:00Z</eventTime>"
        + "<eventTimeZoneOffset>+01:00</eventTimeZoneOffset><epcList><epc>urn:epc:id:sgtin:9521321.012345.1</epc></epcList>"
        + "<action>OBSERVE</action><bizStep>urn:epcglobal:cbv:bizstep:shipping</bizStep>"
        + "<ex:note xmlns:ex=\"https://example.com/\">" + "x".repeat(1_000) + "</ex:note></ObjectEvent>";
    return ("<epcis:EPCISDocument xmlns:epcis=\"urn:epcglobal:epcis:xsd:2\" schemaVersion=\"2.0\" "
        + "creationDate=\"2025-01-01T10:00:00Z\"><EPCISBody><EventList>" + event.repeat(events)
        + "</EventList></EPCISBody></epcis:EPCISDocument>").getBytes(StandardCharsets.UTF_8);
  }

  private static final class CountingInput extends FilterInputStream {
    private final AtomicLong count = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    private CountingInput(final byte[] bytes) {
      super(new ByteArrayInputStream(bytes));
    }

    @Override
    public int read(final byte[] b, final int off, final int len) throws IOException {
      final int read = super.read(b, off, len);
      count.addAndGet(Math.max(read, 0));
      return read;
    }

    @Override
    public void close() throws IOException {
      closed.set(true);
      super.close();
    }
  }

  /** Asks for a few items once and never for more. */
  private static final class Received<T> implements Flow.Subscriber<T> {
    private final List<T> items = new ArrayList<>();
    private final long wanted;
    private Flow.Subscription subscription;

    private Received(final long wanted) {
      this.wanted = wanted;
    }

    @Override
    public void onSubscribe(final Flow.Subscription s) {
      subscription = s;
      s.request(wanted);
    }

    @Override
    public void onNext(final T item) {
      items.add(assertNotNullItem(item));
    }

    @Override
    public void onError(final Throwable failure) {
      throw new AssertionError(failure);
    }

    @Override
    public void onComplete() {
      // the document is longer than what is asked for
    }

    private static <T> T assertNotNullItem(final T item) {
      assertNotNull(item);
      return item;
    }
  }
}
