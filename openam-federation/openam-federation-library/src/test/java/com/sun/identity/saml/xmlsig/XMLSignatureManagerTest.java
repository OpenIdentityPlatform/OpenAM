/*
 * Copyright 2013 ForgeRock AS
 *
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
 * Portions Copyright 2026-2027 3A Systems, LLC.
 */

package com.sun.identity.saml.xmlsig;

import com.sun.identity.federation.common.IFSConstants;
import com.sun.identity.federation.message.FSLogoutNotification;
import com.sun.identity.federation.services.FSSOAPService;
import com.sun.identity.federation.services.util.FSServiceUtils;
import com.sun.identity.saml.assertion.NameIdentifier;
import com.sun.identity.saml2.common.SAML2Constants;
import com.sun.identity.saml2.common.SAML2Utils;
import com.sun.identity.security.EncodeAction;
import com.sun.identity.shared.encode.URLEncDec;
import com.sun.identity.shared.xml.XMLUtils;
import org.apache.xml.security.signature.XMLSignature;
import org.forgerock.openam.utils.AMKeyProvider;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.security.AccessController;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class XMLSignatureManagerTest {

    private static final String KEY_STORE_FILE = URLEncDec.decode(ClassLoader.getSystemResource("keystore.jks")
            .getFile());
    private static final String KEY_STORE_TYPE = "JKS";
    private static final String KEY_STORE_PASS = "testcase";
    private static final String DEFAULT_PRIVATE_KEY_PASS = "testcase";
    private static final String PRIVATE_KEY_PASS = "keypass";
    private static final String DEFAULT_PRIVATE_KEY_ALIAS = "defaultkey";
    private static final String PRIVATE_KEY_ALIAS = "privatekey";
    private static final String XML_DOCUMENT_TO_SIGN = "documenttosign.xml";
    private static final String SIGNED_XML_DOCUMENT_RESPONSEID = "signeddocument-responseid.xml";
    private static final String SIGNED_XML_DOCUMENT = "signeddocument.xml";

    private static final String ID_ATTRIBUTE_VALUE = "signme";
    private static final String LOGOUT_REQUEST_ID = "logout-request";
    private static final String RESPONSE_ID = "ResponseID";

    private XMLSignatureManager xmlSignatureManager;

    @BeforeClass
    public void setUp() {

        KeyProvider keyProvider =
                new AMKeyProvider(true, KEY_STORE_FILE, KEY_STORE_PASS, KEY_STORE_TYPE, DEFAULT_PRIVATE_KEY_PASS);
        SignatureProvider signatureProvider = new AMSignatureProvider();
        xmlSignatureManager = XMLSignatureManager.getInstance(keyProvider, signatureProvider);
    }

    @DataProvider
    public Object[][] soapLogoutIds() {
        return new Object[][]{
                {IFSConstants.FF_11_PROTOCOL_MINOR_VERSION, IFSConstants.ID, IFSConstants.LOGOUTID},
                {IFSConstants.FF_12_PROTOCOL_MINOR_VERSION, IFSConstants.REQUEST_ID, LOGOUT_REQUEST_ID}
        };
    }

    @Test(dataProvider = "soapLogoutIds")
    public void signsSoapLogoutWithoutCallerRegisteringId(int minorVersion, String idAttribute, String id)
            throws Exception {
        FSLogoutNotification request = new FSLogoutNotification(LOGOUT_REQUEST_ID, "https://example.org/idp",
                new NameIdentifier("user"), null);
        request.setMinorVersion(minorVersion);
        request.setID(IFSConstants.LOGOUTID);
        Document doc = (Document) FSServiceUtils.createSOAPDOM(
                FSSOAPService.getInstance().bind(request.toXMLString(true, true)));

        Element signed = xmlSignatureManager.signXML(doc, DEFAULT_PRIVATE_KEY_ALIAS, null, idAttribute, id,
                false, "//*[local-name()='ProviderID']");

        Assert.assertSame(signed.getParentNode(), doc.getElementsByTagNameNS("*", IFSConstants.LOGOUT_REQUEST).item(0));
        Assert.assertSame(signed.getNextSibling(), doc.getElementsByTagNameNS("*", IFSConstants.PROVIDER_ID).item(0));
        XMLSignature signature = new XMLSignature(signed, "");
        Assert.assertEquals(signature.getSignedInfo().item(0).getURI(), "#" + id);
        Assert.assertTrue(signature.checkSignatureValue(xmlSignatureManager.getKeyProvider()
                .getPublicKey(DEFAULT_PRIVATE_KEY_ALIAS)));
    }

    @DataProvider
    public Object[][] ecSignatureMethods() {
        return new Object[][]{
                {null, XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256},
                {"  ", XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256},
                {XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256, XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256},
                {XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA384, XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA384},
                {XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA512, XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA512}
        };
    }

    @Test(dataProvider = "ecSignatureMethods")
    public void signsWithEcKey(String algorithm, String expectedMethod) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keys = generator.generateKeyPair();
        KeyProvider keyProvider = mock(KeyProvider.class);
        when(keyProvider.getPrivateKey("ec")).thenReturn(keys.getPrivate());
        AMSignatureProvider provider = new AMSignatureProvider();
        provider.initialize(keyProvider);

        Document doc = XMLUtils.toDOMDocument("<Assertion ID='sample'/>", null);
        Element signed = provider.signXML(doc, "ec", algorithm, "ID", "sample", false, null);
        XMLSignature signature = new XMLSignature(signed, "");
        Assert.assertEquals(signature.getSignedInfo().getSignatureMethodURI(), expectedMethod);
        Assert.assertTrue(signature.checkSignatureValue(keys.getPublic()));
    }

    @Test
    public void signXMLWithPrivateKeyUsingPassword() {

        Document documentToSign =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(XML_DOCUMENT_TO_SIGN), SAML2Utils.debug);
        Element signature = null;
        String encodedPrivatePass = AccessController.doPrivileged(new EncodeAction(PRIVATE_KEY_PASS));
        try {
            signature = xmlSignatureManager.signXMLUsingKeyPass(documentToSign, PRIVATE_KEY_ALIAS,
                    encodedPrivatePass, null, SAML2Constants.ID, ID_ATTRIBUTE_VALUE, true, null);
        } catch (XMLSignatureException e) {
            Assert.fail(e.getMessage());
        }

        Assert.assertNotNull(signature);
        NodeList nodes = documentToSign.getElementsByTagName("ds:Signature");
        Assert.assertTrue(nodes.getLength() > 0);
        Assert.assertTrue(signature.isEqualNode(nodes.item(0)));
    }

    @Test
    public void signXMLWithPrivateKeyAndNullPassword() {

        Document documentToSign =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(XML_DOCUMENT_TO_SIGN), SAML2Utils.debug);
        Element signature = null;
        try {
            signature = xmlSignatureManager.signXMLUsingKeyPass(documentToSign, PRIVATE_KEY_ALIAS,
                    null, null, SAML2Constants.ID, ID_ATTRIBUTE_VALUE, true, null);
            Assert.fail("Null private key exception expected.");
        } catch (XMLSignatureException e) {
        }

        Assert.assertNull(signature);
    }

    @Test
    public void signXMLWithPrivateKeyUsingDefaultPassword() {

        Document documentToSign =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(XML_DOCUMENT_TO_SIGN), SAML2Utils.debug);
        Element signature = null;
        try {
            signature = xmlSignatureManager.signXML(documentToSign, PRIVATE_KEY_ALIAS,
                    null, SAML2Constants.ID, ID_ATTRIBUTE_VALUE, true, null);
            Assert.fail("Null private key exception expected.");
        } catch (XMLSignatureException e) {
        }

        Assert.assertNull(signature);
    }

    @Test
    public void signXMLWithDefaultPrivateKeyAndNullPassword() {

        Document documentToSign =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(XML_DOCUMENT_TO_SIGN), SAML2Utils.debug);
        Element signature = null;
        try {
            // Passing null for password should trigger using default keystore password to load private key
            signature = xmlSignatureManager.signXMLUsingKeyPass(documentToSign, DEFAULT_PRIVATE_KEY_ALIAS,
                    null, null, SAML2Constants.ID, ID_ATTRIBUTE_VALUE, true, null);
        } catch (XMLSignatureException e) {
            Assert.fail(e.getMessage());
        }

        Assert.assertNotNull(signature);
        NodeList nodes = documentToSign.getElementsByTagName("ds:Signature");
        Assert.assertTrue(nodes.getLength() > 0);
        Assert.assertTrue(signature.isEqualNode(nodes.item(0)));
    }

    @Test
    public void signXMLWithDefaultPrivateKey() {

        Document documentToSign =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(XML_DOCUMENT_TO_SIGN), SAML2Utils.debug);
        Element signature = null;
        try {
            // Should trigger using default keystore password to load private key
            signature = xmlSignatureManager.signXML(documentToSign, DEFAULT_PRIVATE_KEY_ALIAS,
                    null, SAML2Constants.ID, ID_ATTRIBUTE_VALUE, true, null);
        } catch (XMLSignatureException e) {
            Assert.fail(e.getMessage());
        }

        Assert.assertNotNull(signature);
        NodeList nodes = documentToSign.getElementsByTagName("ds:Signature");
        Assert.assertTrue(nodes.getLength() > 0);
        Assert.assertTrue(signature.isEqualNode(nodes.item(0)));
    }

    @Test
    public void verifyDocumentResponseID() {

        // Test that a signed document can be verified with an ID
        // from the set of "AssertionID", "RequestID", "ResponseID"
        Document signedDocument =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(SIGNED_XML_DOCUMENT_RESPONSEID),
                        SAML2Utils.debug);
        boolean verified = false;
        try {
            verified = xmlSignatureManager.verifyXMLSignature(signedDocument.getDocumentElement(),
                    RESPONSE_ID, DEFAULT_PRIVATE_KEY_ALIAS);
        } catch (XMLSignatureException e) {
            Assert.fail(e.getMessage());
        }
        Assert.assertTrue(verified);
    }

    @Test
    public void verifyDocument() {

        // Test that a signed document can be verified
        Document signedDocument =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(SIGNED_XML_DOCUMENT), SAML2Utils.debug);
        boolean verified = false;
        try {
            verified = xmlSignatureManager.verifyXMLSignature(signedDocument.getDocumentElement(),
                    SAML2Constants.ID, DEFAULT_PRIVATE_KEY_ALIAS);
        } catch (XMLSignatureException e) {
            Assert.fail(e.getMessage());
        }
        Assert.assertTrue(verified);
    }

    @Test
    public void verifyRejectsKeyInfoCertificateOfAnotherSigner() throws Exception {

        // Both certificates are in the keystore, but the caller expects the default key's
        Element signed = signWithPrivateKeyIncludingCertificate();

        Assert.assertFalse(xmlSignatureManager.verifyXMLSignature(signed, SAML2Constants.ID,
                DEFAULT_PRIVATE_KEY_ALIAS));
    }

    @Test
    public void verifyAcceptsKeyInfoCertificateOfTheExpectedSigner() throws Exception {

        Element signed = signWithPrivateKeyIncludingCertificate();

        Assert.assertTrue(xmlSignatureManager.verifyXMLSignature(signed, SAML2Constants.ID, PRIVATE_KEY_ALIAS));
    }

    @Test
    public void verifyRejectsKeyInfoCertificateWhenExpectedAliasIsNotInKeystore() throws Exception {

        // A misconfigured partner alias must not fall back to trusting any keystore certificate
        Element signed = signWithPrivateKeyIncludingCertificate();

        Assert.assertFalse(xmlSignatureManager.verifyXMLSignature(signed, SAML2Constants.ID, "no-such-alias"));
    }

    @Test
    public void verifyWithoutExpectedSignerAcceptsAnyKeystoreCertificate() throws Exception {

        Element signed = signWithPrivateKeyIncludingCertificate();

        Assert.assertTrue(xmlSignatureManager.verifyXMLSignature(signed, SAML2Constants.ID, null));
    }

    private Element signWithPrivateKeyIncludingCertificate() throws XMLSignatureException {
        Document documentToSign =
                XMLUtils.toDOMDocument(ClassLoader.getSystemResourceAsStream(XML_DOCUMENT_TO_SIGN), SAML2Utils.debug);
        String encodedPrivatePass = AccessController.doPrivileged(new EncodeAction(PRIVATE_KEY_PASS));
        xmlSignatureManager.signXMLUsingKeyPass(documentToSign, PRIVATE_KEY_ALIAS, encodedPrivatePass, null,
                SAML2Constants.ID, ID_ATTRIBUTE_VALUE, true, null);
        Assert.assertEquals(documentToSign.getElementsByTagNameNS(
                "http://www.w3.org/2000/09/xmldsig#", "X509Certificate").getLength(), 1);
        return documentToSign.getDocumentElement();
    }
}
