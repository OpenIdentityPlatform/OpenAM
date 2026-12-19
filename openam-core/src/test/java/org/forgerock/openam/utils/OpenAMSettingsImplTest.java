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

package org.forgerock.openam.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.forgerock.openam.oauth2.OAuth2Constants.OAuth2ProviderService.TOKEN_SIGNING_ECDSA_KEYSTORE_ALIAS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.LinkedHashSet;

import org.forgerock.json.jose.jws.JwsAlgorithm;
import org.testng.annotations.Test;

public class OpenAMSettingsImplTest {

    @Test
    public void shouldUseTheAliasConfiguredForTheRequestedEcdsaAlgorithm() throws Exception {
        OpenAMSettingsImpl settings = spy(new OpenAMSettingsImpl("OAuth2Provider", "1.0"));
        doReturn(new LinkedHashSet<>(Arrays.asList("ES256|first", "es384|second")))
                .when(settings).getSetting("/", TOKEN_SIGNING_ECDSA_KEYSTORE_ALIAS);
        KeyPair first = new KeyPair(mock(PublicKey.class), mock(PrivateKey.class));
        KeyPair second = new KeyPair(mock(PublicKey.class), mock(PrivateKey.class));
        doReturn(first).when(settings).getServerKeyPair("/", "first");
        doReturn(second).when(settings).getServerKeyPair("/", "second");

        assertThat(settings.getSigningKeyPair("/", JwsAlgorithm.ES384)).isSameAs(second);
        assertThat(settings.getSigningKeyPair("/", JwsAlgorithm.ES512).getPrivate()).isNull();
    }
}
