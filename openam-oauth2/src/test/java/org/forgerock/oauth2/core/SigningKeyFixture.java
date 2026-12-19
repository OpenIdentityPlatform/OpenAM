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

package org.forgerock.oauth2.core;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Map;

import org.forgerock.json.jose.jwk.KeyUse;

/** A signing key in the provider's published JWK format, with a predictable ID for header assertions. */
public final class SigningKeyFixture {
    public final KeyPair pair;
    public final Map<String, Object> jwk;

    private SigningKeyFixture(KeyPair pair, Map<String, Object> jwk, String kid) {
        this.pair = pair;
        this.jwk = jwk;
        jwk.put("kid", kid);
    }

    public static SigningKeyFixture rsa(String kid) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        return new SigningKeyFixture(pair, RealmOAuth2ProviderSettings.createRSAJWK(
                kid, (RSAPublicKey) pair.getPublic(), KeyUse.SIG, "RS256"), kid);
    }

    public static SigningKeyFixture ec(String kid) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair pair = generator.generateKeyPair();
        return new SigningKeyFixture(pair, RealmOAuth2ProviderSettings.createECJWK(
                kid, (ECPublicKey) pair.getPublic(), KeyUse.SIG), kid);
    }
}
