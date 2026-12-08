/*
 * The contents of this file are subject to the terms of the Common Development and
 * Distribution License (the License). You may not use this file except in compliance with the
 * License.
 *
 * You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
 * specific language governing permission and limitations under the License.
 *
 * When distributing Covered Software, include this CDDL Header Notice in each file and include
 * the License file at legal/CDDLv1.0.txt. If applicable, add the following below the CDDL
 * Header, with the fields enclosed by brackets [] replaced by your own identifying
 * information: "Portions copyright [year] [name of copyright owner]".
 *
 * Copyright 2026 3A Systems, LLC.
 */
package com.sun.identity.shared.jaxrpc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SOAPRPCServletTest {
    public interface Probe {
        void ping();
    }

    public static class ProbeTarget implements Probe {
        @Override
        public void ping() {
        }
    }

    public static class RetryTarget extends ProbeTarget {
        private static int attempts;

        public RetryTarget() {
            if (attempts++ == 0) {
                throw new IllegalStateException("First construction failed");
            }
        }
    }

    @Test
    public void postPreservesSoapFaultBody() throws Exception {
        Exchange exchange = new Exchange("POST", "/Probe", null, "missing");
        exchange.service(servlet(route("Probe", ProbeTarget.class)));
        exchange.assertResponse(500, "text/xml; charset=utf-8", SOAPRPCFaultWriter.clientFault(
                SOAPRPCResponseWriter.envelopeFor(Probe.class),
                "unrecognized operation: {http://isp.com/wsdl}missing"));
    }

    @DataProvider
    public Object[][] supportedContentTypes() {
        return new Object[][] {
            {"text/xml"},
            {"text/xml; charset=\"utf-8\""},
            {"TEXT/XML ; charset=utf-8"}
        };
    }

    @Test(dataProvider = "supportedContentTypes")
    public void postAcceptsSoap11ContentType(String contentType) throws Exception {
        Exchange exchange = new Exchange("POST", "/Probe", null, "ping");
        when(exchange.request.getContentType()).thenReturn(contentType);
        exchange.service(servlet(route("Probe", ProbeTarget.class)));
        exchange.assertResponse(200, "text/xml; charset=utf-8",
                SOAPRPCResponseWriter.voidResult(SOAPRPCResponseWriter.envelopeFor(Probe.class), "ping"));
    }

    @DataProvider
    public Object[][] unsupportedContentTypes() {
        return new Object[][] {{null}, {""}, {"application/soap+xml"}, {"text/xml-extra"}};
    }

    @Test(dataProvider = "unsupportedContentTypes")
    public void postRejectsUnsupportedContentTypeBeforeDispatch(String contentType) throws Exception {
        RetryTarget.attempts = 0;
        Exchange exchange = new Exchange("POST", "/Probe", null, "ping");
        when(exchange.request.getContentType()).thenReturn(contentType);
        exchange.service(servlet(route("Probe", RetryTarget.class)));

        verify(exchange.response).setStatus(415);
        verify(exchange.request, never()).getInputStream();
        assertThat(RetryTarget.attempts).isZero();
        assertThat(exchange.body.toByteArray()).isEmpty();
    }

    @Test
    public void getShowsStatusWithoutConstructingTargets() throws Exception {
        RetryTarget.attempts = 0;
        SOAPRPCServlet servlet = servlet(route("Probe", RetryTarget.class) + "\n"
                + route("Other", ProbeTarget.class));
        for (String path : Arrays.asList("/Probe", null, "/")) {
            Exchange exchange = new Exchange("GET", path, null, "ping");
            exchange.service(servlet);
            String status = "/Probe".equals(path) ? "Probe: ACTIVE" : "Probe: ACTIVE<br>Other: ACTIVE";
            exchange.assertResponse(200, "text/html; charset=utf-8",
                    ("<html><body>" + status + "</body></html>").getBytes(UTF_8));
            verify(exchange.request, never()).getInputStream();
        }
        assertThat(RetryTarget.attempts).isZero();
    }

    @DataProvider
    public Object[][] missingRoutes() {
        return new Object[][] {
            {"POST", null, null},
            {"POST", "/Unknown", null},
            {"POST", "/Probe/extra", null},
            {"GET", "/Unknown", null},
            {"GET", "/Probe/extra", null},
            {"GET", "/Probe", "WSDL"},
            {"GET", "/Probe", "wSdL"},
            {"GET", "/", "WSDL"}
        };
    }

    @Test(dataProvider = "missingRoutes")
    public void rejectsUnknownRoutesAndWsdl(String method, String path, String query) throws Exception {
        RetryTarget.attempts = 0;
        Exchange exchange = new Exchange(method, path, query, "ping");
        exchange.service(servlet(route("Probe", RetryTarget.class)));
        verify(exchange.response).sendError(404);
        verify(exchange.response, never()).getOutputStream();
        verify(exchange.request, never()).getInputStream();
        assertThat(RetryTarget.attempts).isZero();
    }

    @Test
    public void invalidEndpointConfigurationFailsInitialization() {
        String valid = route("Probe", ProbeTarget.class);
        for (String spec : Arrays.asList(null, " ", "Probe " + Probe.class.getName(),
                valid + " " + valid, route("Probe", String.class),
                "Probe " + Probe.class.getName() + " no.such.Implementation")) {
            assertThatThrownBy(() -> servlet(spec)).as("endpoints=%s", spec)
                    .isInstanceOf(ServletException.class).hasMessageContaining("endpoints");
        }
    }

    @Test
    public void retriesFailedConstructionAndCachesSuccessfulDispatcher() throws Exception {
        RetryTarget.attempts = 0;
        SOAPRPCServlet servlet = servlet(route("Probe", RetryTarget.class) + "\n"
                + route("Other", ProbeTarget.class));
        String envelope = SOAPRPCResponseWriter.envelopeFor(Probe.class);
        Exchange other = new Exchange("POST", "/Other", null, "ping");
        other.service(servlet);
        other.assertResponse(200, "text/xml; charset=utf-8",
                SOAPRPCResponseWriter.voidResult(envelope, "ping"));
        assertThat(RetryTarget.attempts).isZero();
        Exchange failed = new Exchange("POST", "/Probe", null, "ping");
        failed.service(servlet);
        failed.assertResponse(500, "text/xml; charset=utf-8", SOAPRPCFaultWriter.serverFault(envelope));
        verify(failed.request, never()).getInputStream();
        for (int i = 0; i < 2; i++) {
            Exchange exchange = new Exchange("POST", "/Probe", null, "ping");
            exchange.service(servlet);
            exchange.assertResponse(200, "text/xml; charset=utf-8",
                    SOAPRPCResponseWriter.voidResult(envelope, "ping"));
        }
        assertThat(RetryTarget.attempts).isEqualTo(2);
    }

    private static String route(String name, Class<?> implementation) {
        return name + " " + Probe.class.getName() + " " + implementation.getName();
    }

    private static SOAPRPCServlet servlet(String endpoints) throws ServletException {
        ServletConfig config = mock(ServletConfig.class);
        when(config.getServletName()).thenReturn("soap-rpc");
        when(config.getInitParameter("endpoints")).thenReturn(endpoints);
        SOAPRPCServlet servlet = new SOAPRPCServlet();
        servlet.init(config);
        return servlet;
    }

    private static final class Exchange {
        private final HttpServletRequest request = mock(HttpServletRequest.class);
        private final HttpServletResponse response = mock(HttpServletResponse.class);
        private final ByteArrayOutputStream body = new ByteArrayOutputStream();

        private Exchange(String method, String path, String query, String operation) throws Exception {
            when(request.getMethod()).thenReturn(method);
            when(request.getPathInfo()).thenReturn(path);
            when(request.getQueryString()).thenReturn(query);
            when(request.getContentType()).thenReturn("text/xml; charset=\"utf-8\"");
            String xml = new SOAPClient(new String[0]).encodeMessage(operation, (Object[]) null);
            ByteArrayInputStream input = new ByteArrayInputStream(xml.getBytes(UTF_8));
            when(request.getInputStream()).thenReturn(new ServletInputStream() {
                @Override public int read() { return input.read(); }
                @Override public boolean isFinished() { return input.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
            });
            when(response.getOutputStream()).thenReturn(new ServletOutputStream() {
                @Override public void write(int value) { body.write(value); }
                @Override public boolean isReady() { return true; }
                @Override public void setWriteListener(WriteListener listener) { throw new UnsupportedOperationException(); }
            });
        }

        private void service(SOAPRPCServlet servlet) throws Exception {
            servlet.service((ServletRequest) request, response);
        }

        private void assertResponse(int status, String type, byte[] expected) throws Exception {
            verify(response).setStatus(status);
            verify(response).setContentType(type);
            verify(response, never()).sendError(anyInt());
            assertThat(body.toByteArray()).containsExactly(expected);
        }
    }
}
