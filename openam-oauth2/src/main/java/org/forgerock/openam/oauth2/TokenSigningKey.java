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

package org.forgerock.openam.oauth2;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;

import org.forgerock.json.JsonValue;
import org.forgerock.json.jose.jws.JwsAlgorithm;
import org.forgerock.json.jose.jws.JwsAlgorithmType;
import org.forgerock.json.jose.jws.SigningManager;
import org.forgerock.json.jose.jws.SupportedEllipticCurve;
import org.forgerock.json.jose.jws.handlers.SigningHandler;
import org.forgerock.oauth2.core.OAuth2ProviderSettings;
import org.forgerock.oauth2.core.exceptions.ServerException;
import org.forgerock.util.encode.Base64;
import org.forgerock.util.encode.Base64url;

/** Resolves the signing key once so the JWS header and signature use the same key during rotation. */
final class TokenSigningKey {
    private final OAuth2ProviderSettings provider;
    private final JwsAlgorithmType type;
    private final KeyPair keyPair;

    TokenSigningKey(OAuth2ProviderSettings provider, JwsAlgorithm algorithm) throws ServerException {
        this.provider = provider;
        this.type = algorithm.getAlgorithmType();
        if (type == JwsAlgorithmType.RSA || type == JwsAlgorithmType.ECDSA) {
            keyPair = provider.getSigningKeyPair(algorithm);
            if (keyPair == null || keyPair.getPrivate() == null) {
                throw new ServerException("No signing key configured for " + algorithm);
            }
        } else {
            keyPair = null;
        }
    }

    KeyPair getKeyPair() {
        return keyPair;
    }

    SigningHandler newStatelessSigningHandler() throws ServerException {
        SigningManager manager = new SigningManager();
        try {
            switch (type) {
                case HMAC:
                    return manager.newHmacSigningHandler(Base64.decode(provider.getTokenHmacSharedSecret()));
                case RSA:
                    return manager.newRsaSigningHandler(keyPair.getPrivate());
                case ECDSA:
                    return manager.newEcdsaSigningHandler((ECPrivateKey) keyPair.getPrivate());
                default:
                    throw new ServerException("Unsupported Token signing algorithm");
            }
        } catch (IllegalArgumentException e) {
            throw new ServerException("Invalid Token signing algorithm");
        }
    }

    String getKeyId() throws ServerException {
        if (keyPair == null || keyPair.getPublic() == null) {
            return null;
        }
        JsonValue jwks = provider.getJWKSet();
        if (jwks == null || !jwks.get(OAuth2Constants.JWTTokenParams.KEYS).isList()) {
            return null;
        }
        for (JsonValue jwk : jwks.get(OAuth2Constants.JWTTokenParams.KEYS)) {
            String use = jwk.get("use").asString();
            String kid = jwk.get(OAuth2Constants.JWTTokenParams.KEY_ID).asString();
            if (kid != null && (use == null || "sig".equals(use)) && matches(jwk, keyPair.getPublic())) {
                return kid;
            }
        }
        return null;
    }

    // The provider publishes its shared RSA key as RS256 even when signing with RS384 or RS512.
    private static boolean matches(JsonValue jwk, PublicKey key) {
        String type = jwk.get("kty").asString();
        if (key instanceof RSAPublicKey && "RSA".equals(type)) {
            RSAPublicKey rsa = (RSAPublicKey) key;
            return matchesInteger(jwk, "n", rsa.getModulus()) && matchesInteger(jwk, "e", rsa.getPublicExponent());
        }
        if (key instanceof ECPublicKey && "EC".equals(type)) {
            ECPublicKey ec = (ECPublicKey) key;
            return SupportedEllipticCurve.forKey(ec).getStandardName().equals(jwk.get("crv").asString())
                    && matchesInteger(jwk, "x", ec.getW().getAffineX())
                    && matchesInteger(jwk, "y", ec.getW().getAffineY());
        }
        return false;
    }

    // Compare unsigned values so leading zero bytes in the provider's JWK encoding are immaterial.
    private static boolean matchesInteger(JsonValue jwk, String name, BigInteger value) {
        String encoded = jwk.get(name).asString();
        return encoded != null && value.equals(new BigInteger(1, Base64url.decode(encoded)));
    }
}
