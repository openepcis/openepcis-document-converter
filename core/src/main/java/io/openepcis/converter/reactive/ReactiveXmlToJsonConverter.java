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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.openepcis.constants.EPCIS;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.converter.util.JsonVersionUtil;
import io.openepcis.model.epcis.EPCISEvent;
import io.openepcis.model.epcis.modifier.CustomExtensionAdapter;
import io.openepcis.model.epcis.util.ConversionNamespaceContext;
import io.openepcis.model.epcis.util.NamespaceContextUnmarshallerListener;
import io.openepcis.model.epcis.util.EPCISNamespacePrefixMapper;
import io.smallrye.mutiny.Multi;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import org.eclipse.persistence.jaxb.JAXBContextProperties;

/**
 * Reactive XML to JSON-LD converter.
 *
 * <p><strong>Important Threading Note:</strong> StAX XML parsing is inherently blocking.
 * When using in Quarkus or other async runtimes, configure a blocking executor via
 * {@link ReactiveVersionTransformer.Builder#blockingExecutor(java.util.concurrent.Executor)}
 * to avoid EventLoop starvation.
 *
 * <p><strong>Memory Usage:</strong> An {@code InputStream} or {@code byte[]} source is converted event
 * by event, each one when downstream asks for it. Any other publisher is collected before parsing.
 *
 * <p><strong>Architecture:</strong>
 * <pre>
 * ReactiveConversionSource (XML input)
 *         |
 *         v
 * StAX XMLStreamReader (blocking)
 *         |
 *         v
 * JAXB Unmarshalling (XML -&gt; EPCISEvent)
 *         |
 *         v
 * Jackson Serialization (EPCISEvent -&gt; JSON bytes)
 *         |
 *         v
 * Multi&lt;byte[]&gt; (JSON output)
 * </pre>
 *
 * <p><strong>Thread safety:</strong> Instances are NOT thread-safe. Create one instance
 * per conversion operation.
 */
public class ReactiveXmlToJsonConverter {

  private static final XMLInputFactory XML_INPUT_FACTORY = XMLInputFactory.newInstance();
  private static final int DEFAULT_BUFFER_SIZE = 8192;

  private final JAXBContext jaxbContext;
  private final ObjectMapper objectMapper;
  private final Optional<BiFunction<Object, List<Object>, Object>> eventMapper;
  private final EPCISVersion toVersion;

  static {
    // Configure XMLInputFactory for security
    XML_INPUT_FACTORY.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    XML_INPUT_FACTORY.setProperty(XMLInputFactory.SUPPORT_DTD, false);
  }

  /**
   * Creates a new converter with default JAXB context.
   *
   * @throws JAXBException if JAXB context creation fails
   */
  public ReactiveXmlToJsonConverter() throws JAXBException {
    this(createDefaultJAXBContext(), Optional.empty());
  }

  /**
   * Creates a new converter with specified JAXB context.
   *
   * @param jaxbContext the JAXB context for unmarshalling
   */
  public ReactiveXmlToJsonConverter(JAXBContext jaxbContext) {
    this(jaxbContext, Optional.empty());
  }

  /**
   * Creates a new converter with specified JAXB context and event mapper.
   *
   * @param jaxbContext the JAXB context for unmarshalling
   * @param eventMapper optional function to transform events after unmarshalling
   */
  public ReactiveXmlToJsonConverter(
      JAXBContext jaxbContext,
      Optional<BiFunction<Object, List<Object>, Object>> eventMapper) {
    this(jaxbContext, eventMapper, EPCISVersion.VERSION_2_0_0);
  }

  /**
   * Creates a new converter that writes documents of the given EPCIS version.
   *
   * @param jaxbContext the JAXB context for unmarshalling
   * @param eventMapper optional function to transform events
   * @param toVersion EPCIS version of the created document, 2.0 or newer
   */
  public ReactiveXmlToJsonConverter(
      JAXBContext jaxbContext,
      Optional<BiFunction<Object, List<Object>, Object>> eventMapper,
      EPCISVersion toVersion) {
    this.toVersion = toVersion;
    this.jaxbContext = Objects.requireNonNull(jaxbContext, "JAXBContext cannot be null");
    this.eventMapper = eventMapper;
    this.objectMapper = new ObjectMapper()
        .registerModule(new JavaTimeModule())
        .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
        .configure(SerializationFeature.INDENT_OUTPUT, true)
        .setSerializationInclusion(JsonInclude.Include.NON_NULL)
        .setSerializationInclusion(JsonInclude.Include.NON_EMPTY);
  }

