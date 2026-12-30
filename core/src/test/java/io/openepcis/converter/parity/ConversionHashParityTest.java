package io.openepcis.converter.parity;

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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openepcis.constants.CBVVersion;
import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.Conversion;
import io.openepcis.converter.VersionTransformer;
import io.openepcis.converter.common.GS1FormatSupport;
import io.openepcis.eventhash.EventHashGenerator;
import io.openepcis.model.epcis.format.CBVFormat;
import io.openepcis.model.epcis.format.EPCFormat;
import io.openepcis.model.epcis.format.FormatPreference;
import io.smallrye.mutiny.Multi;
import jakarta.xml.bind.JAXBException;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

// Converting XML to JSON-LD or JSON-LD to XML must keep every Event Hash ID. Irrespective of identifier format.
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ConversionHashParityTest {
    private static final String RESOURCE_INDEX = "openepcis-test-resources.list";
    private static final String ALGORITHM = "sha-256";
    private static final String PREHASH = "prehash";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Capture documents, bare events and query documents, in both formats
    private static final List<String> FOLDERS = List.of(
            "2.0/EPCIS/XML/Capture/Documents/", "2.0/EPCIS/XML/Capture/Events/", "2.0/EPCIS/XML/Query/",
            "2.0/EPCIS/JSON/Capture/Documents/", "2.0/EPCIS/JSON/Capture/Events/", "2.0/EPCIS/JSON/Query/");

    // Identifiers as written, as EPC URN, as GS1 Digital Link: the hash must be the same for all three
    private static final List<EPCFormat> EPC_FORMATS = List.of(EPCFormat.No_Preference, EPCFormat.Always_EPC_URN, EPCFormat.Always_GS1_Digital_Link);
    private static final List<CBVVersion> CBV_VERSIONS = List.of(CBVVersion.VERSION_2_0_0, CBVVersion.VERSION_2_1_0);

    // Known differences by file name and reason; remove a name once its fix is released
    private static final Map<String, Set<String>> KNOWN_ISSUES = Map.of(
            "By design: masterDataAvailableFor is JSON only (CBV 2.1 section 9.4), so XML has no @id or @type", Set.of(
                    "ObjectEvent_with_masterDataAvailableFor_jsonld_keywords.json"));


    private final VersionTransformer transformer;

    ConversionHashParityTest() throws JAXBException {
        this.transformer = new VersionTransformer();
    }

    static Stream<Arguments> documents() throws IOException {
        final List<String> paths = readResourceIndex().stream()
                .filter(path -> FOLDERS.stream().anyMatch(folder -> path.startsWith(folder) && !path.substring(folder.length()).contains("/")))
                .sorted()
                .toList();
        assertFalse(paths.isEmpty(), "no documents found in " + RESOURCE_INDEX);

        return paths.stream().flatMap(path -> EPC_FORMATS.stream()
                .flatMap(format -> CBV_VERSIONS.stream().map(version -> Arguments.of(path, format, version))));
    }

    @ParameterizedTest(name = "[CBV {2}] [{1}] {0}")
    @MethodSource("documents")
    void conversionKeepsEveryEventHash(final String path, final EPCFormat epcFormat, final CBVVersion version) throws IOException {
        final Optional<String> knownIssue = knownIssue(path);
        System.out.println("parity test: " + path + " [" + epcFormat + ", CBV " + version.getVersion() + "]" + knownIssue.map(issue -> " (known issue: " + issue + ")").orElse(""));
        assumeTrue(knownIssue.isEmpty(), () -> "known issue: " + knownIssue.orElseThrow());

        final boolean xml = path.endsWith(".xml");
        final boolean bareEvent = path.contains("/Events/");
        final String document = path + " [" + epcFormat + ", CBV " + version.getVersion() + "]";

        final List<Map<String, String>> original = hash(open(path), xml, bareEvent, version);
        final List<Map<String, String>> converted = hash(convert(open(path), xml, epcFormat), !xml, bareEvent, version);

        assertFalse(original.isEmpty(), document + ": the original produced no events");
        assertEquals(original.size(), converted.size(), document + ": event count changed");

        assertAll(IntStream.range(0, original.size()).mapToObj(i -> () ->
                assertEquals(original.get(i).get(ALGORITHM), converted.get(i).get(ALGORITHM),
                        () -> document + ", event " + (i + 1) + ": hash differs"
                                + difference(original.get(i).get(PREHASH), converted.get(i).get(PREHASH)))));
    }

    static Stream<String> jsonDocuments() throws IOException {
        return readResourceIndex().stream().filter(path -> path.matches("2\\.[01]/EPCIS/JSON/(Capture/Documents|Query)/[^/]+\\.json"));
    }

    // JSON 2.0 to 2.1 and back, or 2.1 to 2.0 and back
    @ParameterizedTest(name = "{0}")
    @MethodSource("jsonDocuments")
    void jsonVersionChangeKeepsEveryEventHash(final String path) throws IOException {
        final boolean from20 = path.startsWith("2.0/");
        final byte[] changed = changeVersion(open(path), from20 ? EPCISVersion.VERSION_2_1_0 : EPCISVersion.VERSION_2_0_0);
        final byte[] back = changeVersion(new ByteArrayInputStream(changed), from20 ? EPCISVersion.VERSION_2_0_0 : EPCISVersion.VERSION_2_1_0);
        final List<Map<String, String>> original = hash(open(path), false, false, CBVVersion.VERSION_2_1_0);

        assertFalse(original.isEmpty(), "the original produced no events");
        assertEquals(original, hash(new ByteArrayInputStream(changed), false, false, CBVVersion.VERSION_2_1_0));
        assertEquals(original, hash(new ByteArrayInputStream(back), false, false, CBVVersion.VERSION_2_1_0));
    }

    private byte[] changeVersion(final InputStream in, final EPCISVersion toVersion) throws IOException {
        try (InputStream result = transformer.convert(in, Conversion.builder()
                .fromMediaType(EPCISFormat.JSON_LD).toMediaType(EPCISFormat.JSON_LD).toVersion(toVersion).build())) {
            return result.readAllBytes();
        }
    }

    // XML goes to JSON-LD and JSON-LD to XML, with the requested identifier format
    private InputStream convert(final InputStream in, final boolean xml, final EPCFormat epcFormat) throws IOException {
        final Conversion conversion = Conversion.builder()
                .fromMediaType(xml ? EPCISFormat.XML : EPCISFormat.JSON_LD)
                .fromVersion(EPCISVersion.VERSION_2_0_0)
                .toMediaType(xml ? EPCISFormat.JSON_LD : EPCISFormat.XML)
                .toVersion(EPCISVersion.VERSION_2_0_0)
                .build();
        final BiFunction<Object, List<Object>, Object> mapper =
                GS1FormatSupport.createMapper(FormatPreference.getInstance(epcFormat, CBVFormat.No_Preference));
        return (mapper == null ? transformer : transformer.mapWith(mapper)).convert(in, conversion);
    }

    private static List<Map<String, String>> hash(final InputStream in, final boolean xml, final boolean bareEvent,
                                                  final CBVVersion version) throws IOException {
        final EventHashGenerator generator = new EventHashGenerator(version);
        generator.prehashJoin("\\n");

        try (in) {
            final Multi<Map<String, String>> hashes = xml ? generator.fromXml(in, PREHASH, ALGORITHM)
                    // fromJson finds events inside a document only, a bare JSON event is hashed as one node
                    : bareEvent ? generator.fromObjectNode((ObjectNode) MAPPER.readTree(in), PREHASH, ALGORITHM)
                    : generator.fromJson(in, PREHASH, ALGORITHM);
            return hashes.collect().asList().await().indefinitely();
        }
    }

    private static Optional<String> knownIssue(final String path) {
        final String fileName = path.substring(path.lastIndexOf('/') + 1);
        return KNOWN_ISSUES.entrySet().stream()
                .filter(issue -> issue.getValue().contains(fileName))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    // Only the pre-hash lines that differ, so a failure names the field that changed
    private static String difference(final String original, final String converted) {
        final List<String> before = original.lines().toList();
        final List<String> after = converted.lines().toList();
        return "\n  lost:  " + before.stream().filter(line -> !after.contains(line)).toList()
                + "\n  added: " + after.stream().filter(line -> !before.contains(line)).toList();
    }

    private static InputStream open(final String path) {
        final InputStream in = ConversionHashParityTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(in, "document missing from the classpath: " + path);
        return in;
    }

    private static List<String> readResourceIndex() throws IOException {
        try (InputStream in = open(RESOURCE_INDEX)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::trim)
                    .map(line -> line.startsWith("/") ? line.substring(1) : line)
                    .filter(line -> !line.isEmpty())
                    .toList();
        }
    }


}
