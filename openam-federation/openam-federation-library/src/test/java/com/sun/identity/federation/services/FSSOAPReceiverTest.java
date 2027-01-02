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
 * Copyright 2027 3A Systems, LLC.
 */

package com.sun.identity.federation.services;

import static com.sun.identity.federation.common.IFSConstants.IDP;
import static com.sun.identity.federation.common.IFSConstants.SP;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertTrue;

import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.UUID;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.xml.soap.SOAPMessage;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Element;

import com.sun.identity.federation.common.FSUtils;
import com.sun.identity.federation.common.FederationStaticsLock;
import com.sun.identity.federation.common.MetaManagerFailureFixture;
import com.sun.identity.federation.key.KeyUtil;
import com.sun.identity.federation.meta.IDFFMetaManager;
import com.sun.identity.federation.services.util.FSServiceUtils;
import com.sun.identity.liberty.ws.common.jaxb.xmlsig.KeyInfoType;
import com.sun.identity.liberty.ws.common.jaxb.xmlsig.X509DataElement;
import com.sun.identity.liberty.ws.meta.jaxb.IDPDescriptorType;
import com.sun.identity.liberty.ws.meta.jaxb.KeyDescriptorType;
import com.sun.identity.liberty.ws.meta.jaxb.ObjectFactory;
import com.sun.identity.liberty.ws.meta.jaxb.SPDescriptorType;

public class FSSOAPReceiverTest {

    private IDFFMetaManager originalManager;
    private long originalFailedAt;

    @BeforeMethod
    public void setUp() throws Exception {
        FederationStaticsLock.acquire();
        originalManager = FSUtils.metaInstance;
        originalFailedAt = MetaManagerFailureFixture.failedAt();
        // FSServiceUtils captures the current manager on first use. Initialise it before the swap.
        assertTrue(FSServiceUtils.isSignatureVerificationRequired());
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() throws Exception {
        try {
            FSUtils.metaInstance = originalManager;
            MetaManagerFailureFixture.setFailedAt(originalFailedAt);
        } finally {
            FederationStaticsLock.release();
        }
    }

    @DataProvider
    public Object[][] terminationRoles() {
        return new Object[][] {
            { IDP, SP, false }, { IDP, SP, true },
            { SP, IDP, false }, { SP, IDP, true }
        };
    }

    @Test(dataProvider = "terminationRoles")
    public void terminationUsesRemoteSigningCertificate(String hostedRole, String remoteRole,
            boolean cacheOtherRoleFirst) throws Exception {
        KeyStore keys = KeyStore.getInstance("JKS");
        try (InputStream in = getClass().getResourceAsStream("/keystore.jks")) {
            keys.load(in, "testcase".toCharArray());
        }
        X509Certificate idpCert = (X509Certificate) keys.getCertificate("defaultkey");
        X509Certificate spCert = (X509Certificate) keys.getCertificate("privatekey");
        assertNotEquals(idpCert, spCert);

        ObjectFactory metadata = new ObjectFactory();
        IDPDescriptorType idp = metadata.createIDPDescriptorType();
        SPDescriptorType sp = metadata.createSPDescriptorType();
        idp.getKeyDescriptor().add(signingKey(metadata, idpCert));
        sp.getKeyDescriptor().add(signingKey(metadata, spCert));

        // Both roles share an entity ID, but each case starts with its own empty cache entries.
        String partner = "urn:uuid:" + UUID.randomUUID();
        IDFFMetaManager manager = mock(IDFFMetaManager.class);
        when(manager.getProviderRoleByMetaAlias("/local")).thenReturn(hostedRole);
        when(manager.getEntityIDByMetaAlias("/local")).thenReturn("local");
        when(manager.getIDPDescriptor("/", "local")).thenReturn(metadata.createIDPDescriptorType());
        when(manager.getSPDescriptor("/", "local")).thenReturn(metadata.createSPDescriptorType());
        when(manager.getIDPDescriptor("/", partner)).thenReturn(idp);
        when(manager.getSPDescriptor("/", partner)).thenReturn(sp);

        boolean fromIdp = IDP.equals(remoteRole);
        if (cacheOtherRoleFirst) {
            if (fromIdp) {
                assertEquals(KeyUtil.getVerificationCert(sp, partner, false), spCert);
            } else {
                assertEquals(KeyUtil.getVerificationCert(idp, partner, true), idpCert);
            }
        }

        FSUtils.metaInstance = manager;
        X509Certificate selected = receiveTermination(partner);

        assertEquals(selected, fromIdp ? idpCert : spCert, "Certificate passed to verification");
        // On a cache miss the right certificate can still have been stored under the wrong role.
        assertEquals(KeyUtil.getVerificationCert(idp, partner, true), idpCert, "Subsequent IdP lookup");
        assertEquals(KeyUtil.getVerificationCert(sp, partner, false), spCert, "Subsequent SP lookup");
    }

    private static X509Certificate receiveTermination(String partner) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/SOAPReceiver/metaAlias/local");
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getOutputStream()).thenReturn(mock(ServletOutputStream.class));
        RecordingReceiver receiver = new RecordingReceiver();
        receiver.init(mock(ServletConfig.class));
        SOAPMessage message = FSSOAPService.getInstance().bind(
                "<FederationTerminationNotification xmlns=\"urn:liberty:iff:2003-08\""
                + " MajorVersion=\"1\" MinorVersion=\"2\" IssueInstant=\"2027-01-01T00:00:00Z\">"
                + "<ProviderID>" + partner + "</ProviderID></FederationTerminationNotification>");

        receiver.onMessage(request, response, message);
        return receiver.certificate;
    }

    private static KeyDescriptorType signingKey(ObjectFactory metadata, X509Certificate certificate)
            throws Exception {
        com.sun.identity.liberty.ws.common.jaxb.xmlsig.ObjectFactory xml =
                new com.sun.identity.liberty.ws.common.jaxb.xmlsig.ObjectFactory();
        X509DataElement data = xml.createX509DataElement();
        data.getX509IssuerSerialOrX509SKIOrX509SubjectName().add(
                xml.createX509DataTypeX509Certificate(certificate.getEncoded()));
        KeyInfoType info = xml.createKeyInfoType();
        info.getContent().add(data);
        KeyDescriptorType key = metadata.createKeyDescriptorType();
        key.setUse("signing");
        key.setKeyInfo(info);
        return key;
    }

    private static final class RecordingReceiver extends FSSOAPReceiver {
        private X509Certificate certificate;

        @Override
        protected boolean verifyRequestSignature(Element element, SOAPMessage message, X509Certificate cert) {
            certificate = cert;
            return false; // Stop before the termination is processed.
        }
    }
}
