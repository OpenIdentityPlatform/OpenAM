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
package com.sun.identity.sm;

import com.sun.identity.shared.xml.XMLUtils;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static javax.xml.crypto.dsig.SignatureMethod.ECDSA_SHA256;
import static javax.xml.crypto.dsig.SignatureMethod.ECDSA_SHA384;
import static javax.xml.crypto.dsig.SignatureMethod.ECDSA_SHA512;
import static org.assertj.core.api.Assertions.assertThat;

public class FederationCommonUpgradeHelperTest {

    @DataProvider
    public Object[][] existingEcdsaChoices() {
        return new Object[][]{
                {"", "sha256Label"},
                {choice(ECDSA_SHA256, "customSha256Label"), "customSha256Label"}
        };
    }

    @Test(dataProvider = "existingEcdsaChoices")
    public void addsMissingEcdsaChoicesAndPreservesLocalSettings(String existingEcdsa, String expectedSha256Label) {
        String local = "urn:local:algorithm";
        AttributeSchemaImpl existing = signatureAlgorithm(local, choice(local, "localLabel") + existingEcdsa);
        AttributeSchemaImpl bundled = signatureAlgorithm(ECDSA_SHA256, choice(ECDSA_SHA256, "sha256Label")
                + choice(ECDSA_SHA384, "sha384Label") + choice(ECDSA_SHA512, "sha512Label"));
        FederationCommonUpgradeHelper helper = new FederationCommonUpgradeHelper();

        AttributeSchemaImpl upgraded = helper.upgradeAttribute(existing, bundled);
        assertThat(upgraded.getChoiceValues()).containsExactly(local, ECDSA_SHA256, ECDSA_SHA384, ECDSA_SHA512);
        assertThat(upgraded.getChoiceValueI18NKey(local)).isEqualTo("localLabel");
        assertThat(upgraded.getChoiceValueI18NKey(ECDSA_SHA256)).isEqualTo(expectedSha256Label);
        assertThat(upgraded.getChoiceValueI18NKey(ECDSA_SHA384)).isEqualTo("sha384Label");
        assertThat(upgraded.getChoiceValueI18NKey(ECDSA_SHA512)).isEqualTo("sha512Label");
        assertThat(upgraded.getDefaultValues()).containsExactly(local);
        assertThat(helper.upgradeAttribute(upgraded, bundled)).isNull();
    }

    private static String choice(String algorithm, String label) {
        return "<ChoiceValue i18nKey='" + label + "'>" + algorithm + "</ChoiceValue>";
    }

    private static AttributeSchemaImpl signatureAlgorithm(String defaultAlgorithm, String choices) {
        String xml = "<AttributeSchema name='SignatureAlgorithm' type='single_choice' syntax='string'>"
                + "<ChoiceValues>" + choices + "</ChoiceValues>"
                + "<DefaultValues><Value>" + defaultAlgorithm + "</Value></DefaultValues></AttributeSchema>";
        return new AttributeSchemaImpl(XMLUtils.toDOMDocument(xml, null).getDocumentElement());
    }
}
