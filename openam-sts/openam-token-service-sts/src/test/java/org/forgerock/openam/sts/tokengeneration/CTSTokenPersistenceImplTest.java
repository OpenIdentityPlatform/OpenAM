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

package org.forgerock.openam.sts.tokengeneration;

import static org.forgerock.openam.tokens.CoreTokenField.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.testng.Assert.*;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.forgerock.json.resource.QueryFilters;
import org.forgerock.json.resource.QueryRequest;
import org.forgerock.json.resource.Requests;
import org.forgerock.openam.cts.CTSPersistentStore;
import org.forgerock.openam.cts.api.filter.TokenFilter;
import org.forgerock.openam.cts.api.tokens.Token;
import org.forgerock.openam.cts.utils.LDAPDataConversion;
import org.forgerock.openam.cts.utils.LdapTokenAttributeConversion;
import org.forgerock.openam.sm.datalayer.api.query.PartialToken;
import org.forgerock.openam.sm.datalayer.impl.ldap.EntryPartialTokenConverter;
import org.forgerock.openam.sm.datalayer.impl.ldap.LdapDataLayerConfiguration;
import org.forgerock.openam.sm.datalayer.impl.ldap.LdapQueryFilterVisitor;
import org.forgerock.openam.sts.TokenType;
import org.forgerock.openam.sts.tokengeneration.service.TokenGenerationService;
import org.forgerock.opendj.ldap.AttributeFilter;
import org.forgerock.opendj.ldap.ConditionResult;
import org.forgerock.opendj.ldap.DN;
import org.forgerock.opendj.ldap.Entry;
import org.forgerock.opendj.ldap.Filter;
import org.slf4j.LoggerFactory;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

public class CTSTokenPersistenceImplTest {
    private final List<Token> tokens = new ArrayList<>();
    private final LDAPDataConversion data = new LDAPDataConversion();
    private LdapTokenAttributeConversion conversion;
    private CTSTokenPersistence persistence;
    private TokenGenerationService service;

    @BeforeMethod
    public void setUp() throws Exception {
        tokens.clear();
        LdapDataLayerConfiguration config = mock(LdapDataLayerConfiguration.class);
        when(config.getTokenStoreRootSuffix()).thenReturn(DN.valueOf("ou=cts,dc=example,dc=com"));
        conversion = new LdapTokenAttributeConversion(data, config);
        CTSPersistentStore store = mock(CTSPersistentStore.class);
        doAnswer(invocation -> {
            tokens.add(invocation.getArgument(0));
            return null;
        }).when(store).create(any(Token.class));
        when(store.attributeQuery(any(TokenFilter.class))).thenAnswer(invocation -> select(invocation.getArgument(0)));
        persistence = new CTSTokenPersistenceImpl(store, (type, value) -> "id-" + value);
        service = new TokenGenerationService(null, null, null, null, persistence, LoggerFactory.getLogger(getClass()));
        persistence.persistToken("alpha", TokenType.OPENIDCONNECT, "one", "demo", "jti-1", 1000L, 60L);
        persistence.persistToken("beta", TokenType.OPENIDCONNECT, "two", "demo", "jti-2", 1000L, 60L);
    }

    @Test
    public void filtersByIssuingInstance() throws Exception {
        assertEquals(query("/sts_id eq 'alpha'"), Map.of("id-one", "alpha"));
        assertEquals(query("/sts_id eq 'beta'"), Map.of("id-two", "beta"));
        assertTrue(query("/sts_id eq 'id-one'").isEmpty());
    }

    @Test
    public void returnsBothIssuersForTheSamePrincipal() throws Exception {
        assertEquals(query("/token_principal eq 'demo'"), Map.of("id-one", "alpha", "id-two", "beta"));
        assertEquals(tokens.get(0).<String>getAttribute(STRING_FIFTEEN), "jti-1");
    }

    @Test
    public void combinesInstanceAndPrincipalForSamlWithoutJti() throws Exception {
        persistence.persistToken("alpha", TokenType.SAML2, "three", "other", null, 1000L, 60L);
        assertEquals(query("/sts_id eq 'alpha' and /token_principal eq 'other'"), Map.of("id-three", "alpha"));
        assertTrue(query("/sts_id eq 'beta' and /token_principal eq 'other'").isEmpty());
    }

    @Test
    public void preservesLiteralLdapEmptyMarkerAndDistinctEscapedIssuer() throws Exception {
        persistence.persistToken("-empty-", TokenType.OPENIDCONNECT, "three", "other", null, 1000L, 60L);
        persistence.persistToken("--empty-", TokenType.OPENIDCONNECT, "four", "other", null, 1000L, 60L);

        assertEquals(query("/sts_id eq '-empty-'"), Map.of("id-three", "-empty-"));
        assertEquals(query("/sts_id eq '--empty-'"), Map.of("id-four", "--empty-"));
        assertEquals(query("/token_principal eq 'other'"), Map.of("id-three", "-empty-", "id-four", "--empty-"));
    }

    @Test
    public void keepsLegacyTokensWithUnknownIssuerInPrincipalResults() throws Exception {
        tokens.get(0).clearAttribute(STRING_ONE);
        Map<String, String> issuers = query("/token_principal eq 'demo'");
        assertTrue(issuers.containsKey("id-one"));
        assertNull(issuers.get("id-one"));
        assertEquals(issuers.get("id-two"), "beta");
        assertTrue(query("/sts_id eq 'alpha'").isEmpty());
    }

    @Test
    public void excludesOtherCtsTokenTypesWithMatchingAttributes() throws Exception {
        Token session = new Token("session", org.forgerock.openam.tokens.TokenType.SESSION);
        session.setAttribute(USER_ID, "demo");
        session.setAttribute(STRING_ONE, "alpha");
        session.setAttribute(STRING_TWO, "other");
        session.setAttribute(EXPIRY_DATE, Calendar.getInstance());
        tokens.add(session);
        assertFalse(query("/token_principal eq 'demo'").containsKey("session"));
        assertFalse(query("/sts_id eq 'alpha'").containsKey("session"));
    }

    private Map<String, String> query(String filter) throws Exception {
        QueryRequest request = Requests.newQueryRequest("").setQueryFilter(QueryFilters.parse(filter));
        Map<String, String> issuers = new HashMap<>();
        service.queryCollection(null, request, resource -> {
            String tokenId = resource.getContent().get("token_id").asString();
            assertEquals(resource.getId(), tokenId);
            issuers.put(tokenId, resource.getContent().get("sts_id").asString());
            return true;
        }).get();
        return issuers;
    }

    // Exercise the LDAP marker conversion and project only the requested fields, as a CTS search would.
    private List<PartialToken> select(TokenFilter filter) {
        Filter predicate = filter.getQuery().accept(new LdapQueryFilterVisitor(data), null);
        String[] fields = filter.getReturnFields().stream().map(Object::toString).toArray(String[]::new);
        AttributeFilter projection = new AttributeFilter(fields);
        EntryPartialTokenConverter converter = new EntryPartialTokenConverter(conversion);
        List<PartialToken> results = new ArrayList<>();
        for (Token token : tokens) {
            Entry entry = conversion.getEntry(token);
            if (predicate.matches(entry) == ConditionResult.TRUE) {
                results.add(converter.convert(projection.filteredCopyOf(entry), fields));
            }
        }
        return results;
    }
}
