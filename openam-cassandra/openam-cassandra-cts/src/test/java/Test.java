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
 * Copyright 2019 Open Identity Platform Community.
 * Portions Copyright 2026 3A Systems, LLC.
 */

import static org.forgerock.openam.tokens.CoreTokenField.BLOB;
import static org.forgerock.openam.tokens.CoreTokenField.DATE_ONE;
import static org.forgerock.openam.tokens.CoreTokenField.INTEGER_ONE;
import static org.forgerock.openam.tokens.CoreTokenField.STRING_ONE;
import static org.forgerock.openam.tokens.CoreTokenField.STRING_THREE;
import static org.forgerock.openam.tokens.CoreTokenField.TOKEN_ID;
import static org.forgerock.openam.tokens.CoreTokenField.TOKEN_TYPE;
import static org.forgerock.openam.tokens.CoreTokenField.USER_ID;
import static org.forgerock.util.query.QueryFilter.and;
import static org.forgerock.util.query.QueryFilter.equalTo;
import static org.forgerock.util.query.QueryFilter.greaterThanOrEqualTo;
import static org.forgerock.util.query.QueryFilter.lessThanOrEqualTo;
import static org.forgerock.util.query.QueryFilter.not;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Calendar;
import java.util.Collection;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.forgerock.guice.core.GuiceTestCase;
import org.forgerock.openam.cts.CTSPersistentStore;
import org.forgerock.openam.cts.api.filter.TokenFilter;
import org.forgerock.openam.cts.api.filter.TokenFilterBuilder;
import org.forgerock.openam.cts.api.tokens.Token;
import org.forgerock.openam.cts.monitoring.impl.persistence.CtsPersistenceOperationsDelegate;
import org.forgerock.openam.sm.datalayer.api.ConnectionFactory;
import org.forgerock.openam.sm.datalayer.api.query.PartialToken;
import org.forgerock.openam.tokens.CoreTokenField;
import org.forgerock.openam.tokens.TokenType;
import org.forgerock.util.Options;
import org.forgerock.util.query.QueryFilter;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.openidentityplatform.openam.cassandra.DataLayerConfiguration;
import org.openidentityplatform.openam.cassandra.TokenStorageAdapter;
import org.openidentityplatform.openam.cassandra.embedded.Server;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.google.inject.Binder;
import com.iplanet.am.util.SystemProperties;

public class Test extends GuiceTestCase {

	private static Server cassandra;
	private static CqlSession session;
	private CqlSession connection;
	private TokenStorageAdapter adapter;
	private final DataLayerConfiguration configuration = mock(DataLayerConfiguration.class);

	@Override
	public void configure(Binder binder) {
		binder.bind(DataLayerConfiguration.class).toInstance(configuration);
	}

	@Before
	public void setUp() throws Exception {
		setupGuiceModules();
		when(configuration.getKeySpace()).thenReturn("cts");
		when(configuration.getTableName()).thenReturn("tokens");
		@SuppressWarnings("unchecked")
		ConnectionFactory<CqlSession> factory = mock(ConnectionFactory.class);
		connection = mock(CqlSession.class, delegatesTo(session));
		when(factory.create()).thenReturn(connection);
		adapter = new TokenStorageAdapter(configuration, factory);
		session.execute("TRUNCATE cts.tokens");
	}

	@After
	public void tearDown() throws Exception {
		teardownGuiceModules();
	}
	
	@BeforeClass
	public static void init() throws IOException {
		assumeTrue("This test requires the embedded Cassandra server",
				SystemProperties.get("datastax-java-driver.basic.load-balancing-policy.local-datacenter") == null
						&& SystemProperties.get("datastax-java-driver.basic.contact-points.0") == null);
		// Keep records from previous runs out of queries on the whole tokens table.
		Files.createDirectories(Paths.get("target"));
		System.setProperty("cassandra.storagedir",
				Files.createTempDirectory(Paths.get("target"), "cts-test").toAbsolutePath().toString());
		System.setProperty("datastax-java-driver.advanced.auth-provider.class","PlainTextAuthProvider");
		System.setProperty("datastax-java-driver.advanced.auth-provider.username","cassandra");
		System.setProperty("datastax-java-driver.advanced.auth-provider.password","cassandra");
		System.setProperty(Server.class.getPackage().getName()+".import","schema.cqlsh");
		cassandra = new Server();
		cassandra.run();
		session = CqlSession.builder().build();
	}
	
