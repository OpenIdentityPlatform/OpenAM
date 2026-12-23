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

package org.openidentityplatform.openam.cassandra;

import static org.forgerock.openam.tokens.CoreTokenField.*;
import static org.forgerock.util.query.QueryFilter.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import org.forgerock.guice.core.GuiceTestCase;
import org.forgerock.openam.tokens.CoreTokenField;
import org.forgerock.openam.tokens.TokenType;
import org.forgerock.util.query.QueryFilter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.google.inject.Binder;

public class FilterTest extends GuiceTestCase {
    private final QueryFilter<CoreTokenField> user = equalTo(USER_ID, "demo");
    private final QueryFilter<CoreTokenField> type = equalTo(TOKEN_TYPE, TokenType.STS);
    private final QueryFilter<CoreTokenField> issuer = equalTo(STRING_ONE, "alpha");

    @Override
    public void configure(Binder binder) {
        DataLayerConfiguration config = mock(DataLayerConfiguration.class);
        when(config.getTableName()).thenReturn("tokens");
        binder.bind(DataLayerConfiguration.class).toInstance(config);
    }

    @Before
    public void setUp() throws Exception {
        setupGuiceModules();
    }

    @After
    public void tearDown() throws Exception {
        teardownGuiceModules();
    }

    @Test
    public void filtersTokenTypeWithinTheUserPartition() {
        Filter filter = and(type, user).accept(new QueryFilterVisitor(), null);
        assertEquals("coreTokenUserId", filter.getTable());
        assertTrue(filter.allowFilter());
    }

    @Test
    public void usesUserPartitionForNestedIssuerAndPrincipalFilter() {
        Filter filter = and(type, and(issuer, user)).accept(new QueryFilterVisitor(), null);
        assertEquals("coreTokenUserId", filter.getTable());
        assertTrue(filter.allowFilter());
    }

    @Test
    public void userEqualityAloneNeedsNoFiltering() {
        Filter filter = user.accept(new QueryFilterVisitor(), null);
        assertEquals("coreTokenUserId", filter.getTable());
        assertFalse(filter.allowFilter());
    }

    @Test
    public void onlyPositiveUserEqualitySelectsTheUserPartition() {
        QueryFilterVisitor visitor = new QueryFilterVisitor();
        Filter filter = and(user, not(issuer)).accept(visitor, null);
        assertEquals("coreTokenUserId", filter.getTable());
        assertFalse(filter.allowFilter());
        assertEquals("tokens", not(user).accept(visitor, null).getTable());
        assertEquals("tokens", and(type, not(issuer)).accept(visitor, null).getTable());
    }

    @Test
    public void rejectsNegationOfAnythingOtherThanEquality() {
        QueryFilterVisitor visitor = new QueryFilterVisitor();
        assertThrows(UnsupportedOperationException.class, () -> not(and(user, issuer)).accept(visitor, null));
        assertThrows(UnsupportedOperationException.class, () -> not(greaterThan(STRING_ONE, "a")).accept(visitor, null));
        assertThrows(UnsupportedOperationException.class, () -> not(contains(STRING_ONE, "a")).accept(visitor, null));
    }

    @Test
    public void fallsBackToTheBaseTableForUnindexedFieldsAndRanges() {
        QueryFilterVisitor visitor = new QueryFilterVisitor();
        Filter byType = type.accept(visitor, null);
        assertEquals("tokens", byType.getTable());
        assertTrue(byType.allowFilter());
        assertEquals("tokens", issuer.accept(visitor, null).getTable());
        assertEquals("tokens", equalTo(STRING_THIRTEEN, "VALID").accept(visitor, null).getTable());
        assertEquals("tokens", greaterThan(USER_ID, "a").accept(visitor, null).getTable());
        assertEquals("tokens", greaterThan(STRING_THREE, "a").accept(visitor, null).getTable());
    }

    @Test
    public void usesTheStringViewsForEqualityOnly() {
        for (CoreTokenField field : new CoreTokenField[] {STRING_THREE, STRING_FOURTEEN, STRING_FIFTEEN, MULTI_STRING_ONE}) {
            Filter filter = equalTo(field, "value").accept(new QueryFilterVisitor(), null);
            assertEquals(field.toString(), filter.getTable());
            assertFalse(filter.allowFilter());
        }
    }

    @Test
    public void keepsBaseTableForOtherCompoundQueries() {
        QueryFilterVisitor visitor = new QueryFilterVisitor();
        assertEquals("tokens", and(type, issuer).accept(visitor, null).getTable());
        assertEquals("tokens", and(type, greaterThan(USER_ID, "a")).accept(visitor, null).getTable());
        assertEquals("tokens", and(user, equalTo(TOKEN_ID, "id")).accept(visitor, null).getTable());
    }
}
