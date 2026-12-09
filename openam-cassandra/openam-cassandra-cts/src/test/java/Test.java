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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Calendar;
import java.util.UUID;

import org.forgerock.openam.cts.api.tokens.Token;
import org.forgerock.openam.sm.datalayer.api.ConnectionFactory;
import org.forgerock.openam.tokens.TokenType;
import org.forgerock.util.Options;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.openidentityplatform.openam.cassandra.DataLayerConfiguration;
import org.openidentityplatform.openam.cassandra.TokenStorageAdapter;
import org.openidentityplatform.openam.cassandra.embedded.Server;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.Row;
import com.iplanet.am.util.SystemProperties;

public class Test {

	static Server cassandra;
	
	@BeforeClass
	public static void init() {
		assumeTrue("This test requires the embedded Cassandra server",
				SystemProperties.get("datastax-java-driver.basic.load-balancing-policy.local-datacenter") == null
						&& SystemProperties.get("datastax-java-driver.basic.contact-points.0") == null);
		System.setProperty("datastax-java-driver.advanced.auth-provider.class","PlainTextAuthProvider");
		System.setProperty("datastax-java-driver.advanced.auth-provider.username","cassandra");
		System.setProperty("datastax-java-driver.advanced.auth-provider.password","cassandra");
		System.setProperty(Server.class.getPackage().getName()+".import","schema.cqlsh");
		cassandra = new Server();
		cassandra.run();
	}
	
	@AfterClass
	public static void destroy() {
		if (cassandra != null) {
			cassandra.close();
		}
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

		try (CqlSession session = CqlSession.builder().build()) {
			DataLayerConfiguration configuration = mock(DataLayerConfiguration.class);
			when(configuration.getKeySpace()).thenReturn("cts");
			when(configuration.getTableName()).thenReturn("tokens");
			@SuppressWarnings("unchecked")
			ConnectionFactory<CqlSession> factory = mock(ConnectionFactory.class);
			when(factory.create()).thenReturn(session);
			new TokenStorageAdapter(configuration, factory).create(token, Options.defaultOptions());

			Row row = session.execute("SELECT coretokenexpirationdate, ttl(coretokenexpirationdate) AS remaining_ttl, "
					+ "toTimestamp(now()) AS read_at FROM cts.tokens WHERE coretokenid = ?", token.getTokenId()).one();
			assertNotNull("Cassandra must persist the token", row);
			assertEquals(expiry, row.getInstant("coretokenexpirationdate"));
			Instant rowExpiry = Instant.ofEpochSecond(row.getInstant("read_at").getEpochSecond()
					+ row.getInt("remaining_ttl"));
			assertTrue("Row must outlive the token expiry: " + rowExpiry, !rowExpiry.isBefore(expiry));
			assertTrue("Row must expire by Cassandra's limit: " + rowExpiry, !rowExpiry.isAfter(limit));
		}
	}
}
