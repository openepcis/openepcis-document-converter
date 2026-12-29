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

import io.openepcis.converter.exception.FormatConverterException;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.groups.GeneratorEmitter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.function.Supplier;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads an XML document step by step: the next part is parsed only when downstream asks for it, so a
 * large document never sits in memory as a whole.
 *
 * <p>An {@code InputStream} or {@code byte[]} source is parsed while it is read. Any other publisher is
 * collected first, because StAX would have to block a thread until the next bytes arrive.
 */
public final class XmlStepReader<T> {

  /** Returns the next result, or null at the end of the document. */
  @FunctionalInterface
  public interface Step<T> {
    T next(XMLStreamReader reader) throws Exception;
  }

  private final InputStream input;
  private final XMLInputFactory factory;
  private final Step<T> step;
  private final String failureMessage;
  private XMLStreamReader reader;

  private XmlStepReader(InputStream input, XMLInputFactory factory, Step<T> step, String failureMessage) {
    this.input = input;
    this.factory = factory;
    this.step = step;
    this.failureMessage = failureMessage;
  }

  /**
   * Reads the document of the source with a new {@code Step} for every subscription.
   *
   * @param failureMessage message of the {@code FormatConverterException} when a step or the parser fails
   */
  public static <T> Multi<T> read(ReactiveConversionSource source,
                                  XMLInputFactory factory,
                                  Supplier<Step<T>> steps,
                                  String failureMessage) {
    if (source.blockingInput() != null) {
      return read(source.blockingInput(), factory, steps, failureMessage);
    }
    return source.toMulti()
        .collect().in(ByteArrayOutputStream::new, XmlStepReader::append)
        .onItem().transformToMulti(xml ->
            read(() -> new ByteArrayInputStream(xml.toByteArray()), factory, steps, failureMessage));
  }

  private static <T> Multi<T> read(Supplier<InputStream> input,
                                   XMLInputFactory factory,
                                   Supplier<Step<T>> steps,
                                   String failureMessage) {
    // The input is closed on completion, failure and cancellation
    return Multi.createFrom().resource(
            () -> new XmlStepReader<>(input.get(), factory, steps.get(), failureMessage),
            document -> Multi.createFrom().<XmlStepReader<T>, T>generator(() -> document, XmlStepReader::emitNext))
        .withFinalizer((XmlStepReader<T> document) -> document.closeInput());
  }

  private XmlStepReader<T> emitNext(GeneratorEmitter<? super T> emitter) {
    try {
      if (reader == null) {
        reader = factory.createXMLStreamReader(input);
        reader.next();
      }
      final T result = step.next(reader);
      if (result != null) {
        emitter.emit(result);
      } else {
        closeReader();
        emitter.complete();
      }
    } catch (Exception e) {
      closeReader();
      emitter.fail(new FormatConverterException(failureMessage, e));
    }
    return this;
  }

  private void closeReader() {
    if (reader != null) {
      try {
        reader.close();
      } catch (XMLStreamException ignored) {
        // Best effort cleanup
      }
    }
  }

  private void closeInput() {
    try {
      input.close();
    } catch (IOException ignored) {
      // Best effort cleanup
    }
  }

  private static void append(ByteArrayOutputStream collected, ByteBuffer buffer) {
    final byte[] bytes = new byte[buffer.remaining()];
    buffer.get(bytes);
    collected.writeBytes(bytes);
  }
}
