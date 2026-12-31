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
package io.openepcis.converter.servlet;

import io.openepcis.constants.EPCISFormat;
import io.openepcis.constants.EPCISVersion;
import io.openepcis.converter.Conversion;
import io.openepcis.converter.VersionTransformer;
import io.openepcis.converter.common.GS1FormatSupport;
import io.openepcis.converter.exception.FormatConverterException;
import io.openepcis.converter.reactive.ReactiveConversionSource;
import io.openepcis.converter.reactive.ReactiveVersionTransformer;
import io.openepcis.model.rest.servlet.ServletSupport;
import jakarta.inject.Inject;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.MediaType;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@WebServlet(name = "DocumentConverterServlet", urlPatterns = "/api/convert/*")
public class DocumentConverterServlet extends HttpServlet {

  private static final Logger LOG = Logger.getLogger(DocumentConverterServlet.class.getName());

  private static final List<String> PRODUCES =
      List.of(
          MediaType.APPLICATION_JSON,
          MediaType.APPLICATION_XML,
          "application/problem+json",
          MediaType.WILDCARD);

  private static final List<String> CONSUMES =
      List.of(MediaType.APPLICATION_JSON, MediaType.APPLICATION_XML, "application/ld+json");

  private static final Pattern TARGET = Pattern.compile("/(json|xml)/([^/]+)");

  @Inject VersionTransformer versionTransformer;

  @Inject ReactiveVersionTransformer reactiveVersionTransformer;

  @Inject ServletSupport servletSupport;

  @Override
  protected void doPost(HttpServletRequest req, HttpServletResponse resp)
      throws ServletException, IOException {
    final Optional<String> accept = servletSupport.accept(PRODUCES, req, resp);
    if (accept.isEmpty()) {
      return;
    }
    final Optional<String> contentType =
        servletSupport.contentType(CONSUMES, accept.get(), req, resp);
    if (contentType.isEmpty()) {
      return;
    }
    final Optional<EPCISFormat> from = EPCISFormat.fromString(contentType.get());
    if (from.isEmpty()) {
      servletSupport.writeException(
          new BadRequestException("unable to detect EPCISFormat"), accept.get(), resp);
      return;
    }
    try {
      // The address after /api/convert is the target: /json/2.1 or /xml/1.2
      final Matcher target = TARGET.matcher(String.valueOf(req.getPathInfo()));
      final boolean toJson = target.matches() && "json".equals(target.group(1));
      final Optional<EPCISVersion> toVersion = target.matches()
          ? GS1FormatSupport.getEPCISVersion(target.group(2), toJson ? EPCISVersion.VERSION_2_0_0 : EPCISVersion.VERSION_1_2_0)
          : Optional.empty();
      if (toVersion.isEmpty()) {
        resp.sendError(HttpServletResponse.SC_NOT_FOUND);
        return;
      }
      if (!servletSupport.accepted(accept, toJson ? "json" : "xml", resp)) {
        return;
      }
      resp.setContentType((toJson ? MediaType.APPLICATION_JSON : MediaType.APPLICATION_XML) + ";charset=UTF-8");
      runVersionTransformer(req, resp, from.get(), toJson ? EPCISFormat.JSON_LD : EPCISFormat.XML, toVersion.get());
    } catch (Exception e) {
      LOG.log(Level.SEVERE, "Conversion failed", e);
      servletSupport.writeException(new BadRequestException(e.getMessage(), e), accept.get(), resp);
    }
  }

  private void runVersionTransformer(
      HttpServletRequest req,
      HttpServletResponse resp,
      final EPCISFormat from,
      final EPCISFormat to,
      final EPCISVersion toVersion)
      throws IOException {
    // Wrap in BufferedInputStream to support mark/reset for version detection
    final BufferedInputStream bufferedInput = new BufferedInputStream(req.getInputStream(), 1024 * 1024);

    final EPCISVersion fromVersion = versionTransformer.versionDetector(bufferedInput);

    // Build conversion with detected fromVersion
    final Conversion conversion = Conversion.builder()
        .fromMediaType(from)
        .fromVersion(fromVersion)
        .toMediaType(to)
        .toVersion(toVersion)
        .build();

    // Use reactive transformer directly (same approach as REST service)
    final ReactiveConversionSource source = ReactiveConversionSource.fromInputStream(bufferedInput);
    reactiveVersionTransformer
        .convert(source, conversion)
        .onItem().invoke(bytes -> {
          try {
            resp.getOutputStream().write(bytes);
          } catch (IOException e) {
            throw new FormatConverterException("Failed to write output", e);
          }
        })
        .collect().last()
        .await().indefinitely();
  }
}
