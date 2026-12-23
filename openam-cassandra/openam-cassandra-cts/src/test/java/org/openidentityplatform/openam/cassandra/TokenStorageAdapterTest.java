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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Calendar;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

import org.forgerock.guice.core.GuiceTestCase;
import org.forgerock.openam.cts.api.filter.TokenFilter;
import org.forgerock.openam.cts.api.filter.TokenFilterBuilder;
import org.forgerock.openam.cts.api.tokens.Token;
import org.forgerock.openam.sm.datalayer.api.ConnectionFactory;
import org.forgerock.openam.sm.datalayer.api.DataLayerException;
import org.forgerock.openam.sm.datalayer.api.query.PartialToken;
import org.forgerock.openam.tokens.CoreTokenField;
import org.forgerock.openam.tokens.TokenType;
import org.forgerock.util.Options;
import org.forgerock.util.query.QueryFilter;
import org.junit.After;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.BoundStatement;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.google.inject.Binder;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

public class TokenStorageAdapterTest {

	@After
	public void resetAdapterState() {
		TokenStorageAdapter.static_statement_update = null;
		TokenStorageAdapter.connectionFactory = null;
	}

	@Test
	public void partialTokenWithIdAndTypeConvertsToToken() {
		Row row = mock(Row.class);
		when(row.getString(CoreTokenField.TOKEN_ID.toString())).thenReturn("d1");
		when(row.getString(CoreTokenField.TOKEN_TYPE.toString())).thenReturn("STS");

		PartialToken result = TokenStorageAdapter.Row2ParitalToken(
				Set.of(CoreTokenField.TOKEN_ID, CoreTokenField.TOKEN_TYPE), row);

		assertTrue(result.canConvertToToken());
		Token token = result.toToken();
		assertEquals("d1", token.getTokenId());
		assertSame(TokenType.STS, token.getType());
	}

	@Test
	public void partialTokenOmitsMissingTokenType() {
		Row row = mock(Row.class);
		when(row.getString(CoreTokenField.TOKEN_ID.toString())).thenReturn("d1");

		PartialToken result = TokenStorageAdapter.Row2ParitalToken(
				Set.of(CoreTokenField.TOKEN_ID, CoreTokenField.TOKEN_TYPE), row);

		assertEquals(Set.of(CoreTokenField.TOKEN_ID), result.getFields());
		assertFalse(result.canConvertToToken());
	}

