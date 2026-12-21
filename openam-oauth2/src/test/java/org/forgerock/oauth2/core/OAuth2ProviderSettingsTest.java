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
 * Copyright 2016 ForgeRock AS.
 * Portions Copyright 2026 3A Systems, LLC.
 */

package org.forgerock.oauth2.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Map;

import com.sun.identity.shared.encode.Hash;
import com.sun.identity.sm.ServiceConfigManager;
import org.forgerock.json.JsonValue;
import org.forgerock.json.jose.jwk.KeyUse;
import org.forgerock.json.jose.jws.JwsAlgorithm;
import org.forgerock.json.jose.jws.SupportedEllipticCurve;
import org.forgerock.openam.oauth2.OAuth2Constants.OAuth2ProviderService;
import org.forgerock.openam.sm.ServiceConfigManagerFactory;
import org.forgerock.openam.utils.OpenAMSettings;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class OAuth2ProviderSettingsTest {

    @Test
    public void shouldPublishTheAvailableEcSigningKeyWhenOtherAliasesAreMissing() throws Exception {
        OpenAMSettings settings = mock(OpenAMSettings.class);
        ServiceConfigManagerFactory factory = mock(ServiceConfigManagerFactory.class);
        ServiceConfigManager manager = mock(ServiceConfigManager.class);
        given(manager.addListener(any())).willReturn("listener");
        given(factory.create(OAuth2ProviderService.NAME, OAuth2ProviderService.VERSION)).willReturn(manager);
        given(settings.getSetting("/", OAuth2ProviderService.TOKEN_SIGNING_ECDSA_KEYSTORE_ALIAS))
                .willReturn(new LinkedHashSet<>(Arrays.asList("ES256|missing", "ES384|active")));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(384);
        KeyPair pair = generator.generateKeyPair();
        given(settings.getSigningKeyPair("/", JwsAlgorithm.ES384)).willReturn(pair);

        JsonValue keys = new RealmOAuth2ProviderSettings(settings, "/", null, factory).getJWKSet().get("keys");

        assertThat(keys.asList()).hasSize(1);
        assertThat(keys.get(0).get("alg").asString()).isEqualTo("ES384");
    }

    @Test(dataProvider = "ellipticCurves")
    public void shouldEncodeFixedWidthJWKCoordinates(SupportedEllipticCurve curve, int width, ECPoint point)
            throws Exception {
        // Given
        String alias = "myKeyAlias";
        ECPublicKey key = (ECPublicKey) KeyFactory.getInstance("EC")
                .generatePublic(new ECPublicKeySpec(point, curve.getParameters()));
        BigInteger x = point.getAffineX();
        BigInteger y = point.getAffineY();

        // When
        final Map<String, Object> jwk = RealmOAuth2ProviderSettings.createECJWK(alias, key, KeyUse.SIG);

        // Then
        assertThat(jwk).containsEntry("kty", "EC")
                .containsEntry("kid", Hash.hash(alias + ":" + curve.getStandardName() + ":" + x + ":" + y))
                .containsEntry("use", "sig")
                .containsEntry("alg", curve.getJwsAlgorithm().name())
                .containsEntry("crv", curve.getStandardName());

        byte[] decodedX = Base64.getUrlDecoder().decode((String) jwk.get("x"));
        byte[] decodedY = Base64.getUrlDecoder().decode((String) jwk.get("y"));
        assertThat(decodedX).as("x").hasSize(width);
        assertThat(decodedY).as("y").hasSize(width);
        assertThat(new BigInteger(1, decodedX)).isEqualTo(x);
        assertThat(new BigInteger(1, decodedY)).isEqualTo(y);
    }

    @DataProvider
    public static Object[][] ellipticCurves() {
        return new Object[][] {
                // The P-256 key in RFC 7517 Appendix A.1 has the high bit of y set.
                { SupportedEllipticCurve.P256, 32, point(
                        "MKBCTNIcKUSDii11ySs3526iDZ8AiTo7Tu6KPAqv7D4",
                        "4Etl6SRW2YiLUrN5vfvVHuhp7x8PxltmWWlbbM4IFyM") },
                // The P-384 generator has the high bit of x set.
                { SupportedEllipticCurve.P384, 48, SupportedEllipticCurve.P384.getParameters().getGenerator() },
                // The P-521 key in RFC 7520 Section 3.1 needs a leading zero octet for x.
                { SupportedEllipticCurve.P521, 66, point(
                        "AHKZLLOsCOzz5cY97ewNUajB957y-C-U88c3v13nmGZx6sYl_oJXu9A5RkTKqjqvjyekWF-7ytDyRXYgCF5cj0Kt",
                        "AdymlHvOiLxXkEhayXQnNCvDX4h9htZaCJN34kfmC6pV5OhQHiraVySsUdaQkAgDPrwQrJmbnX9cwlGfP-HqHZR1") }
        };
    }

    private static ECPoint point(String x, String y) {
        Base64.Decoder decoder = Base64.getUrlDecoder();
        return new ECPoint(new BigInteger(1, decoder.decode(x)), new BigInteger(1, decoder.decode(y)));
    }
}
