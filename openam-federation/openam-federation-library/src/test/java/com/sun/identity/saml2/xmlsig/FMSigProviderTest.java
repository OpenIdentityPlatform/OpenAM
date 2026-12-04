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
package com.sun.identity.saml2.xmlsig;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import javax.security.auth.x500.X500Principal;

import com.sun.identity.saml2.common.SAML2Exception;
import org.apache.xml.security.signature.XMLSignature;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import org.w3c.dom.Element;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.assertTrue;

public class FMSigProviderTest {

    private static final String ASSERTION = "<Assertion xmlns='urn:oasis:names:tc:SAML:2.0:assertion' ID='sample'/>";

    @Test
    public void selectsTheSignatureMethodForEachKey() throws Exception {
        FMSigProvider provider = new FMSigProvider();
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair rsaKeys = rsa.generateKeyPair();
        assertSignature(provider, rsaKeys, XMLSignature.ALGO_ID_SIGNATURE_RSA_SHA1);
        assertSignature(provider, ecKeys(), XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256);
        KeyPairGenerator dsa = KeyPairGenerator.getInstance("DSA");
        dsa.initialize(1024);
        assertSignature(provider, dsa.generateKeyPair(), XMLSignature.ALGO_ID_SIGNATURE_DSA);
        assertSignature(provider, rsaKeys, XMLSignature.ALGO_ID_SIGNATURE_RSA_SHA1);
    }

    @Test
    public void signsWithEcWhenTheCertificateWasIssuedByAnRsaCa() throws Exception {
        KeyPair keys = ecKeys();
        KeyPair issuer = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                new X500Principal("CN=Issuer"), BigInteger.ONE, Date.from(now), Date.from(now.plusSeconds(3600)),
                new X500Principal("CN=IdP"), keys.getPublic());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuer.getPrivate())));

        Element signed = new FMSigProvider().sign(ASSERTION, "sample", keys.getPrivate(), cert);
        XMLSignature signature = new XMLSignature(signed, "");
        assertEquals(signature.getSignedInfo().getSignatureMethodURI(), XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256);
        assertEquals(signature.getKeyInfo().getX509Certificate(), cert);
        assertTrue(signature.checkSignatureValue(cert));
    }

    @DataProvider
    public Object[][] optionalEcSignatureMethods() {
        return new Object[][]{
                {XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA384},
                {XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA512}
        };
    }

    @Test(dataProvider = "optionalEcSignatureMethods")
    public void usesTheConfiguredMethodWithAnEcKey(String algorithm) throws Exception {
        assertSignature(new FMSigProvider(algorithm), ecKeys(), algorithm);
    }

    @Test
    public void reportsIncompatibleConfiguredMethodAndKey() throws Exception {
        FMSigProvider provider = new FMSigProvider(XMLSignature.ALGO_ID_SIGNATURE_RSA_SHA256);
        KeyPair keys = ecKeys();
        SAML2Exception error = expectThrows(SAML2Exception.class,
                () -> provider.sign(ASSERTION, "sample", keys.getPrivate(), null));
        assertTrue(error.getMessage().contains(XMLSignature.ALGO_ID_SIGNATURE_RSA_SHA256));
        assertTrue(error.getMessage().contains("EC"));
        assertNotNull(error.getCause());
    }

    private static KeyPair ecKeys() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        return ec.generateKeyPair();
    }

    private static void assertSignature(FMSigProvider provider, KeyPair keys, String expectedMethod) throws Exception {
        Element signed = provider.sign(ASSERTION, "sample", keys.getPrivate(), null);
        XMLSignature signature = new XMLSignature(signed, "");
        assertEquals(signature.getSignedInfo().getSignatureMethodURI(), expectedMethod);
        assertTrue(signature.checkSignatureValue(keys.getPublic()));
    }
}
