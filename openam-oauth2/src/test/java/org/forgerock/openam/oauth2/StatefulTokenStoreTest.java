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
 * Copyright 2014-2016 ForgeRock AS.
 * Portions Copyright 2026 3A Systems, LLC.
 */

package org.forgerock.openam.oauth2;

import static java.util.Collections.singleton;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;
import static org.forgerock.json.JsonValue.array;
import static org.forgerock.json.JsonValue.field;
import static org.forgerock.json.JsonValue.json;
import static org.forgerock.json.JsonValue.object;
import static org.forgerock.openam.utils.CollectionUtils.asList;
import static org.forgerock.openam.utils.CollectionUtils.asSet;
import static org.forgerock.openam.utils.Time.currentTimeMillis;
import static org.mockito.BDDMockito.any;
import static org.mockito.BDDMockito.anyInt;
import static org.mockito.BDDMockito.anyString;
import static org.mockito.BDDMockito.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.verify;
import static org.mockito.BDDMockito.when;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;

import org.forgerock.json.JsonValue;
import org.forgerock.json.jose.common.JwtReconstruction;
import org.forgerock.json.jose.jwe.SignedThenEncryptedJwt;
import org.forgerock.json.jose.jws.JwsAlgorithm;
import org.forgerock.json.jose.jws.SignedJwt;
import org.forgerock.json.jose.jws.SigningManager;
import org.forgerock.json.jose.jws.handlers.SigningHandler;
import org.forgerock.oauth2.core.AccessToken;
import org.forgerock.oauth2.core.DeviceCode;
import org.forgerock.oauth2.core.JwkSetUpdateFixture;
import org.forgerock.oauth2.core.OAuth2ProviderSettings;
import org.forgerock.oauth2.core.OAuth2ProviderSettingsFactory;
import org.forgerock.oauth2.core.OAuth2Request;
import org.forgerock.oauth2.core.OAuth2RequestFactory;
import org.forgerock.oauth2.core.OAuth2Uris;
import org.forgerock.oauth2.core.RealmOAuth2ProviderSettings;
import org.forgerock.oauth2.core.ResourceOwner;
import org.forgerock.oauth2.core.SigningKeyFixture;
import org.forgerock.oauth2.core.exceptions.ClientAuthenticationFailureFactory;
import org.forgerock.oauth2.core.exceptions.InvalidClientException;
import org.forgerock.oauth2.core.exceptions.InvalidGrantException;
import org.forgerock.oauth2.core.exceptions.NotFoundException;
import org.forgerock.oauth2.core.exceptions.ServerException;
import org.forgerock.openam.cts.exceptions.CoreTokenException;
import org.forgerock.openam.oauth2.guice.OAuth2GuiceModule;
import org.forgerock.openam.rest.representations.JacksonRepresentationFactory;
import org.forgerock.openam.utils.Alphabet;
import org.forgerock.openam.utils.RealmNormaliser;
import org.forgerock.openam.utils.RecoveryCodeGenerator;
import org.forgerock.openidconnect.OpenIdConnectClientRegistration;
import org.forgerock.openidconnect.OpenIdConnectClientRegistrationStore;
import org.forgerock.util.query.QueryFilter;
import org.mockito.ArgumentCaptor;
import org.restlet.Request;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iplanet.sso.SSOTokenManager;
import com.sun.identity.shared.debug.Debug;

public class StatefulTokenStoreTest {

    private StatefulTokenStore openAMtokenStore;

    private OAuthTokenStore tokenStore;
    private OAuth2ProviderSettingsFactory providerSettingsFactory;
    private OAuth2UrisFactory oAuth2UrisFactory;
    private OpenIdConnectClientRegistrationStore clientRegistrationStore;
    private RealmNormaliser realmNormaliser;
    private SSOTokenManager ssoTokenManager;
    private CookieExtractor cookieExtractor;
    private Request request;
    private OAuth2AuditLogger auditLogger;
    private Debug debug;
    private ClientAuthenticationFailureFactory failureFactory;
    private OAuth2RequestFactory oAuth2RequestFactory;
    private RecoveryCodeGenerator recoveryCodeGenerator;
    private OAuth2Request oAuth2Request;
    private OAuth2ProviderSettings settings;
    private OAuth2Utils utils;