  private static JAXBContext createDefaultJAXBContext() throws JAXBException {
    return JAXBContext.newInstance(
        "io.openepcis.model.epcis",
        Thread.currentThread().getContextClassLoader(),
        new HashMap<>() {{
          put(JAXBContextProperties.NAMESPACE_PREFIX_MAPPER, new EPCISNamespacePrefixMapper());
        }});
  }

  /**
   * Converts XML input to JSON-LD byte stream.
   *
   * @param source the reactive XML input source
   * @return Multi emitting JSON byte chunks
   */
  public Multi<byte[]> convert(Flow.Publisher<ByteBuffer> source) {
    return convert(ReactiveConversionSource.fromPublisher(source));
  }

  /**
   * Converts XML input to JSON-LD byte stream.
   *
   * @param source the conversion source
   * @return Multi emitting JSON byte chunks
   */
  public Multi<byte[]> convert(ReactiveConversionSource source) {
    // Create conversion-scoped namespace context - captured by lambdas below
    // This replaces the ThreadLocal singleton to avoid thread-switching issues
    final ConversionNamespaceContext nsContext = new ConversionNamespaceContext();

    return XmlStepReader.read(source, XML_INPUT_FACTORY,
        () -> new JsonDocumentStep(nsContext), "XML to JSON conversion failed");
  }

  /**
   * Converts XML input to EPCISEvent stream.
   *
   * <p>This provides event-level backpressure - each event is only parsed and
   * converted when downstream requests it.
   *
   * @param source the reactive XML input source
   * @return Multi emitting EPCISEvent objects
   */
  public Multi<EPCISEvent> convertToEvents(Flow.Publisher<ByteBuffer> source) {
    return convertToEvents(ReactiveConversionSource.fromPublisher(source));
  }

  /**
   * Converts XML input to EPCISEvent stream.
   *
   * @param source the conversion source
   * @return Multi emitting EPCISEvent objects
   */
  public Multi<EPCISEvent> convertToEvents(ReactiveConversionSource source) {
    // Create conversion-scoped namespace context - captured by lambdas below
    final ConversionNamespaceContext nsContext = new ConversionNamespaceContext();

    return XmlStepReader.read(source, XML_INPUT_FACTORY,
        () -> new EventStep(nsContext), "XML event parsing failed");
  }

  /**
   * Creates a new converter with event mapper applied.
   *
   * @param mapper function to transform events
   * @return new converter instance with mapper
   */
  public ReactiveXmlToJsonConverter mapWith(BiFunction<Object, List<Object>, Object> mapper) {
    return new ReactiveXmlToJsonConverter(this.jaxbContext, Optional.ofNullable(mapper), this.toVersion);
  }

  // ==================== Internal Methods ====================

  private Unmarshaller newUnmarshaller(ConversionNamespaceContext nsContext) {
    try {
      Unmarshaller unmarshaller = jaxbContext.createUnmarshaller();
      // Inject namespace context into CustomExtensionAdapter for ILMD inline namespace discovery
      unmarshaller.setAdapter(CustomExtensionAdapter.class, new CustomExtensionAdapter(nsContext));
      unmarshaller.setListener(new NamespaceContextUnmarshallerListener(nsContext));
      return unmarshaller;
    } catch (JAXBException e) {
      throw new FormatConverterException("Failed to create the unmarshaller", e);
    }
  }

  /** Returns the JSON document in parts: header, one event at a time, footer. */
  private final class JsonDocumentStep implements XmlStepReader.Step<byte[]> {
    private final ConversionNamespaceContext nsContext;
    private final Unmarshaller unmarshaller;
    private final Map<String, String> contextAttributes = new HashMap<>();
    private final AtomicInteger sequenceInEventList = new AtomicInteger(0);
    private boolean headerEmitted;
    private boolean footerEmitted;

    // State for query document tracking
    private boolean documentTypeDetected;
    private boolean isEPCISDocument = true;
    private String subscriptionID;
    private String queryName;

    private JsonDocumentStep(ConversionNamespaceContext nsContext) {
      this.nsContext = nsContext;
      this.unmarshaller = newUnmarshaller(nsContext);
    }