	@AfterClass
	public static void destroy() {
		if (session != null) {
			session.close();
		}
		if (cassandra != null) {
			cassandra.close();
		}
	}
	
	@org.junit.Test
	public void negatedEqualityPreservesTokenTypeAndRequestedFields() throws Exception {
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenString01) VALUES (?, ?, ?)";
		session.execute(insert, "sts-01", "STS", "01");
		session.execute(insert, "sts-02", "STS", "02");
		session.execute(insert, "session-02", "SESSION", "02");
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID)
				.withQuery(and(equalTo(TOKEN_TYPE, TokenType.STS), not(equalTo(STRING_ONE, "01"))))
				.build();

		Collection<PartialToken> partial = adapter.partialQuery(filter);
		assertEquals(1, partial.size());
		PartialToken result = partial.iterator().next();
		assertEquals("sts-02", result.getValue(TOKEN_ID));
		assertEquals(Set.of(TOKEN_ID), result.getFields());

		Collection<Token> full = adapter.query(filter);
		assertEquals(1, full.size());
		assertEquals("sts-02", full.iterator().next().getTokenId());
	}

	@org.junit.Test
	public void bindsBothDateBoundsRegardlessOfOrder() throws Exception {
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenDate01, coreTokenString01)"
				+ " VALUES (?, 'SAML2', ?, ?)";
		for (int day = 1; day <= 5; day++) {
			session.execute(insert, "d" + day, december(day).toInstant(), "0" + day);
		}
		QueryFilter<CoreTokenField> type = equalTo(TOKEN_TYPE, TokenType.SAML2);
		QueryFilter<CoreTokenField> exclude = not(equalTo(STRING_ONE, "03"));
		QueryFilter<CoreTokenField> lower = greaterThanOrEqualTo(DATE_ONE, december(2));
		QueryFilter<CoreTokenField> upper = lessThanOrEqualTo(DATE_ONE, december(4));

		assertQueryIds(and(lower, upper), "d2", "d3", "d4");
		assertQueryIds(and(type, lower, upper, exclude), "d2", "d4");
		assertQueryIds(and(type, and(upper, lower), exclude), "d2", "d4");
		assertQueryIds(and(type, greaterThanOrEqualTo(DATE_ONE, december(4)),
				lessThanOrEqualTo(DATE_ONE, december(2)), exclude));
	}

	private static Calendar december(int day) {
		return GregorianCalendar.from(LocalDate.of(2026, 12, day).atStartOfDay(ZoneOffset.UTC));
	}

	@org.junit.Test
	public void bindsBothStringBoundsWithoutNegation() throws Exception {
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenString01) VALUES (?, 'REST', ?)";
		for (int i = 1; i <= 5; i++) {
			session.execute(insert, "s" + i, "0" + i);
		}

		assertQueryIds(and(equalTo(TOKEN_TYPE, TokenType.REST), greaterThanOrEqualTo(STRING_ONE, "02"),
				lessThanOrEqualTo(STRING_ONE, "04")), "s2", "s3", "s4");
	}

	private void assertQueryIds(QueryFilter<CoreTokenField> query, String... expected) throws Exception {
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID).withQuery(query).build();
		assertEquals(List.of(expected), adapter.query(filter).stream()
				.map(Token::getTokenId).sorted().collect(Collectors.toList()));
		assertEquals(List.of(expected), adapter.partialQuery(filter).stream()
				.map(token -> token.<String>getValue(TOKEN_ID)).sorted().collect(Collectors.toList()));
	}

	@org.junit.Test
	public void negatedZeroPreservesMissingAndPopulatedIntegerFields() throws Exception {
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenInteger01) VALUES (?, 'PUSH', ?)";
		session.execute(insert, "missing", null);
		session.execute(insert, "zero", 0);
		session.execute(insert, "positive", 42);
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID).returnAttribute(INTEGER_ONE)
				.withQuery(and(equalTo(TOKEN_TYPE, TokenType.PUSH), not(equalTo(INTEGER_ONE, 0)))).build();

		Map<String, Token> full = adapter.query(filter).stream()
				.collect(Collectors.toMap(Token::getTokenId, Function.identity()));
		assertEquals(Set.of("missing", "positive"), full.keySet());
		assertNull(full.get("missing").getAttribute(INTEGER_ONE));
		assertEquals(Integer.valueOf(42), full.get("positive").getAttribute(INTEGER_ONE));

		Map<String, PartialToken> partial = adapter.partialQuery(filter).stream()
				.collect(Collectors.toMap(token -> token.getValue(TOKEN_ID), Function.identity()));
		assertEquals(Set.of("missing", "positive"), partial.keySet());
		assertEquals(Set.of(TOKEN_ID), partial.get("missing").getFields());
		assertEquals(Integer.valueOf(42), partial.get("positive").getValue(INTEGER_ONE));
	}

	@org.junit.Test
	public void limitsMatchesAfterSkippingExcludedValuesInUserPartition() throws Exception {
		// The user view orders rows by token ID within a partition.
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenUserId, coreTokenString01)"
				+ " VALUES (?, 'GENERIC', 'demo', ?)";
		session.execute(insert, "id-1", "a");
		session.execute(insert, "id-2", "b");
		session.execute(insert, "id-3", null);
		session.execute(insert, "id-4", "c");
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID).withSizeLimit(1)
				.withQuery(and(equalTo(USER_ID, "demo"),
						and(not(equalTo(STRING_ONE, "a")), not(equalTo(STRING_ONE, "b")))))
				.build();

		Collection<Token> full = adapter.query(filter);
		assertEquals(1, full.size());
		assertEquals("id-3", full.iterator().next().getTokenId());
		Collection<PartialToken> partial = adapter.partialQuery(filter);
		assertEquals(1, partial.size());
		assertEquals("id-3", partial.iterator().next().getValue(TOKEN_ID));
	}

	@org.junit.Test
	public void negatedTokenTypeDoesNotTriggerTheBlacklistShortcut() throws Exception {
		session.execute("INSERT INTO cts.tokens (coreTokenId, coreTokenType) VALUES ('ordinary', 'GENERIC')");
		session.execute("INSERT INTO cts.tokens (coreTokenId, coreTokenType) VALUES ('excluded', 'OAUTH_BLACKLIST')");
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID)
				.withQuery(not(equalTo(TOKEN_TYPE, TokenType.OAUTH_BLACKLIST))).build();

		Set<String> ids = adapter.partialQuery(filter).stream()
				.map(token -> token.<String>getValue(TOKEN_ID)).collect(Collectors.toSet());
		assertTrue(ids.contains("ordinary"));
		assertFalse(ids.contains("excluded"));

		TokenFilter positive = new TokenFilterBuilder().returnAttribute(TOKEN_ID)
				.withQuery(and(equalTo(TOKEN_TYPE, TokenType.OAUTH_BLACKLIST), not(equalTo(STRING_ONE, "a"))))
				.build();
		assertTrue(adapter.partialQuery(positive).isEmpty());
	}

	@org.junit.Test
	public void queriesAndCountsOnlyStsTokens() throws Exception {
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType) VALUES (?, ?)";
		session.execute(insert, "sts-a", "STS");
		session.execute(insert, "sts-b", "STS");
		session.execute(insert, "session", "SESSION");
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID).withSizeLimit(1)
				.and().withAttribute(TOKEN_TYPE, TokenType.STS).build();

		assertEquals(1, adapter.partialQuery(filter).size());
		verify(connection).prepare(argThat((SimpleStatement statement) ->
				statement.getQuery().contains(" LIMIT 1 ")));
		assertEquals(1, adapter.query(filter).size());

		filter.setSizeLimit(0);
		Set<String> expected = Set.of("sts-a", "sts-b");
		assertEquals(expected, adapter.partialQuery(filter).stream()
				.map(token -> token.<String>getValue(TOKEN_ID)).collect(Collectors.toSet()));
		assertEquals(expected, adapter.query(filter).stream().map(Token::getTokenId).collect(Collectors.toSet()));

		CTSPersistentStore store = mock(CTSPersistentStore.class);
		when(store.attributeQuery(any(TokenFilter.class))).thenAnswer(call -> adapter.partialQuery(call.getArgument(0)));
		assertEquals(2, new CtsPersistenceOperationsDelegate(store).countTokenEntries(TokenType.STS));
	}

	@org.junit.Test
	public void findsSessionByHandleOnFreshSchema() throws Exception {
		session.execute("INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenString03)"
				+ " VALUES ('session-1', 'SESSION', 'handle-1')");
		TokenFilter filter = new TokenFilterBuilder().withAttribute(STRING_THREE, "handle-1").build();
		assertEquals("session-1", adapter.query(filter).iterator().next().getTokenId());
		verify(connection).prepare(argThat((SimpleStatement statement) ->
				statement.getQuery().contains(" FROM cts.coretokenstring03 ")));
	}

	@org.junit.Test
	public void filtersWithinTheUserViewOnFreshSchema() throws Exception {
		String insert = "INSERT INTO cts.tokens (coreTokenId, coreTokenType, coreTokenUserId) VALUES (?, ?, ?)";
		session.execute(insert, "demo-sts", "STS", "demo");
		session.execute(insert, "demo-session", "SESSION", "demo");
		session.execute(insert, "other-sts", "STS", "other");
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID).and()
				.withAttribute(USER_ID, "demo").withAttribute(TOKEN_TYPE, TokenType.STS).build();
		assertEquals(Set.of("demo-sts"), adapter.partialQuery(filter).stream()
				.map(token -> token.<String>getValue(TOKEN_ID)).collect(Collectors.toSet()));
		verify(connection).prepare(argThat((SimpleStatement statement) ->
				statement.getQuery().contains(" FROM cts.coretokenuserid ")));
	}

	@org.junit.Test
	public void usesConfiguredTableWhenTheViewBelongsToAnotherTable() throws Exception {
		session.execute("CREATE TABLE cts.legacy (coreTokenId text PRIMARY KEY, coreTokenString03 text)");
		session.execute("INSERT INTO cts.legacy (coreTokenId, coreTokenString03) VALUES ('legacy-id', 'handle-2')");
		when(configuration.getTableName()).thenReturn("legacy");
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID)
				.withAttribute(STRING_THREE, "handle-2").build();
		assertEquals("legacy-id", adapter.partialQuery(filter).iterator().next().getValue(TOKEN_ID));
	}

	@org.junit.Test
	public void createsTokenNearLegacyExpirationLimit() throws Exception {
		Instant expiry = Instant.parse("2038-01-19T03:13:00Z");
		Instant limit = Instant.parse("2038-01-19T03:14:06Z");
		assumeTrue("The legacy expiration limit must still be in the future", Instant.now().isBefore(expiry));
		Calendar deadline = Calendar.getInstance();
		deadline.setTimeInMillis(expiry.toEpochMilli());
		Token token = new Token(UUID.randomUUID().toString(), TokenType.OAUTH);
		token.setExpiryTimestamp(deadline);

		adapter.create(token, Options.defaultOptions());

		Row row = session.execute("SELECT coretokenexpirationdate, ttl(coretokenexpirationdate) AS remaining_ttl, "
				+ "toTimestamp(now()) AS read_at FROM cts.tokens WHERE coretokenid = ?", token.getTokenId()).one();
		assertNotNull("Cassandra must persist the token", row);
		assertEquals(expiry, row.getInstant("coretokenexpirationdate"));
		Instant rowExpiry = Instant.ofEpochSecond(row.getInstant("read_at").getEpochSecond()
				+ row.getInt("remaining_ttl"));
		assertTrue("Row must outlive the token expiry: " + rowExpiry, !rowExpiry.isBefore(expiry));
		assertTrue("Row must expire by Cassandra's limit: " + rowExpiry, !rowExpiry.isAfter(limit));
	}

	@org.junit.Test
	public void partialQueryKeepsTokensWithAndWithoutBlobs() throws Exception {
		String group = UUID.randomUUID().toString();
		Token missing = new Token(group + "-missing", TokenType.GENERIC);
		Token populated = new Token(group + "-populated", TokenType.GENERIC);
		byte[] blob = { 0, 1, -1, 42 };
		populated.setBlob(blob);
		for (Token token : new Token[] { missing, populated }) {
			token.setAttribute(STRING_ONE, group);
			adapter.create(token, Options.defaultOptions());
		}

		TokenFilter filter = new TokenFilterBuilder().returnAttribute(TOKEN_ID).returnAttribute(BLOB)
				.and().withAttribute(TOKEN_TYPE, TokenType.GENERIC).withAttribute(STRING_ONE, group).build();
		Map<String, PartialToken> results = adapter.partialQuery(filter).stream()
				.collect(Collectors.toMap(token -> token.getValue(TOKEN_ID), Function.identity()));

		assertEquals(Set.of(missing.getTokenId(), populated.getTokenId()), results.keySet());
		assertEquals(Set.of(TOKEN_ID), results.get(missing.getTokenId()).getFields());
		assertEquals(Set.of(TOKEN_ID, BLOB), results.get(populated.getTokenId()).getFields());
		assertArrayEquals(blob, results.get(populated.getTokenId()).getValue(BLOB));
	}
}