	@Test
	public void partialQueryPreparesStatementForOrdinaryIssuerValues() throws Exception {
		assertPreparesStatement(QueryFilter.and(
				QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.STS),
				QueryFilter.equalTo(CoreTokenField.STRING_ONE, "alpha")));
		assertPreparesStatement(QueryFilter.and(
				QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.STS),
				QueryFilter.equalTo(CoreTokenField.STRING_ONE, "team-OAUTH_BLACKLIST")));
		assertPreparesStatement(QueryFilter.equalTo(CoreTokenField.TOKEN_ID, "OAUTH_BLACKLIST"));
	}

	@Test
	public void partialQuerySkipsExplicitBlacklistQueries() throws Exception {
		TokenStorageAdapter adapter = spy(new TokenStorageAdapter(null, null));
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(CoreTokenField.TOKEN_ID)
				.withQuery(QueryFilter.and(
						QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.OAUTH_BLACKLIST),
						QueryFilter.not(QueryFilter.equalTo(CoreTokenField.STRING_ONE, "01"))))
				.build();

		assertTrue(adapter.partialQuery(filter).isEmpty());
		verify(adapter, never()).getPreparedStatement(any(SimpleStatement.class));

		TokenFilter direct = new TokenFilterBuilder().returnAttribute(CoreTokenField.TOKEN_ID)
				.withQuery(QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, "OAUTH_BLACKLIST")).build();
		assertTrue(adapter.partialQuery(direct).isEmpty());
		verify(adapter, never()).getPreparedStatement(any(SimpleStatement.class));
	}

	@Test
	public void partialQueryDoesNotSkipNegatedBlacklistType() throws Exception {
		assertPreparesStatement(QueryFilter.not(
				QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.OAUTH_BLACKLIST)));
	}

	@Test
	public void partialQuerySkipsDisjunctionOfBlacklistQueries() throws Exception {
		TokenStorageAdapter adapter = spy(new TokenStorageAdapter(null, null));
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(CoreTokenField.TOKEN_ID)
				.withQuery(QueryFilter.or(
						QueryFilter.and(
								QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.OAUTH_BLACKLIST),
								QueryFilter.equalTo(CoreTokenField.STRING_ONE, "01")),
						QueryFilter.and(
								QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.OAUTH_BLACKLIST),
								QueryFilter.equalTo(CoreTokenField.STRING_ONE, "02"))))
				.build();

		assertTrue(adapter.partialQuery(filter).isEmpty());
		verify(adapter, never()).getPreparedStatement(any(SimpleStatement.class));
	}

	@Test
	public void partialQueryDoesNotSilentlySkipMixedTokenTypeDisjunction() throws Exception {
		TokenStorageAdapter adapter = new TokenStorageAdapter(null, null);
		TokenFilter filter = new TokenFilterBuilder().returnAttribute(CoreTokenField.TOKEN_ID)
				.withQuery(QueryFilter.or(
						QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.OAUTH_BLACKLIST),
						QueryFilter.equalTo(CoreTokenField.TOKEN_TYPE, TokenType.STS)))
				.build();
		try {
			adapter.partialQuery(filter);
			fail("Mixed token types must not trigger the blacklist shortcut");
		} catch (DataLayerException expected) {
			// Cassandra's query visitor does not support OR; retain that behavior.
			assertTrue(expected.getCause() instanceof UnsupportedOperationException);
		}
	}

	private void assertPreparesStatement(QueryFilter<CoreTokenField> query) throws Exception {
		DataLayerConfiguration configuration = mock(DataLayerConfiguration.class);
		when(configuration.getKeySpace()).thenReturn("cts");
		when(configuration.getTableName()).thenReturn("tokens");
		GuiceTestCase guice = new GuiceTestCase() {
			@Override
			public void configure(Binder binder) {
				binder.bind(DataLayerConfiguration.class).toInstance(configuration);
			}
		};
		guice.setupGuiceModules();
		try {
			TokenStorageAdapter adapter = spy(new TokenStorageAdapter(configuration, null));
			ExecutionException stop = new ExecutionException(new IllegalStateException("stop before Cassandra"));
			doThrow(stop).when(adapter).getPreparedStatement(any(SimpleStatement.class));
			TokenFilter filter = new TokenFilterBuilder().returnAttribute(CoreTokenField.TOKEN_ID)
					.withQuery(query).build();
			try {
				adapter.partialQuery(filter);
				fail("Expected statement preparation");
			} catch (DataLayerException expected) {
				assertSame(stop, expected.getCause());
			}
			verify(adapter).getPreparedStatement(any(SimpleStatement.class));
		} finally {
			guice.teardownGuiceModules();
		}
	}

	@Test
	public void createBindsSevenDaysPlusExpiryGracePeriod() throws Exception {
		Instant issuedAt = Instant.now();
		Calendar expiry = Calendar.getInstance();
		expiry.setTimeInMillis(issuedAt.plus(Duration.ofDays(7)).toEpochMilli());

		int ttl = createAndCaptureTtl(expiry);

		long elapsedSeconds = Duration.between(issuedAt, Instant.now()).getSeconds();
		assertTrue("Expected approximately 605100 seconds, got " + ttl,
				ttl >= 605_099 - elapsedSeconds && ttl <= 605_100);
	}

	@Test
	public void createCapsTimeToLiveAtCassandraMaximum() throws Exception {
		Calendar expiry = Calendar.getInstance();
		expiry.add(Calendar.YEAR, 100);

		assertEquals(630_720_000, createAndCaptureTtl(expiry));
	}

	@Test
	public void createBindsPositiveTtlForExpiredToken() throws Exception {
		Calendar expiry = Calendar.getInstance();
		expiry.add(Calendar.DAY_OF_YEAR, -1);

		assertEquals(1, createAndCaptureTtl(expiry));
	}

	@Test
	public void createBindsZeroTtlForTokenWithoutExpiry() throws Exception {
		assertEquals(0, createAndCaptureTtl(null));
	}

	private int createAndCaptureTtl(Calendar expiry) throws Exception {
		Token token = new Token("token-id", TokenType.OAUTH);
		token.setExpiryTimestamp(expiry);

		BoundStatement bound = mock(BoundStatement.class, RETURNS_SELF);
		PreparedStatement prepared = mock(PreparedStatement.class);
		when(prepared.bind()).thenReturn(bound);
		TokenStorageAdapter.static_statement_update = prepared;
		CqlSession session = mock(CqlSession.class);
		when(session.execute(bound)).thenReturn(mock(ResultSet.class));
		@SuppressWarnings("unchecked")
		ConnectionFactory<CqlSession> connectionFactory = mock(ConnectionFactory.class);
		when(connectionFactory.create()).thenReturn(session);

		new TokenStorageAdapter(null, connectionFactory).create(token, Options.defaultOptions());

		verify(session).execute(bound);
		ArgumentCaptor<Integer> ttl = ArgumentCaptor.forClass(Integer.class);
		verify(bound).setInt(eq("ttl"), ttl.capture());
		return ttl.getValue();
	}

	/**
	 * A CTS token id is a session id or an OAuth2 token: it must never be written
	 * to the log, only a short digest that identifies the record. Every session id
	 * starts with the same "AQIC" header, so a prefix could not tell two apart.
	 */
	@Test
	public void maskTokenIdReplacesTheIdWithAShortDigest() {
		assertEquals("sha256:983d2944", TokenStorageAdapter.maskTokenId("AQIC5wM2LY4SfczntBcXfFoFJwA6zAV2i4fnU8Sd7ao"));
		assertEquals("sha256:d5989e92", TokenStorageAdapter.maskTokenId("AQIC5wM2LY4Sfczn-expired-session-token"));
		assertEquals("sha256:b8150354", TokenStorageAdapter.maskTokenId("AQIC5wM2LY4Sfczn-fresh-session-token"));
		assertEquals("null", TokenStorageAdapter.maskTokenId(null));
	}

	/**
	 * The warning written when a token field cannot be read during {@code update}
	 * must carry the digest of the token id, never the id itself.
	 */
	@Test
	public void updateLogsTheDigestNotTheIdWhenAFieldCannotBeRead() throws Exception {
		String tokenId = "AQIC5wM2LY4SfczntBcXfFoFJwA6zAV2i4fnU8Sd7ao";
		Token token = mock(Token.class);
		when(token.getTokenId()).thenReturn(tokenId);
		when(token.getType()).thenReturn(TokenType.SESSION);
		when(token.getExpiryTimestamp()).thenReturn(Calendar.getInstance());
		when(token.getAttribute(any(CoreTokenField.class))).thenThrow(new IllegalArgumentException("boom"));

		// The statement is pre-set, so the adapter never reaches Cassandra: the read
		// of the first field fails before the statement is executed.
		BoundStatement bound = mock(BoundStatement.class, RETURNS_SELF);
		PreparedStatement prepared = mock(PreparedStatement.class);
		when(prepared.bind()).thenReturn(bound);
		TokenStorageAdapter.static_statement_update = prepared;
		TokenStorageAdapter adapter = new TokenStorageAdapter(null, null);

		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(TokenStorageAdapter.class)).addAppender(appender);
		try {
			adapter.update(token, true);
			fail("update must propagate the failed field read");
		} catch (DataLayerException expected) {
			// the warning is written before the exception is wrapped
		} finally {
			((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(TokenStorageAdapter.class)).detachAppender(appender);
		}

		List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.toList());
		assertTrue(messages.toString(), messages.stream().anyMatch(m -> m.contains("SESSION token sha256:983d2944: java.lang.IllegalArgumentException: boom")));
		assertTrue(messages.toString(), messages.stream().noneMatch(m -> m.contains(tokenId)));
	}
}
