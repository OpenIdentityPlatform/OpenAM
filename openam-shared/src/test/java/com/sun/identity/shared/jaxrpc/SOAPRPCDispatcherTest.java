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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import com.iplanet.sso.SSOException;
import com.sun.identity.shared.jaxrpc.SOAPRPCDispatcher.Response;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.rmi.RemoteException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class SOAPRPCDispatcherTest {

    public interface Ping {
        void checkForLocal();
    }

    public interface Endpoint extends Ping {
        void collect(String first, int count, boolean enabled, Set<String> tags,
                List<String> entries, Map<String, String> options, LinkedList<String> other,
                String[] attributes, String last);

        Map<String, Object> read();

        void unsupportedPrimitive(long count);

        static void staticOperation() {
            throw new AssertionError("Static methods are outside the RPC contract");
        }
    }

    public interface ExtendedEndpoint extends Endpoint {
        void implementationOnly();
    }

    public interface OverloadedEndpoint {
        void call(String value);
        void call(int value);
    }

    public interface FailureEndpoint {
        String fail() throws RemoteException, SSOException, IOException;
    }

    public interface BroadFailureEndpoint {
        String fail() throws Exception;
    }

    @DataProvider
    public Object[][] voidResponses() {
        return new Object[][] {
            {Ping.class, "FSAssertionManagerIF"},
            {Endpoint.class, "SMSObjectIF"}
        };
    }

    @Test(dataProvider = "voidResponses")
    public void writesVoidWithTheConfiguredEnvelope(Class<? extends Ping> endpoint,
            String fixtureEndpoint) throws IOException {
        Ping target = mock(endpoint);
        Response response = invoke(new SOAPRPCDispatcher(endpoint, target), "checkForLocal");
        verify(target).checkForLocal();
        assertFixture(response, "scalar-results/" + fixtureEndpoint + "/checkForLocal__ok");
    }

    @DataProvider
    public Object[][] mandatoryHeaders() {
        return new Object[][] {
            {"<h:metadata env:mustUnderstand=\"1\"/>"},
            {"<h:metadata env:mustUnderstand=\"1\" env:actor=\"http://schemas.xmlsoap.org/soap/actor/next\"/>"},
            {"<h:metadata env:mustUnderstand=\"true\"/>"}
        };
    }

    @Test(dataProvider = "mandatoryHeaders")
    public void rejectsUnsupportedMandatoryHeadersBeforeInvokingTarget(String entry) {
        Ping target = mock(Ping.class);
        Response response = dispatch(new SOAPRPCDispatcher(Ping.class, target), requestWithHeader(entry));

        verifyZeroInteractions(target);
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(body(response)).contains("<faultcode>env:MustUnderstand</faultcode>")
                .doesNotContain("<detail>");
    }

    @DataProvider
    public Object[][] ignorableHeaders() {
        return new Object[][] {
            {""},
            {"<h:metadata/>"},
            {"<h:metadata env:mustUnderstand=\"0\"/>"},
            {"<h:metadata env:mustUnderstand=\"false\"/>"},
            {"<h:metadata env:mustUnderstand=\"1\" env:actor=\"urn:example:other-actor\"/>"},
            {"<h:metadata><h:value env:mustUnderstand=\"1\"/></h:metadata>"},
            {"<h:metadata h:mustUnderstand=\"1\"/>"}
        };
    }

    @Test(dataProvider = "ignorableHeaders")
    public void dispatchesRequestsWithIgnorableHeaders(String entry) {
        Ping target = mock(Ping.class);
        Response response = dispatch(new SOAPRPCDispatcher(Ping.class, target), requestWithHeader(entry));

        assertThat(response.getStatus()).isEqualTo(200);
        verify(target).checkForLocal();
    }

    @Test
    public void bindsSparseArgumentsByPosition() {
        Endpoint target = mock(Endpoint.class);
        String xml = SOAPClient.ENVELOPE
                + "<env:Body><ans1:collect xmlns:ans1=\"http://isp.com/wsdl\">"
                + "<String_9 xsi:type=\"xsd:string\">tail</String_9>"
                + "<String_1 xsi:type=\"xsd:string\">head</String_1>"
                + "</ans1:collect></env:Body></env:Envelope>";
        Response response = dispatch(new SOAPRPCDispatcher(Endpoint.class, target), xml);
        assertThat(response.getStatus()).isEqualTo(200);
        verify(target).collect("head", 0, false, null, null, null, null, null, "tail");
    }

    @Test
    public void passesDecodedCollectionsAndExplicitScalars() {
        Endpoint target = mock(Endpoint.class);
        Response response = invoke(new SOAPRPCDispatcher(Endpoint.class, target), "collect",
                "head", 7, true, Set.of("tag"), List.of("entry"), Map.of("key", "value"),
                List.of("other"), null, "tail");
        assertThat(response.getStatus()).isEqualTo(200);
        verify(target).collect(eq("head"), eq(7), eq(true),
                argThat(value -> value instanceof HashSet && value.equals(Set.of("tag"))),
                argThat(value -> value instanceof LinkedList && value.equals(List.of("entry"))),
                argThat(value -> value instanceof HashMap && value.equals(Map.of("key", "value"))),
                argThat(value -> value instanceof LinkedList && value.equals(List.of("other"))),
                isNull(), eq("tail"));
    }

    @Test
    public void writesNullUsingTheDeclaredReturnType() throws IOException {
        Endpoint target = mock(Endpoint.class);
        when(target.read()).thenReturn(null);
        Response response = invoke(new SOAPRPCDispatcher(Endpoint.class, target), "read");
        assertFixture(response, "collection-results/SMSObjectIF/read__resultNull");
    }

    @DataProvider
    public Object[][] invalidRequests() {
        return new Object[][] {
            {"<broken", "Request cannot be parsed"},
            {requestWithHeader("<h:metadata env:mustUnderstand=\"invalid\"/>"),
                "Illegal value of SOAP mustUnderstand attribute"},
            {request("noSuchMethod"), "unrecognized operation: {http://isp.com/wsdl}noSuchMethod"},
            {request("implementationOnly"), "unrecognized operation: {http://isp.com/wsdl}implementationOnly"},
            {request("toString"), "unrecognized operation: {http://isp.com/wsdl}toString"},
            {request("staticOperation"), "unrecognized operation: {http://isp.com/wsdl}staticOperation"},
            {request("checkForLocal", "extra"), "unexpected argument 1"},
            {request("collect", "head", "7"), "argument 2: expected int"},
            {request("collect", null, null, null, null, null, null, null, "array"),
                "unsupported parameter type [Ljava.lang.String;"},
            {request("unsupportedPrimitive"), "unsupported parameter type long"}
        };
    }

    @Test(dataProvider = "invalidRequests")
    public void returnsClientFaultWithoutInvokingTheTarget(String xml, String diagnostic) {
        ExtendedEndpoint target = mock(ExtendedEndpoint.class);
        Response response = dispatch(new SOAPRPCDispatcher(Endpoint.class, target), xml);
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(body(response)).startsWith(SOAPClient.ENVELOPE)
                .contains("<faultcode>env:Client</faultcode>", "<faultstring>" + diagnostic + "</faultstring>")
                .doesNotContain("<detail>");
        verifyZeroInteractions(target);
    }

    @Test
    public void rejectsInvalidEndpointConfiguration() {
        assertThatThrownBy(() -> new SOAPRPCDispatcher(Object.class, new Object()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SOAPRPCDispatcher(Ping.class, new Object()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SOAPRPCDispatcher(OverloadedEndpoint.class, mock(OverloadedEndpoint.class)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void serializesSubclassAsTheDeclaredException() {
        SSOException failure = new SSOException("declared detail") {
            private static final long serialVersionUID = 1L;
        };
        FailureEndpoint target = () -> { throw failure; };
        Response response = invoke(new SOAPRPCDispatcher(FailureEndpoint.class, target), "fail");
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(body(response))
                .contains("<faultcode>env:Server</faultcode>",
                        "<faultstring>com.iplanet.sso.SSOException</faultstring>",
                        "<detail><ans1:SSOException",
                        "<message xsi:type=\"xsd:string\">declared detail</message>")
                .doesNotContain(failure.getClass().getName());
    }

    @DataProvider
    public Object[][] genericFailures() {
        return new Object[][] {
            {new IllegalStateException("private detail")},
            {new RemoteException("private detail")},
            {new NoClassDefFoundError("private detail")},
            {new IOException("private detail")}
        };
    }

    @Test(dataProvider = "genericFailures")
    public void returnsGenericFaultForUnsupportedFailures(Throwable failure) throws Exception {
        FailureEndpoint target = mock(FailureEndpoint.class);
        when(target.fail()).thenThrow(failure);
        assertGenericFault(invoke(new SOAPRPCDispatcher(FailureEndpoint.class, target), "fail"),
                FailureEndpoint.class);
    }

    @Test
    public void requiresTheFaultTypeToBeDeclaredByTheOperation() {
        BroadFailureEndpoint target = () -> { throw new SSOException("private detail"); };
        assertGenericFault(invoke(new SOAPRPCDispatcher(BroadFailureEndpoint.class, target), "fail"),
                BroadFailureEndpoint.class);
    }

    @Test
    public void returnsGenericFaultWhenResultEncodingFails() {
        Endpoint target = mock(Endpoint.class);
        when(target.read()).thenReturn(Map.of("data", new byte[] {1}));
        assertGenericFault(invoke(new SOAPRPCDispatcher(Endpoint.class, target), "read"), Endpoint.class);
    }

    @Test
    public void returnsGenericFaultWhenDeclaredFaultEncodingFails() {
        FailureEndpoint target = () -> {
            throw new SSOException("private detail") {
                private static final long serialVersionUID = 1L;

                @Override
                public String getL10NMessage() {
                    throw new IllegalStateException("private getter failure");
                }
            };
        };
        assertGenericFault(invoke(new SOAPRPCDispatcher(FailureEndpoint.class, target), "fail"),
                FailureEndpoint.class);
    }

    @Test
    public void propagatesVirtualMachineError() {
        InternalError failure = new InternalError("fatal");
        FailureEndpoint target = () -> { throw failure; };
        SOAPRPCDispatcher dispatcher = new SOAPRPCDispatcher(FailureEndpoint.class, target);
        assertThatThrownBy(() -> invoke(dispatcher, "fail")).isSameAs(failure);
    }

    @Test
    public void sanitizesAndCapsClientLogText() {
        assertThat(SOAPRPCDispatcher.forLog("a\n\r\t\u0085\u2028\u2029b")).isEqualTo("a______b");
        assertThat(SOAPRPCDispatcher.forLog("x".repeat(201))).isEqualTo("x".repeat(200) + "...");
        assertThat(SOAPRPCDispatcher.forLog("x".repeat(199) + "\uD83D\uDE00y"))
                .isEqualTo("x".repeat(199) + "...");
    }

    private static Response invoke(SOAPRPCDispatcher dispatcher, String operation, Object... arguments) {
        return dispatch(dispatcher, request(operation, arguments));
    }

    private static String request(String operation, Object... arguments) {
        return new SOAPClient(new String[0]).encodeMessage(operation, arguments);
    }

    private static String requestWithHeader(String entries) {
        return request("checkForLocal").replace("<env:Header></env:Header>",
                "<env:Header xmlns:h=\"urn:example:header\">" + entries + "</env:Header>");
    }

    private static Response dispatch(SOAPRPCDispatcher dispatcher, String xml) {
        return dispatcher.dispatch(new ByteArrayInputStream(xml.getBytes(UTF_8)));
    }

    private static String body(Response response) {
        return new String(response.getBody(), UTF_8);
    }

    private static void assertFixture(Response response, String fixture) throws IOException {
        assertThat(response.getStatus()).isEqualTo(200);
        try (InputStream input = SOAPRPCDispatcherTest.class.getResourceAsStream(
                "/com/sun/identity/jaxrpc/golden/" + fixture + ".response.xml")) {
            assertThat(input).as(fixture).isNotNull();
            assertThat(response.getBody()).isEqualTo(input.readAllBytes());
        }
    }

    private static void assertGenericFault(Response response, Class<?> endpoint) {
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(body(response)).isEqualTo(SOAPRPCResponseWriter.envelopeFor(endpoint)
                + "<env:Body><env:Fault><faultcode>env:Server</faultcode>"
                + "<faultstring>Internal Server Error</faultstring></env:Fault></env:Body></env:Envelope>");
    }
}