    @BeforeMethod
    public void setUp() {

        tokenStore = mock(OAuthTokenStore.class);
        providerSettingsFactory = mock(OAuth2ProviderSettingsFactory.class);
        oAuth2UrisFactory = mock(OAuth2UrisFactory.class);
        clientRegistrationStore = mock(OpenIdConnectClientRegistrationStore.class);
        realmNormaliser = mock(RealmNormaliser.class);
        ssoTokenManager = mock(SSOTokenManager.class);
        request = mock(Request.class);
        cookieExtractor = mock(CookieExtractor.class);
        auditLogger = mock(OAuth2AuditLogger.class);
        debug = mock(Debug.class);
        failureFactory = mock(ClientAuthenticationFailureFactory.class);
        recoveryCodeGenerator = mock(RecoveryCodeGenerator.class);
        utils = mock(OAuth2Utils.class);
        settings = mock(OAuth2ProviderSettings.class);
        oAuth2Request = mock(OAuth2Request.class);

        oAuth2RequestFactory = new OAuth2RequestFactory(new JacksonRepresentationFactory(new ObjectMapper()),
                clientRegistrationStore);

        ClientAuthenticationFailureFactory failureFactory = mock(ClientAuthenticationFailureFactory.class);
        InvalidClientException expectedResult = mock(InvalidClientException.class);
        when(expectedResult.getError()).thenReturn(new String("invalid_client"));
        when(failureFactory.getException()).thenReturn(expectedResult);
        when(failureFactory.getException(anyString())).thenReturn(expectedResult);
        when(failureFactory.getException(any(OAuth2Request.class), anyString())).thenReturn(expectedResult);

        openAMtokenStore = new StatefulTokenStore(tokenStore, providerSettingsFactory, oAuth2UrisFactory,
                clientRegistrationStore, realmNormaliser, ssoTokenManager, cookieExtractor, auditLogger, debug,
                new SecureRandom(), failureFactory, recoveryCodeGenerator, utils);
    }

    @Test
    public void shouldKeepTheSigningKeyIdOnlyInTheInnerJwsAcrossRotation() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair recipient = generator.generateKeyPair();
        OpenIdConnectClientRegistration client = givenIdTokenClient("RS256");
        given(client.isIDTokenEncryptionEnabled()).willReturn(true);
        given(client.getIDTokenEncryptionResponseAlgorithm()).willReturn("RSA-OAEP");
        given(client.getIDTokenEncryptionResponseMethod()).willReturn("A128CBC-HS256");
        given(client.getIDTokenEncryptionKey()).willReturn(recipient.getPublic());

