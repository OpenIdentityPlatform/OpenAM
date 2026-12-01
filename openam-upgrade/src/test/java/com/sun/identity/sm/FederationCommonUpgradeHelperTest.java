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

import javax.xml.crypto.dsig.SignatureMethod;

import com.sun.identity.shared.xml.XMLUtils;
import org.testng.annotations.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class FederationCommonUpgradeHelperTest {

    @Test
    public void addsEcdsaOnceAndPreservesTheConfiguredDefaultAndLocalChoices() throws Exception {
        AttributeSchemaImpl existing = signatureAlgorithm("urn:local:algorithm", "localLabel");
        AttributeSchemaImpl bundled = signatureAlgorithm(SignatureMethod.ECDSA_SHA256, "ecdsaLabel");
        FederationCommonUpgradeHelper helper = new FederationCommonUpgradeHelper();

        AttributeSchemaImpl upgraded = helper.upgradeAttribute(existing, bundled);
        assertThat(upgraded.getChoiceValues()).containsExactly("urn:local:algorithm", SignatureMethod.ECDSA_SHA256);
        assertThat(upgraded.getChoiceValueI18NKey("urn:local:algorithm")).isEqualTo("localLabel");
        assertThat(upgraded.getChoiceValueI18NKey(SignatureMethod.ECDSA_SHA256)).isEqualTo("ecdsaLabel");
        assertThat(upgraded.getDefaultValues()).containsExactly("urn:local:algorithm");
        assertThat(helper.upgradeAttribute(upgraded, bundled)).isNull();
    }

    private static AttributeSchemaImpl signatureAlgorithm(String algorithm, String label) {
        String xml = "<AttributeSchema name='SignatureAlgorithm' type='single_choice' syntax='string'>"
                + "<ChoiceValues><ChoiceValue i18nKey='" + label + "'>" + algorithm + "</ChoiceValue></ChoiceValues>"
                + "<DefaultValues><Value>" + algorithm + "</Value></DefaultValues></AttributeSchema>";
        return new AttributeSchemaImpl(XMLUtils.toDOMDocument(xml, null).getDocumentElement());
    }
}