    @Override
    public byte[] next(XMLStreamReader reader) throws Exception {
      while (!footerEmitted && reader.hasNext()) {
        if (reader.isStartElement()) {
          String name = reader.getLocalName();

          // Detect document root (both EPCISDocument and EPCISQueryDocument contain "Document")
          if (name.toLowerCase().contains(EPCIS.DOCUMENT.toLowerCase())) {
            // Only detect document type at the root element (first match);
            // SBDH child elements like StandardBusinessDocumentHeader also contain "Document"
            if (!documentTypeDetected) {
              documentTypeDetected = true;
              isEPCISDocument = name.equalsIgnoreCase(EPCIS.EPCIS_DOCUMENT);
            }
            prepareNamespaces(reader, nsContext);
            prepareContextAttributes(contextAttributes, reader);

            // For EPCISDocument: emit header immediately, the next call goes on from this element
            if (isEPCISDocument && !headerEmitted) {
              headerEmitted = true;
              return buildJsonHeader(contextAttributes, nsContext, true, null, null);
            }
          }

          // For EPCISQueryDocument: extract subscriptionID and queryName before resultsBody
          if (!isEPCISDocument) {
            if (name.equalsIgnoreCase(EPCIS.SUBSCRIPTION_ID)) {
              subscriptionID = reader.getElementText();
              continue; // getElementText() advances reader
            } else if (name.equalsIgnoreCase(EPCIS.QUERY_NAME)) {
              queryName = reader.getElementText();
              continue;
            } else if ((name.equalsIgnoreCase(EPCIS.RESULTS_BODY)
                       || name.equalsIgnoreCase(EPCIS.RESULTS_BODY_IN_CAMEL_CASE)) && !headerEmitted) {
              // Emit header at resultsBody — after subscriptionID/queryName are captured
              headerEmitted = true;
              return buildJsonHeader(contextAttributes, nsContext, false, subscriptionID, queryName);
            }
          }

          // Check for event types
          if (EPCIS.EPCIS_EVENT_TYPES.contains(name)) {
            // Capture event-level namespaces before unmarshalling (O(1) - no blocking)
            prepareEventNamespaces(reader, nsContext);
            Object event = unmarshallEvent(reader, unmarshaller, nsContext);

            if (event != null) {
              // Track if this is the first event (sequence starts at 0, increments in applyEventMapper)
              boolean isFirstEvent = sequenceInEventList.get() == 0;

              // Apply mapper if configured
              event = applyEventMapper(sequenceInEventList, event, nsContext);

              // Convert to JSON (with event-level @context if namespaces were discovered)
              return serializeEvent(event, isFirstEvent, nsContext);
            }
            continue;
          }
        } else if (reader.isEndElement() && isDocumentElement(reader.getLocalName())) {
          footerEmitted = true;
          return buildJsonFooter(isEPCISDocument);
        }

        reader.next();
      }
      return null;
    }
  }

  /** Returns the events of the document one at a time. */
  private final class EventStep implements XmlStepReader.Step<EPCISEvent> {
    private final ConversionNamespaceContext nsContext;
    private final Unmarshaller unmarshaller;
    private final AtomicInteger sequenceInEventList = new AtomicInteger(0);

    private EventStep(ConversionNamespaceContext nsContext) {
      this.nsContext = nsContext;
      this.unmarshaller = newUnmarshaller(nsContext);
    }

    @Override
    public EPCISEvent next(XMLStreamReader reader) throws Exception {
      while (reader.hasNext()) {
        if (reader.isStartElement()) {
          String name = reader.getLocalName();

          if (name.toLowerCase().contains(EPCIS.DOCUMENT.toLowerCase())) {
            prepareNamespaces(reader, nsContext);
          }

          if (EPCIS.EPCIS_EVENT_TYPES.contains(name)) {
            // Capture event-level namespaces before unmarshalling (O(1) - no blocking)
            prepareEventNamespaces(reader, nsContext);
            Object event = unmarshallEvent(reader, unmarshaller, nsContext);

            if (event != null
                && applyEventMapper(sequenceInEventList, event, nsContext) instanceof EPCISEvent mapped) {
              return mapped;
            }
            continue;
          }
        } else if (reader.isEndElement() && isDocumentElement(reader.getLocalName())) {
          return null;
        }

        reader.next();
      }
      return null;
    }
  }

  private static boolean isDocumentElement(String name) {
    return name.equalsIgnoreCase(EPCIS.EPCIS_DOCUMENT) || name.equalsIgnoreCase(EPCIS.EPCIS_QUERY_DOCUMENT);
  }

