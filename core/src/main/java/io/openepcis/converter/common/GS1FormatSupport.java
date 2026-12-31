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
package io.openepcis.converter.common;

import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.model.epcis.EPCISEvent;
import io.openepcis.model.epcis.constants.CommonConstants;
import io.openepcis.model.epcis.format.CBVFormat;
import io.openepcis.model.epcis.format.EPCFormat;
import io.openepcis.model.epcis.format.FormatPreference;
import io.openepcis.model.epcis.format.convert.EventFormatConverter;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;

public class GS1FormatSupport {
  public interface RequestHeaderFacade {
    String getHeader(String name);
  }

  public static final RequestHeaderFacade createRequestFacade(
      final Function<String, String> function) {
    return new RequestHeaderFacade() {
      @Override
      public String getHeader(String name) {
        return function.apply(name);
      }
    };
  }

  public static final FormatPreference getFormatPreference(
      RequestHeaderFacade requestHeaderFacade) {
    Optional<String> epcFormat =
        Optional.ofNullable(requestHeaderFacade.getHeader(CommonConstants.GS1_EPC_FORMAT));
    Optional<String> cbvFormat =
        Optional.ofNullable(requestHeaderFacade.getHeader(CommonConstants.GS1_CBV_XML_FORMAT));
    return FormatPreference.getInstance(epcFormat, cbvFormat);
  }

  /**
   * Creates an event mapper based on the format preference.
   *
   * <p>Returns null if no explicit format preference is specified (both are No_Preference
   * or Never_Translates), allowing the converter to use its version-based default format:
   * <ul>
   *   <li>XML/JSON 2.0 target: Digital Link / Web URI</li>
   *   <li>XML 1.2 target: URN</li>
   * </ul>
   *
   * @param formatPreference the format preference from request headers
   * @return a mapper function, or null if no explicit preference was specified
   */
  public static final BiFunction<Object, List<Object>, Object> createMapper(final FormatPreference formatPreference) {
    // Check if user explicitly specified a format preference
    boolean hasExplicitEpcFormat = formatPreference.getEpcFormat() != EPCFormat.No_Preference
        && formatPreference.getEpcFormat() != EPCFormat.Never_Translates;
    boolean hasExplicitCbvFormat = formatPreference.getCbvFormat() != CBVFormat.No_Preference
        && formatPreference.getCbvFormat() != CBVFormat.Never_Translates;

    // If no explicit preference, return null to let the converter use version-based default
    if (!hasExplicitEpcFormat && !hasExplicitCbvFormat) {
      return null;
    }

    // User explicitly specified a format, create the transformation mapper
    return (o, context) -> {
      if (o instanceof EPCISEvent event) {
        return EventFormatConverter.translate(event, formatPreference, context);
      }
      return o;
    };
  }

  public static boolean isValidMediaType(MediaType mediaType) {
    String type = mediaType.getType();
    String subtype = mediaType.getSubtype();

    return (MediaType.APPLICATION_XML_TYPE.getType().equals(type)
            && MediaType.APPLICATION_XML_TYPE.getSubtype().equals(subtype))
        || (MediaType.APPLICATION_JSON_TYPE.getType().equals(type)
            && MediaType.APPLICATION_JSON_TYPE.getSubtype().equals(subtype))
        || ("application".equals(type) && "ld+json".equals(subtype));
  }

  /**
   * The EPCIS version of a document version such as 2.1. Only MAJOR.MINOR is allowed, as in the documents.
   *
   * @param documentVersion document version ex: 1.2, 2.0, 2.1
   * @param oldest older versions are not accepted
   */
  public static Optional<EPCISVersion> getEPCISVersion(final String documentVersion, final EPCISVersion oldest) {
    return EPCISVersion.fromString(documentVersion)
        .filter(version -> version.getDocumentVersion().equals(documentVersion))
        .filter(version -> version.compareTo(oldest) >= 0);
  }

  public static EPCISFormat getEPCISFormat(MediaType mediaType) {
    String type = mediaType.getType();
    String subtype = mediaType.getSubtype();

    if (MediaType.APPLICATION_XML_TYPE.getType().equals(type)
        && MediaType.APPLICATION_XML_TYPE.getSubtype().equals(subtype)) {
      return EPCISFormat.XML;
    } else {
      return EPCISFormat.JSON_LD;
    }
  }
}
