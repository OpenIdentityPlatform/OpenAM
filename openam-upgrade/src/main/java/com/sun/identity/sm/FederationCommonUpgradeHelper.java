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

import java.util.ArrayList;
import java.util.List;
import javax.xml.crypto.dsig.SignatureMethod;

import com.sun.identity.shared.xml.XMLUtils;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Adds missing ECDSA signing choices to the federation schema while retaining the configured algorithm. */
public class FederationCommonUpgradeHelper extends AbstractUpgradeHelper {

    public FederationCommonUpgradeHelper() {
        attributes.add("SignatureAlgorithm");
    }

    @Override
    public AttributeSchemaImpl upgradeAttribute(AttributeSchemaImpl oldAttr, AttributeSchemaImpl newAttr) {
        List<String> missing = new ArrayList<>(List.of(SignatureMethod.ECDSA_SHA256, SignatureMethod.ECDSA_SHA384,
                SignatureMethod.ECDSA_SHA512));
        missing.removeAll(oldAttr.getChoiceValuesSet());
        if (missing.isEmpty()) {
            return null;
        }
        Node schema = oldAttr.getAttributeSchemaNode().cloneNode(true);
        Node choices = XMLUtils.getChildNode(schema, SMSUtils.ATTRIBUTE_CHOICE_VALUES_ELEMENT);
        if (choices == null) {
            return null;
        }
        for (String algorithm : missing) {
            Element choice = schema.getOwnerDocument().createElement(SMSUtils.ATTRIBUTE_CHOICE_VALUE_ELEMENT);
            choice.setAttribute(SMSUtils.I18N_KEY, newAttr.getChoiceValueI18NKey(algorithm));
            choice.setTextContent(algorithm);
            choices.appendChild(choice);
        }
        return new AttributeSchemaImpl(schema);
    }
}
