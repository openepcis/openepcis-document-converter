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
package io.openepcis.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.converter.reactive.ReactiveConversionSource;
import io.openepcis.converter.reactive.ReactiveXmlVersionTransformer;
import io.openepcis.converter.xml.DefaultXmlVersionTransformer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** An XML document must not make the server read its own files or call an address. */
class XmlExternalAccessTest {

  private static final String SECRET = "TOPSECRET42";

  @TempDir Path folder;

  @ParameterizedTest(name = "XML {0} to {1}")
  @CsvSource({"1.2,2.0", "2.0,1.2"})
  void externalEntityIsRefused(final String from, final String to) throws Exception {
    final Path secret = Files.writeString(folder.resolve("secret.txt"), SECRET);
    final String document =
        "<!DOCTYPE r [<!ENTITY e SYSTEM \"" + secret.toUri() + "\">]>"
            + document(from).replaceFirst("<epc>[^<]*</epc>", "<epc>&e;</epc>");
    assertTrue(document.contains("&e;"));

    assertThrows(FormatConverterException.class, () -> reactive(document, from, to));
    assertFalse(blocking(document, from, to).contains(SECRET));
  }

  @ParameterizedTest(name = "XML {0} to {1}")
  @CsvSource({"1.2,2.0", "2.0,1.2"})
  void externalDtdIsNotFetched(final String from, final String to) throws Exception {
    final AtomicInteger calls = new AtomicInteger();
    final HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          calls.incrementAndGet();
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();
    try {
      final String plain = document(from);
      final String document =
          "<!DOCTYPE r SYSTEM \"http://127.0.0.1:"
              + server.getAddress().getPort()
              + "/x.dtd\">"
              + plain;

      assertEquals(reactive(plain, from, to), reactive(document, from, to));
      assertEquals(blocking(plain, from, to), blocking(document, from, to));
      assertEquals(0, calls.get());
    } finally {
      server.stop(0);
    }
  }

  private static String document(final String version) {
    return """
        <epcis:EPCISDocument xmlns:epcis="urn:epcglobal:epcis:xsd:%s" schemaVersion="%s"
            creationDate="2025-01-01T10:00:00Z"><EPCISBody><EventList><ObjectEvent>
          <eventTime>2025-01-01T10:00:00Z</eventTime>
          <eventTimeZoneOffset>+01:00</eventTimeZoneOffset>
          <epcList><epc>urn:epc:id:sgtin:9521321.012345.1</epc></epcList>
          <action>OBSERVE</action>
        </ObjectEvent></EventList></EPCISBody></epcis:EPCISDocument>
        """.formatted("1.2".equals(version) ? "1" : "2", version);
  }

  private static Conversion conversion(final String from, final String to) {
    return Conversion.of(
        EPCISFormat.XML,
        EPCISVersion.fromString(from).orElseThrow(),
        EPCISFormat.XML,
        EPCISVersion.fromString(to).orElseThrow());
  }

  private static String reactive(final String document, final String from, final String to) {
    final ByteArrayOutputStream converted = new ByteArrayOutputStream();
    new ReactiveXmlVersionTransformer()
        .transform(
            ReactiveConversionSource.fromBytes(document.getBytes(StandardCharsets.UTF_8)),
            conversion(from, to))
        .subscribe()
        .asIterable()
        .forEach(converted::writeBytes);
    return converted.toString(StandardCharsets.UTF_8);
  }

  private static String blocking(final String document, final String from, final String to)
      throws Exception {
    try (ExecutorService executor = Executors.newSingleThreadExecutor();
        InputStream converted =
            new DefaultXmlVersionTransformer(executor)
                .xmlConverter(
                    new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)),
                    conversion(from, to))) {
      return new String(converted.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
