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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedList;
import java.util.Map;
import java.util.Set;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class SOAPRPCResponseWriterTest {

    private interface ScalarEndpoint {
        void checkForLocal();
    }

    private interface CollectionParameterEndpoint extends ScalarEndpoint {
        void put(Set<String> values);
    }

    private interface MapParameterEndpoint extends ScalarEndpoint {
        void put(Map<String, String> values);
    }

    private interface MapResultEndpoint extends ScalarEndpoint {
        Map<String, String> read();
    }

    private interface CollectionResultEndpoint extends ScalarEndpoint {
        LinkedList<String> list();
    }

    private interface InheritedCollectionResultEndpoint extends CollectionResultEndpoint {
    }

    @DataProvider
    public Object[][] voidResponses() {
        return new Object[][] {
            {ScalarEndpoint.class, "FSAssertionManagerIF/checkForLocal__ok"},
            {CollectionParameterEndpoint.class, "SMSObjectIF/checkForLocal__ok"},
            {MapParameterEndpoint.class, "SMSObjectIF/checkForLocal__ok"},
            {MapResultEndpoint.class, "SMSObjectIF/checkForLocal__ok"},
            {InheritedCollectionResultEndpoint.class, "SMSObjectIF/checkForLocal__ok"}
        };
    }

    @Test(dataProvider = "voidResponses")
    public void voidResponseMatchesRi(Class<?> endpoint, String fixture) throws IOException {
        byte[] actual = SOAPRPCResponseWriter.voidResult(
                SOAPRPCResponseWriter.envelopeFor(endpoint), "checkForLocal");
        assertMatchesRi(fixture, actual);
    }

    @DataProvider
    public Object[][] scalarResponses() {
        return new Object[][] {
            {MapResultEndpoint.class, "getRootSuffix", String.class, "<a&b> \"q\" 'a' / é ✓",
                "SMSObjectIF/getRootSuffix__resultSpecialChars"},
            {MapResultEndpoint.class, "getRootSuffix", String.class, " a\r\n\tb ",
                "SMSObjectIF/getRootSuffix__resultWhitespace"},
            {MapResultEndpoint.class, "getRootSuffix", String.class, "",
                "SMSObjectIF/getRootSuffix__resultEmpty"},
            {MapResultEndpoint.class, "getRootSuffix", String.class, null,
                "SMSObjectIF/getRootSuffix__resultNull"},
            {MapResultEndpoint.class, "getObjectType", int.class, 42,
                "DirectoryManagerIF/getObjectType__ok"},
            {MapResultEndpoint.class, "entryExists", boolean.class, true,
                "SMSObjectIF/entryExists__ok"},
            {MapResultEndpoint.class, "entryExists", boolean.class, false,
                "SMSObjectIF/entryExists__resultFalse"},
            {ScalarEndpoint.class, "getAssertion", String.class, "result",
                "FSAssertionManagerIF/getAssertion__ok"}
        };
    }

    @Test(dataProvider = "scalarResponses")
    public void scalarResponseMatchesRi(Class<?> endpoint, String operation, Class<?> returnType,
            Object value, String fixture) throws IOException, SOAPRPCEncodingException {
        byte[] actual = SOAPRPCResponseWriter.result(
                SOAPRPCResponseWriter.envelopeFor(endpoint), operation, returnType, value);
        assertMatchesRi(fixture, actual);
    }

    @Test
    public void rejectsUnsupportedOrMismatchedResultTypes() {
        String envelope = SOAPRPCResponseWriter.envelopeFor(ScalarEndpoint.class);
        assertThat(catchThrowable(() -> SOAPRPCResponseWriter.result(
                envelope, "getObjectType", long.class, 42L)))
                .isExactlyInstanceOf(SOAPRPCEncodingException.class);
        assertThat(catchThrowable(() -> SOAPRPCResponseWriter.result(
                envelope, "entryExists", boolean.class, null)))
                .isExactlyInstanceOf(SOAPRPCEncodingException.class);
        assertThat(catchThrowable(() -> SOAPRPCResponseWriter.result(
                envelope, "getObjectType", int.class, "sentinel-value")))
                .isExactlyInstanceOf(SOAPRPCEncodingException.class)
                .hasMessageContaining("int")
                .hasMessageContaining("java.lang.String")
                .hasMessageNotContaining("sentinel-value");
    }

    private static void assertMatchesRi(String fixture, byte[] actual) throws IOException {
        String path = "/com/sun/identity/jaxrpc/golden/scalar-results/" + fixture + ".response.xml";
        try (InputStream expected = SOAPRPCResponseWriterTest.class.getResourceAsStream(path)) {
            assertThat(expected).as(path).isNotNull();
            assertThat(actual).as(path).containsExactly(expected.readAllBytes());
        }
    }
}