        for (String kid : asList("signing-1", "signing-2")) {
            SigningKeyFixture signer = SigningKeyFixture.rsa(kid);
            given(settings.getSigningKeyPair(JwsAlgorithm.RS256)).willReturn(signer.pair);
            given(settings.getJWKSet()).willReturn(json(object(field("keys", array(signer.jwk)))));

            SignedThenEncryptedJwt token = new JwtReconstruction().reconstructJwt(
                    createIdToken(), SignedThenEncryptedJwt.class);
            assertThat(token.getHeader().getParameters()).doesNotContainKey("kid");
            SigningHandler verifier = spy(new SigningManager().newRsaSigningHandler(signer.pair.getPublic()));
            assertThat(token.decryptAndVerify(recipient.getPrivate(), verifier)).isTrue();

            // SignedThenEncryptedJwt exposes the nested JWS signing input only through the verifier.
            ArgumentCaptor<byte[]> input = ArgumentCaptor.forClass(byte[].class);
            verify(verifier).verify(eq(JwsAlgorithm.RS256), input.capture(), any(byte[].class));
            String signed = new String(input.getValue(), StandardCharsets.US_ASCII);
            byte[] header = Base64.getUrlDecoder().decode(signed.substring(0, signed.indexOf('.')));
            assertThat(new ObjectMapper().readTree(header).path("kid").asText()).isEqualTo(kid);
        }
    }

    @Test
    public void shouldIdentifyTheActiveEcSigningKeyInAMixedJwkSet() throws Exception {
        givenIdTokenClient("ES256");
        SigningKeyFixture active = SigningKeyFixture.ec("active");
        given(settings.getSigningKeyPair(JwsAlgorithm.ES256)).willReturn(active.pair);
        given(settings.getJWKSet()).willReturn(json(object(field("keys", array(
                SigningKeyFixture.rsa("rsa").jwk, SigningKeyFixture.ec("previous").jwk, active.jwk)))));

        SignedJwt token = new JwtReconstruction().reconstructJwt(createIdToken(), SignedJwt.class);
        assertThat(token.getHeader().getKeyId()).isEqualTo("active");
        assertThat(token.verify(new SigningManager().newEcdsaVerificationHandler(
                (ECPublicKey) active.pair.getPublic()))).isTrue();
    }

    @Test
    public void shouldSignIdTokenWhenRealmChangesDuringKeyLookup() throws Exception {
        givenIdTokenClient("ES256");
        JwkSetUpdateFixture update = new JwkSetUpdateFixture(settings);

        update.assertSignedWithEcKey(createIdToken());
    }

    @Test
    public void shouldOmitSigningKeyIdWhenOnlyAnEncryptionKeyMatches() throws Exception {
        givenIdTokenClient("ES256");
        SigningKeyFixture signer = SigningKeyFixture.ec("encryption");
        signer.jwk.put("use", "enc");
        given(settings.getSigningKeyPair(JwsAlgorithm.ES256)).willReturn(signer.pair);
        given(settings.getJWKSet()).willReturn(json(object(field("keys", array(
                SigningKeyFixture.ec("other").jwk, signer.jwk)))));

        SignedJwt token = new JwtReconstruction().reconstructJwt(createIdToken(), SignedJwt.class);
        assertThat(token.getHeader().getParameters()).doesNotContainKey("kid");
    }

    private OpenIdConnectClientRegistration givenIdTokenClient(String algorithm) throws Exception {
        OAuth2Uris uris = mock(OAuth2Uris.class);
        OpenIdConnectClientRegistration client = mock(OpenIdConnectClientRegistration.class);
        given(providerSettingsFactory.get(oAuth2Request)).willReturn(settings);
        given(oAuth2UrisFactory.get(oAuth2Request)).willReturn(uris);
        given(uris.getIssuer()).willReturn("https://issuer.example");
        given(oAuth2Request.getParameter("realm")).willReturn("/");
        given(realmNormaliser.normalise("/")).willReturn("/");
        given(oAuth2Request.getToken(DeviceCode.class)).willReturn(mock(DeviceCode.class));
        given(clientRegistrationStore.get("client", oAuth2Request)).willReturn(client);
        given(client.getIDTokenSignedResponseAlgorithm()).willReturn(algorithm);
        given(client.getSubValue("user", settings)).willReturn("user");
        given(client.getJwtTokenLifeTime(settings)).willReturn(60000L);
        return client;
    }

    private String createIdToken() throws Exception {
        ResourceOwner owner = mock(ResourceOwner.class);
        given(owner.getId()).willReturn("user");
        return openAMtokenStore.createOpenIDToken(owner, "client", "client", "nonce", null, oAuth2Request).getTokenId();
    }

    @Test
    public void shouldReadAccessToken() throws Exception {
        //Given
        JsonValue token = json(object(
                field("tokenName", Collections.singletonList("access_token")),
                field("realm", Collections.singletonList("/testrealm"))));
        given(tokenStore.read("TOKEN_ID")).willReturn(token);
        ConcurrentHashMap<String, Object> attributes = new ConcurrentHashMap<String, Object>();
        attributes.put("realm", "/testrealm");
        given(request.getAttributes()).willReturn(attributes);
        
        given(realmNormaliser.normalise("/testrealm")).willReturn("/testrealm");

        OAuth2Request request = oAuth2RequestFactory.create(this.request);

        //When
        AccessToken accessToken = openAMtokenStore.readAccessToken(request, "TOKEN_ID");

        //Then
        assertThat(accessToken).isNotNull();
        assertThat(request.getToken(AccessToken.class)).isSameAs(accessToken);
    }

    @Test (expectedExceptions = InvalidGrantException.class)
    public void shouldNotReadOtherRealmsAccessToken() throws Exception {
        //Given
        JsonValue token = json(object(
                field("tokenName", Collections.singletonList("access_token")),
                field("realm", Collections.singletonList("/otherrealm"))));
        given(tokenStore.read("TOKEN_ID")).willReturn(token);
        given(realmNormaliser.normalise("/otherrealm")).willReturn("/otherrealm");
        ConcurrentHashMap<String, Object> attributes = new ConcurrentHashMap<String, Object>();
        given(request.getAttributes()).willReturn(attributes);
        attributes.put("realm", "/testrealm");

        OAuth2Request request = oAuth2RequestFactory.create(this.request);

        //When
        AccessToken accessToken = openAMtokenStore.readAccessToken(request, "TOKEN_ID");

        //Then
        // expect InvalidGrantException
    }

    @Test (expectedExceptions = InvalidGrantException.class)
    public void shouldReadAccessTokenWhenNull() throws Exception {
        //Given
        given(tokenStore.read("TOKEN_ID")).willReturn(null);
        OAuth2Request request = oAuth2RequestFactory.create(this.request);

        //When
        openAMtokenStore.readAccessToken(request, "TOKEN_ID");

        //Then
        //Expected InvalidGrantException
    }

    @Test (expectedExceptions = ServerException.class)
    public void shouldFailToReadAccessToken() throws Exception {

        //Given
        doThrow(CoreTokenException.class).when(tokenStore).read("TOKEN_ID");
        OAuth2Request request = oAuth2RequestFactory.create(this.request);

        //When
        openAMtokenStore.readAccessToken(request, "TOKEN_ID");

        //Then
        //Expected ServerException
    }

    @Test (expectedExceptions = NotFoundException.class)
    public void shouldFailWhenNoProvider() throws Exception {

        //Given
        OAuth2Request request = oAuth2RequestFactory.create(this.request);
        doThrow(NotFoundException.class).when(providerSettingsFactory).get(request);

        //When
        openAMtokenStore.createAccessToken(null, null, null, null, null, null, null, null, null, null, request);

        //Then
        //Expected NotFoundException
    }

    @Test
    public void realmAgnosticTokenStoreShouldIgnoreRealmMismatch() throws Exception {
        //Given
        StatefulTokenStore realmAgnosticTokenStore = new OAuth2GuiceModule.RealmAgnosticStatefulTokenStore(tokenStore,
                providerSettingsFactory, oAuth2UrisFactory, clientRegistrationStore, realmNormaliser, ssoTokenManager,
                cookieExtractor, auditLogger, debug, new SecureRandom(), failureFactory, recoveryCodeGenerator, utils);
        JsonValue token = json(object(
                field("tokenName", Collections.singletonList("access_token")),
                field("realm", Collections.singletonList("/otherrealm"))));
        given(tokenStore.read("TOKEN_ID")).willReturn(token);
        ConcurrentHashMap<String, Object> attributes = new ConcurrentHashMap<String, Object>();
        given(request.getAttributes()).willReturn(attributes);
        attributes.put("realm", "/testrealm");

        OAuth2Request request = oAuth2RequestFactory.create(this.request);

        //When
        AccessToken accessToken = realmAgnosticTokenStore.readAccessToken(request, "TOKEN_ID");

        //Then
        assertThat(accessToken).isNotNull();
        assertThat(request.getToken(AccessToken.class)).isSameAs(accessToken);
    }

    @Test
    public void shouldCreateDeviceCode() throws Exception {
        // Given
        OAuth2ProviderSettings providerSettings = mock(RealmOAuth2ProviderSettings.class);
        given(providerSettingsFactory.get(any(OAuth2Request.class))).willReturn(providerSettings);
        given(providerSettings.getDeviceCodeLifetime()).willReturn(10);
        given(tokenStore.query(any(QueryFilter.class))).willReturn(json(array()));
        final OAuth2Request oauth2Request = oAuth2RequestFactory.create(this.request);
        given(request.getAttributes()).willReturn(new ConcurrentHashMap<>(singletonMap("realm", (Object) "MY_REALM")));
        given(realmNormaliser.normalise("MY_REALM")).willReturn("MY_REALM");
        ResourceOwner resourceOwner = mock(ResourceOwner.class);
        given(resourceOwner.getId()).willReturn("RESOURCE_OWNER_ID");
        given(recoveryCodeGenerator.generateCode(eq(Alphabet.BASE58), anyInt())).willReturn("234567AB");

        // When
        DeviceCode code = openAMtokenStore.createDeviceCode(asSet("one", "two"), resourceOwner, "CLIENT ID", "NONCE",
                "RESPONSE TYPE", "STATE", "ACR VALUES", "PROMPT", "UI LOCALES", "LOGIN HINT", 55, "CLAIMS",
                oauth2Request, "CODE CHALLENGE", "CODE METHOD");

        // Then
        assertThat(code.getScope()).containsOnly("one", "two");
        assertThat(code.getClientId()).isEqualTo("CLIENT ID");
        assertThat(code.getNonce()).isEqualTo("NONCE");
        assertThat(code.getResponseType()).isEqualTo("RESPONSE TYPE");
        assertThat(code.getState()).isEqualTo("STATE");
        assertThat(code.getAcrValues()).isEqualTo("ACR VALUES");
        assertThat(code.getPrompt()).isEqualTo("PROMPT");
        assertThat(code.getUiLocales()).isEqualTo("UI LOCALES");
        assertThat(code.getLoginHint()).isEqualTo("LOGIN HINT");
        assertThat(code.getClaims()).isEqualTo("CLAIMS");
        assertThat(code.getCodeChallenge()).isEqualTo("CODE CHALLENGE");
        assertThat(code.getCodeChallengeMethod()).isEqualTo("CODE METHOD");
        assertThat(code.getMaxAge()).isEqualTo(55);
        assertThat(code.getTokenName()).isEqualTo("device_code");
        assertThat(code.getExpiryTime()).isCloseTo(currentTimeMillis() + 10000, offset(1000L));
        assertThat(code.getTokenId()).matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");
        assertThat(code.getUserCode()).matches("[" + StatefulTokenStore.ALPHABET + "]{8}");
        assertThat(code.getRealm()).isEqualTo("MY_REALM");
    }

    @Test(expectedExceptions = InvalidGrantException.class)
    public void shouldThrowExceptionForInvalidDeviceCodeJsonValue() throws Exception {
        // Given
        given(tokenStore.read("123")).willReturn(json(object(field("tokenName", asList("device_code")))));

        // When
        openAMtokenStore.readDeviceCode(null, "123", mock(OAuth2Request.class));
    }

    @Test
    public void shouldReadValidDeviceCode() throws Exception {
        // Given
        given(tokenStore.read("123")).willReturn(json(object(
                field("tokenName", asList("device_code")),
                field("id", asList("123")),
                field("user_code", asList("456")),
                field("realm", asList("/")),
                field("clientID", asList("CLIENT_ID")))));
        final OAuth2Request oauth2Request = oAuth2RequestFactory.create(this.request);
        given(request.getAttributes()).willReturn(new ConcurrentHashMap<>(singletonMap("realm", (Object) "/")));
        given(realmNormaliser.normalise("/")).willReturn("/");

        // When
        DeviceCode code = openAMtokenStore.readDeviceCode("CLIENT_ID", "123", oauth2Request);

        // Then
        assertThat(code.getTokenId()).isEqualTo("123");
        assertThat(code.getUserCode()).isEqualTo("456");
        assertThat(code.getClientId()).isEqualTo("CLIENT_ID");
    }

    @Test
    public void shouldUpdateDeviceCode() throws Exception {
        // Given
        DeviceCode code = new DeviceCode(json(object(
                field("tokenName", asList("device_code")),
                field("id", asList("123")),
                field("user_code", asList("456")),
                field("realm", asList("/")),
                field("clientID", asList("CLIENT_ID")))));
        given(tokenStore.read("123")).willReturn(code);
        final OAuth2Request oauth2Request = oAuth2RequestFactory.create(this.request);
        given(request.getAttributes()).willReturn(new ConcurrentHashMap<>(singletonMap("realm", (Object) "/")));
        given(realmNormaliser.normalise("/")).willReturn("/");

        // When
        openAMtokenStore.updateDeviceCode(code, oauth2Request);

        // Then
        verify(tokenStore).update(code);
    }

    @Test
    public void shouldDeleteDeviceCode() throws Exception {
        // Given
        DeviceCode code = new DeviceCode(json(object(
                field("tokenName", asList("device_code")),
                field("id", asList("123")),
                field("user_code", asList("456")),
                field("realm", asList("/")),
                field("clientID", asList("CLIENT_ID")))));
        given(tokenStore.read("123")).willReturn(code);
        final OAuth2Request oauth2Request = oAuth2RequestFactory.create(this.request);
        given(request.getAttributes()).willReturn(new ConcurrentHashMap<>(singletonMap("realm", (Object) "/")));
        given(realmNormaliser.normalise("/")).willReturn("/");

        // When
        openAMtokenStore.deleteDeviceCode("CLIENT_ID", "123", oauth2Request);

        // Then
        verify(tokenStore).delete("123");
    }

    @Test
    public void whenCnfIsPresentInRequestItGetsAddedToToken() throws Exception {
        // Given
        given(providerSettingsFactory.get(oAuth2Request)).willReturn(settings);
        given(oAuth2Request.getParameter("realm")).willReturn("/abc");
        given(realmNormaliser.normalise("/abc")).willReturn("/def");

        given(utils.getConfirmationKey(oAuth2Request)).willReturn(json(object(field("jwk", object()))));

        // When
        AccessToken token = openAMtokenStore.createAccessToken("authorization_code", "example", "123-456-789",
                "owner-id", "client-id", "http://a/b.com", singleton("open"), null, "qwerty", "some-claim", oAuth2Request);

        // Then
        assertThat(token.getConfirmationKey().isNotNull()).isTrue();
        assertThat(token.getConfirmationKey().isDefined("jwk")).isTrue();
    }

    @Test
    public void whenCnfIsNotPresentInRequestItDoesNotGetAddedToToken() throws Exception {
        // Given
        given(providerSettingsFactory.get(oAuth2Request)).willReturn(settings);
        given(oAuth2Request.getParameter("realm")).willReturn("/abc");
        given(realmNormaliser.normalise("/abc")).willReturn("/def");

        given(utils.getConfirmationKey(oAuth2Request)).willReturn(json(null));

        // When
        AccessToken token = openAMtokenStore.createAccessToken("authorization_code", "example", "123-456-789",
                "owner-id", "client-id", "http://a/b.com", singleton("open"), null, "qwerty", "some-claim", oAuth2Request);

        // Then
        assertThat(token.getConfirmationKey().isNull()).isTrue();
    }

}
