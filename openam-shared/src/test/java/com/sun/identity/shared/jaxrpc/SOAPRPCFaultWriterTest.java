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

import com.iplanet.sso.SSOException;
import java.rmi.RemoteException;
import java.util.HashSet;
import java.util.Set;
import org.testng.annotations.Test;

public class SOAPRPCFaultWriterTest {
    private static final String ENVELOPE = SOAPClient.ENVELOPE;
    private static final String END = "</env:Body></env:Envelope>";

    @Test
    public void declaredTypesMatchClientAllowlist() {
        Set<String> expected = new HashSet<>(SOAPClient.FAULT_EXCEPTION_CLASSES);
        expected.remove(RemoteException.class.getName());

        assertThat(expected).hasSize(8);
        assertThat(SOAPRPCFaultWriter.declarableClassNames()).isEqualTo(expected);
        assertThat(SOAPRPCFaultWriter.isDeclarable(SSOException.class)).isTrue();
        assertThat(SOAPRPCFaultWriter.isDeclarable(RemoteException.class)).isFalse();
    }

    @Test
    public void serverFaultUsesFixedMessage() {
        assertThat(new String(SOAPRPCFaultWriter.serverFault(ENVELOPE), UTF_8))
                .isEqualTo(ENVELOPE + "<env:Body><env:Fault><faultcode>env:Server</faultcode>"
                        + "<faultstring>Internal Server Error</faultstring></env:Fault>" + END);
    }

    @Test
    public void clientFaultEscapesTextInTheSuppliedEnvelope() {
        String envelope = ENVELOPE.replace(" xmlns:ns1=\"http://java.sun.com/jax-rpc-ri/internal\"", "");
        assertThat(envelope).isNotEqualTo(ENVELOPE);

        assertThat(new String(SOAPRPCFaultWriter.clientFault(envelope, "type <é&>"), UTF_8))
                .isEqualTo(envelope + "<env:Body><env:Fault><faultcode>env:Client</faultcode>"
                        + "<faultstring>type &lt;é&amp;&gt;</faultstring></env:Fault>" + END);
    }

    @Test
    public void declaredFaultUsesRiDetailAndMultireferenceLayout() throws Exception {
        SSOException thrown = new SSOException("amUtilMsgs", "userAlreadyExist", new Object[] {"a1", "a2"});

        assertThat(new String(SOAPRPCFaultWriter.declaredFault(ENVELOPE, SSOException.class, thrown), UTF_8))
                .isEqualTo(ENVELOPE + "<env:Body><env:Fault xsi:type=\"env:Fault\">"
                        + "<faultcode>env:Server</faultcode><faultstring>com.iplanet.sso.SSOException</faultstring>"
                        + "<detail><ans1:SSOException xmlns:ans1=\"http://isp.com/wsdl\" xsi:type=\"ns0:SSOException\">"
                        + "<errorCode xsi:type=\"xsd:string\">userAlreadyExist</errorCode>"
                        + "<messageArgs href=\"#ID1\"/>"
                        + "<resourceBundleName xsi:type=\"xsd:string\">amUtilMsgs</resourceBundleName>"
                        + "<l10NMessage xsi:type=\"xsd:string\">User a1 is already exist and can not be removed.</l10NMessage>"
                        + "<message xsi:type=\"xsd:string\">User a1 is already exist and can not be removed.</message>"
                        + "</ans1:SSOException></detail></env:Fault>"
                        + "<ns0:ArrayOfanyType id=\"ID1\" xsi:type=\"enc:Array\" enc:arrayType=\"xsd:anyType[2]\">"
                        + "<item xsi:type=\"xsd:string\">a1</item><item xsi:type=\"xsd:string\">a2</item>"
                        + "</ns0:ArrayOfanyType>" + END);
    }

    @Test
    public void emptyMessageArgumentsKeepTheirReference() throws Exception {
        SSOException thrown = new SSOException(null, null, new Object[0]);

        assertThat(new String(SOAPRPCFaultWriter.declaredFault(ENVELOPE, SSOException.class, thrown), UTF_8))
                .contains("<messageArgs href=\"#ID1\"/>")
                .endsWith("</env:Fault><ns0:ArrayOfanyType id=\"ID1\" xsi:type=\"enc:Array\""
                        + " enc:arrayType=\"xsd:anyType[0]\"/>" + END);
    }

    @Test
    public void rejectsUnsupportedAndMismatchedDeclaredTypes() {
        assertThatThrownBy(() -> SOAPRPCFaultWriter.declaredFault(
                ENVELOPE, RemoteException.class, new RemoteException()))
                .isInstanceOf(SOAPRPCEncodingException.class);
        assertThatThrownBy(() -> SOAPRPCFaultWriter.declaredFault(
                ENVELOPE, SSOException.class, new Exception()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void preservesGetterFailureCauseAndPropagatesVirtualMachineError() {
        IllegalStateException failure = new IllegalStateException("private getter failure");
        SSOException broken = new SSOException("test") {
            @Override
            public String getL10NMessage() {
                throw failure;
            }
        };
        InternalError fatal = new InternalError("test");
        SSOException fatalGetter = new SSOException("test") {
            @Override
            public String getL10NMessage() {
                throw fatal;
            }
        };

        assertThatThrownBy(() -> SOAPRPCFaultWriter.declaredFault(ENVELOPE, SSOException.class, broken))
                .isInstanceOf(SOAPRPCEncodingException.class)
                .hasCause(failure)
                .hasMessage("Cannot read fault field through com.iplanet.sso.SSOException.getL10NMessage");
        assertThatThrownBy(() -> SOAPRPCFaultWriter.declaredFault(ENVELOPE, SSOException.class, fatalGetter))
                .isSameAs(fatal);
    }

    @Test
    public void propagatesUnsupportedNestedValue() {
        SSOException thrown = new SSOException(null, null, new Object[] {new Object()});

        assertThatThrownBy(() -> SOAPRPCFaultWriter.declaredFault(ENVELOPE, SSOException.class, thrown))
                .isInstanceOf(SOAPRPCEncodingException.class)
                .hasMessageContaining("java.lang.Object");
    }
}