  private Object unmarshallEvent(XMLStreamReader reader, Unmarshaller unmarshaller,
                                  ConversionNamespaceContext nsContext) {
    try {
      // Set ThreadLocal context for EPCISEvent.afterUnmarshal() to discover extension namespaces
      // This is safe because unmarshal is synchronous/blocking
      ConversionNamespaceContext.setUnmarshalContext(nsContext);
      try {
        return unmarshaller.unmarshal(reader);
      } finally {
        ConversionNamespaceContext.clearUnmarshalContext();
      }
    } catch (JAXBException e) {
      throw new FormatConverterException("Failed to unmarshal event", e);
    }
  }

  private Object applyEventMapper(AtomicInteger sequence, Object event, ConversionNamespaceContext nsContext) {
    if (event instanceof EPCISEvent epcisEvent) {
      epcisEvent.getOpenEPCISExtension().setSequenceInEPCISDoc(sequence.incrementAndGet());
    }

    // Use getNamespacesForXml() which returns prefix -> URI format directly
    // This preserves ALL prefixes, even when multiple prefixes map to the same URI
    // (e.g., ns0, ns3, ns4 all mapping to http://example.com/cbvmda/)
    Map<String, String> prefixToUri = nsContext.getNamespacesForXml();
    return eventMapper
        .map(mapper -> mapper.apply(event, List.of(prefixToUri)))
        .orElse(event);
  }

  /**
   * Captures document-level namespaces from XMLStreamReader.
   * Called when document root element is encountered.
   * These namespaces go into the document-level @context.
   */
  private void prepareNamespaces(XMLStreamReader reader, ConversionNamespaceContext nsContext) {
    int nsCount = reader.getNamespaceCount();
    for (int i = 0; i < nsCount; i++) {
      String prefix = reader.getNamespacePrefix(i);
      String uri = reader.getNamespaceURI(i);
      if (prefix != null && !prefix.isEmpty() && uri != null
              && !isStandardNamespace(prefix, uri)) {
        nsContext.populateDocumentNamespaces(uri, prefix);
      }
    }
  }

  /**
   * Captures event-level namespaces from XMLStreamReader.
   * Called before unmarshalling each event element.
   * These namespaces go into the event-level @context and are reset after each event.
   * This is O(1) access to already-parsed namespace data - no blocking.
   */
  private void prepareEventNamespaces(XMLStreamReader reader, ConversionNamespaceContext nsContext) {
    int nsCount = reader.getNamespaceCount();
    for (int i = 0; i < nsCount; i++) {
      String prefix = reader.getNamespacePrefix(i);
      String uri = reader.getNamespaceURI(i);
      // Only capture non-standard namespaces as event-level
      if (prefix != null && !prefix.isEmpty() && uri != null && !isStandardNamespace(prefix, uri)) {
        nsContext.populateEventNamespaces(uri, prefix);
      }
    }
  }

  private void prepareContextAttributes(Map<String, String> attributes, XMLStreamReader reader) {
    int attrCount = reader.getAttributeCount();
    for (int i = 0; i < attrCount; i++) {
      String name = reader.getAttributeLocalName(i);
      String value = reader.getAttributeValue(i);
      if (name != null && value != null) {
        attributes.put(name, value);
      }
    }
  }

