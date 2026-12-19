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

import static java.util.Collections.singleton;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.forgerock.json.JsonValue.json;
import static org.forgerock.json.jose.jws.JwsAlgorithm.ES256;
import static org.forgerock.json.jose.jws.JwsAlgorithm.RS256;
import static org.forgerock.openam.oauth2.OAuth2Constants.OAuth2ProviderService.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.google.common.collect.Lists;
import com.sun.identity.sm.ServiceConfigManager;
import com.sun.identity.sm.ServiceListener;
import org.forgerock.json.JsonValue;
import org.forgerock.json.jose.common.JwtReconstruction;
import org.forgerock.json.jose.jws.SignedJwt;
import org.forgerock.json.jose.jws.SigningManager;
import org.forgerock.openam.core.DNWrapper;
import org.forgerock.openam.sm.ServiceConfigManagerFactory;
import org.forgerock.openam.utils.OpenAMSettings;
import org.mockito.ArgumentCaptor;

/** Delivers a configuration update after the reader takes the RSA entry and before it reads the EC entry. */
public final class JwkSetUpdateFixture {
    private final RealmOAuth2ProviderSettings provider;
    private final ECPublicKey publicKey;
    private final String ecKeyId;

    public JwkSetUpdateFixture(OAuth2ProviderSettings settings) throws Exception {
        OpenAMSettings config = mock(OpenAMSettings.class);
        KeyPair rsa = SigningKeyFixture.rsa("rsa").pair;
        KeyPair ec = SigningKeyFixture.ec("ec").pair;
        publicKey = (ECPublicKey) ec.getPublic();
        given(config.getSigningKeyPair("/", RS256)).willReturn(rsa);
        given(config.getSigningKeyPair("/", ES256)).willReturn(ec);
        given(config.getStringSetting("/", TOKEN_SIGNING_RSA_KEYSTORE_ALIAS)).willReturn("rsa");
        given(config.getSetting("/", TOKEN_SIGNING_ECDSA_KEYSTORE_ALIAS))
                .willReturn(singleton("ES256|ec")).willReturn(singleton("ES256|renamed"));

        ServiceConfigManagerFactory factory = mock(ServiceConfigManagerFactory.class);
        ServiceConfigManager manager = mock(ServiceConfigManager.class);
        ArgumentCaptor<ServiceListener> listener = ArgumentCaptor.forClass(ServiceListener.class);
        given(factory.create(NAME, VERSION)).willReturn(manager);
        given(manager.addListener(listener.capture())).willReturn("listener");
        DNWrapper dn = mock(DNWrapper.class);
        String realmDn = "dc=example,dc=org";
        given(dn.orgNameToDN("/")).willReturn(realmDn);
        provider = new RealmOAuth2ProviderSettings(config, "/", null, factory, dn);

        JsonValue keys = provider.getJWKSet().get("keys");
        assertThat(keys.get(0).get("kty").asString()).isEqualTo("RSA");
        assertThat(keys.get(1).get("kty").asString()).isEqualTo("EC");
        ecKeyId = keys.get(1).get("kid").asString();
        // A lazy view preserves the provider's iterator. Copying the list here would hide the race.
        List<Object> updatingKeys = Lists.transform(keys.asList(), key -> {
            if ("RSA".equals(json(key).get("kty").asString())) {
                CompletableFuture.runAsync(() -> listener.getValue().organizationConfigChanged(
                        NAME, VERSION, realmDn, null, null, ServiceListener.MODIFIED))
                        .orTimeout(5, TimeUnit.SECONDS).join();
            }
            return key;
        });
        given(settings.getSigningKeyPair(ES256)).willReturn(ec);
        given(settings.getJWKSet()).willReturn(json(singletonMap("keys", updatingKeys)));
    }

    public void assertSignedWithEcKey(String encoded) throws Exception {
        SignedJwt jwt = new JwtReconstruction().reconstructJwt(encoded, SignedJwt.class);
        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(ES256);
        assertThat(jwt.getHeader().getKeyId()).isNotNull().isEqualTo(ecKeyId);
        assertThat(jwt.verify(new SigningManager().newEcdsaVerificationHandler(publicKey))).isTrue();
        // The next reader must see the reloaded alias, even though the key pair stayed the same.
        assertThat(provider.getJWKSet().get("keys").get(1).get("kid").asString()).isNotNull().isNotEqualTo(ecKeyId);
    }
}