  private byte[] buildJsonHeader(Map<String, String> contextAttributes,
                                  ConversionNamespaceContext nsContext,
                                  boolean isEPCISDocument,
                                  String subscriptionID,
                                  String queryName) throws IOException {
    ByteArrayOutputStream baos = new ByteArrayOutputStream(DEFAULT_BUFFER_SIZE);
    JsonGenerator generator = objectMapper.getFactory().createGenerator(baos);

    generator.writeStartObject();
    generator.writeArrayFieldStart(EPCIS.CONTEXT); // Write @context array

    // Add custom namespaces from context (getAllNamespaces returns URI->prefix)
    // But for JSON-LD @context, we need prefix->URI format
    Map<String, String> namespaces = nsContext.getNamespacesForXml(); // This returns prefix->URI
    // Filter to only custom namespaces first, then write object only if non-empty
    Map<String, String> customNamespaces = namespaces.entrySet().stream()
        .filter(e -> !isStandardNamespace(e.getKey(), e.getValue()))
        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

    if (!customNamespaces.isEmpty()) {
      for (Map.Entry<String, String> ns : customNamespaces.entrySet()) {
        generator.writeStartObject();
        generator.writeStringField(ns.getKey(), ns.getValue());
        generator.writeEndObject();
      }
    }

    // GS1 context URL of the target version last
    generator.writeString(toVersion.getJSONContext());
    generator.writeEndArray();

    // Write type (conditional on document type)
    generator.writeStringField(EPCIS.TYPE, isEPCISDocument ? EPCIS.EPCIS_DOCUMENT : EPCIS.EPCIS_QUERY_DOCUMENT);

    // Write schemaVersion of the target (documents carry major.minor only) whatever the XML said
    generator.writeStringField(EPCIS.SCHEMA_VERSION, toVersion.getDocumentVersion());

    // Write creationDate or createdAt (EPCISQueryDocument may use createdAt)
    if (contextAttributes.containsKey(EPCIS.CREATION_DATE)) {
      generator.writeStringField(EPCIS.CREATION_DATE, contextAttributes.get(EPCIS.CREATION_DATE));
    } else if (contextAttributes.containsKey("createdAt")) {
      generator.writeStringField("createdAt", contextAttributes.get("createdAt"));
    }

    // Start epcisBody
    generator.writeObjectFieldStart(EPCIS.EPCIS_BODY_IN_CAMEL_CASE);

    // For EPCISQueryDocument: add queryResults → resultsBody wrapper
    if (!isEPCISDocument) {
      generator.writeObjectFieldStart(EPCIS.QUERY_RESULTS_IN_CAMEL_CASE);
      if (subscriptionID != null && !subscriptionID.isBlank()) {
        generator.writeStringField(EPCIS.SUBSCRIPTION_ID, subscriptionID);
      }
      if (queryName != null && !queryName.isBlank()) {
        generator.writeStringField(EPCIS.QUERY_NAME, queryName);
      }
      generator.writeObjectFieldStart(EPCIS.RESULTS_BODY_IN_CAMEL_CASE);
    }

    // Start eventList
    generator.writeArrayFieldStart(EPCIS.EVENT_LIST_IN_CAMEL_CASE);

    generator.flush();
    return baos.toByteArray();
  }

  private byte[] serializeEvent(Object event, boolean isFirstEvent,
                                 ConversionNamespaceContext nsContext) throws IOException {
    ByteArrayOutputStream baos = new ByteArrayOutputStream(DEFAULT_BUFFER_SIZE);

    // Write comma separator for events after the first
    if (!isFirstEvent) {
      baos.write(',');
    }
    baos.write('\n');

    // Create ObjectWriter with namespace context attribute
    // This allows CustomContextSerializer to access the namespaces via SerializerProvider.getAttribute()
    ObjectWriter writer = objectMapper.writer();
    if (nsContext != null) {
      writer = writer.withAttribute(ConversionNamespaceContext.ATTR_KEY, nsContext);

      // write to contextInfo which is @XmlTransient so namespaces are added to event level context for JSON, XML skipped
      final Map<String, String> eventNamespaces = nsContext.getEventOnlyNamespacesForContext();
      if(!eventNamespaces.isEmpty() && event instanceof EPCISEvent epcisEvent){
        // Switch the @context property on by adding elements
        epcisEvent.setContextInfo(List.of(eventNamespaces));
      }
    }

    // EPCIS 2.1 JSON uses the plain names for masterDataAvailableFor
    if (JsonVersionUtil.usesPlainNames(toVersion) && event instanceof EPCISEvent epcisEvent
        && epcisEvent.getUserExtensions() != null) {
      final Object masterData = epcisEvent.getUserExtensions().remove(EPCIS.MASTER_DATA_AVAILABLE_FOR_WITH_PREFIX);
      if (masterData != null) {
        epcisEvent.setUserExtensions(EPCIS.MASTER_DATA_AVAILABLE_FOR,
            objectMapper.treeToValue(JsonVersionUtil.changeMasterData(objectMapper.valueToTree(masterData), true), Object.class));
      }
    }

    // Serialize event - CustomContextSerializer will generate proper @context
    writer.writeValue(baos, event);

    // Reset event namespaces after serialization
    if (nsContext != null) {
      nsContext.resetEventNamespaces();
    }

    return baos.toByteArray();
  }

  private byte[] buildJsonFooter(boolean isEPCISDocument) {
    if (isEPCISDocument) {
      // Close: eventList, epcisBody, root
      return "\n]\n}\n}".getBytes(StandardCharsets.UTF_8);
    } else {
      // Close: eventList, resultsBody, queryResults, epcisBody, root
      return "\n]\n}\n}\n}\n}".getBytes(StandardCharsets.UTF_8);
    }
  }

  private boolean isStandardNamespace(final String prefix, final String uri) {
    return EPCIS.EPCIS_DEFAULT_NAMESPACES.containsKey(prefix)
            || EPCIS.PROTECTED_NAMESPACE_URIS.contains(uri)
            || EPCIS.XSI.equals(prefix)
            || "xmlns".equals(prefix);
  }
}
