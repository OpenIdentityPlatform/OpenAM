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
 * information: "Portions Copyright [year] [name of copyright owner]".
 *
 * Portions Copyright 2026 3A Systems, LLC.
 */

package org.forgerock.oauth2.core;

import static org.mockito.BDDMockito.given;
import static org.testng.Assert.assertEquals;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;

import org.forgerock.oauth2.core.exceptions.InvalidRequestException;
import org.forgerock.oauth2.core.exceptions.RedirectUriMismatchException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class RedirectUriValidatorTest {
	@Test
	public void shouldAcceptRegisteredRedirectUriWithQuery()
			throws InvalidRequestException, RedirectUriMismatchException {
		String uri = "https://client.example.com/login?idp_id=1";
		validate(uri, uri);
	}

	private static void validate(String registered, String requested)
			throws InvalidRequestException, RedirectUriMismatchException {
		ClientRegistration registration = mock(ClientRegistration.class);
		given(registration.getRedirectUrisForMatching()).willReturn(Arrays.asList(
				URI.create("https://app.example.com/callback"), URI.create(registered)));
		new RedirectUriValidator().validate(registration, requested);
	}

	@DataProvider
	public Object[][] allowedLoopbackRedirects() {
		return new Object[][] {
				// RFC 8252 7.3: registered without a port, any port is allowed
				{"http://127.0.0.1/callback", "http://127.0.0.1:51004/callback"},
				{"http://127.0.0.1/callback", "http://127.0.0.1/callback"},
				{"http://[::1]/callback", "http://[::1]:61023/callback"},
				{"http://localhost/callback", "http://localhost:8765/callback"},
				{"http://LOCALHOST/callback", "http://localhost:8765/callback"},
				{"http://127.0.0.1", "http://127.0.0.1:51004/"},
				// wildcard port
				{"http://localhost:*/callback", "http://localhost:43123/callback"},
				{"http://127.0.0.1:*/callback", "http://127.0.0.1:1/callback"},
				{"http://localhost:*/callback?client=test", "http://localhost:43123/callback?client=test"},
				{"http://LOCALHOST:*/callback", "http://localhost:5000/callback"},
				{"http://localhost:*/callback", "http://LocalHost:5000/callback"},
				// port range, inclusive
				{"http://localhost:49152-65535/callback", "http://localhost:49152/callback"},
				{"http://localhost:49152-65535/callback", "http://localhost:65535/callback"},
				{"http://127.0.0.1:8000-9000/cb", "http://127.0.0.1:8765/cb"},
				{"http://localhost:1-100/callback", "http://localhost/callback"},
				// the 80-80 range keeps the pre-RFC 8252 match of a port-less loopback uri
				{"http://localhost:80-80/callback", "http://localhost/callback"},
				{"http://localhost:80-80/callback", "http://localhost:80/callback"},
				// an explicit port still matches exactly
				{"http://localhost:8765/callback", "http://localhost:8765/callback"},
		};
	}

	@Test(dataProvider = "allowedLoopbackRedirects")
	public void shouldAllowLoopbackRedirectOnAnyMatchingPort(String registered, String requested)
			throws InvalidRequestException, RedirectUriMismatchException {
		validate(registered, requested);
	}

	@DataProvider
	public Object[][] rejectedRedirects() {
		return new Object[][] {
				// The complete query must match the registration, including for loopback port patterns.
				{"https://client.example.com/cb", "https://client.example.com/cb?client=test"},
				{"https://client.example.com/cb?client=test", "https://client.example.com/cb?client=TEST"},
				{"https://client.example.com/cb?next=%2F", "https://client.example.com/cb?next=%2f"},
				{"http://localhost:*/cb?client=test", "http://localhost:46500/cb"},
				// an explicit loopback port is not widened
				{"http://localhost:8765/callback", "http://localhost:8766/callback"},
				// outside the range
				{"http://localhost:49152-65535/callback", "http://localhost:49151/callback"},
				{"http://localhost:80-80/callback", "http://localhost:8080/callback"},
				{"http://localhost:80/callback", "http://localhost/callback"},
				{"http://127.0.0.1:8000-9000/cb", "http://127.0.0.1:9001/cb"},
				// path, host and scheme must match
				{"http://localhost:*/callback", "http://localhost:43123/other"},
				{"http://127.0.0.1/callback", "http://127.0.0.1:51004/callback/extra"},
				{"http://localhost:*/callback", "http://127.0.0.1:43123/callback"},
				{"http://127.0.0.1/callback", "http://localhost:51004/callback"},
				{"http://127.0.0.1/callback", "https://127.0.0.1:51004/callback"},
				{"http://127.0.0.1/callback", "http://127.0.0.2:51004/callback"},
				{"http://127.0.0.1/callback", "http://user@127.0.0.1:51004/callback"},
				{"https://127.0.0.1/callback", "http://127.0.0.1:5000/callback"},
				{"http://user@localhost/callback", "http://localhost:5000/callback"},
				// never for non-loopback hosts
				{"http://app.example.com/callback", "http://app.example.com:8443/callback"},
				{"http://app.example.com:*/callback", "http://app.example.com:8443/callback"},
				{"https://localhost/callback", "https://localhost:8443/callback"},
				{"http://localhost.example.com/callback", "http://localhost.example.com:8443/callback"},
				// malformed patterns never match
				{"http://localhost:80*/callback", "http://localhost:8080/callback"},
				{"http://localhost:*-9000/callback", "http://localhost:8080/callback"},
		};
	}

	@Test(dataProvider = "rejectedRedirects", expectedExceptions = RedirectUriMismatchException.class)
	public void shouldRejectNonMatchingRedirect(String registered, String requested)
			throws InvalidRequestException, RedirectUriMismatchException {
		validate(registered, requested);
	}

	@DataProvider
	public Object[][] loopbackPatternHosts() {
		return new Object[][] {
				{"http://localhost:*/callback", "localhost"},
				{"http://127.0.0.1:8000-9000/cb", "127.0.0.1"},
				{"http://app_1.example.com/callback", null},
				{"http://user@localhost:*/callback", null},
		};
	}

	@Test(dataProvider = "loopbackPatternHosts")
	public void shouldResolveLoopbackPatternHost(String registered, String host) {
		assertEquals(RedirectUriValidator.loopbackPatternHost(URI.create(registered)), host);
	}

	@DataProvider
	public Object[][] soleLoopbackPortPatterns() {
		return new Object[][] {
				{"http://localhost:*/callback"},
				{"http://127.0.0.1:49152-65535/callback"},
				{"http://localhost:80-80/callback"},
		};
	}

	@Test(dataProvider = "soleLoopbackPortPatterns", expectedExceptions = InvalidRequestException.class)
	public void shouldRequireRedirectUriWhenTheSoleRegistrationIsAPortPattern(String registered)
			throws InvalidRequestException, RedirectUriMismatchException {
		ClientRegistration registration = mock(ClientRegistration.class);
		given(registration.getRedirectUrisForMatching()).willReturn(Collections.singletonList(URI.create(registered)));
		new RedirectUriValidator().validate(registration, null);
	}

	@Test
	public void shouldAllowAnOmittedRedirectUriWhenTheSoleRegistrationIsPortless()
			throws InvalidRequestException, RedirectUriMismatchException {
		ClientRegistration registration = mock(ClientRegistration.class);
		given(registration.getRedirectUrisForMatching())
				.willReturn(Collections.singletonList(URI.create("http://localhost/callback")));
		new RedirectUriValidator().validate(registration, null);
	}
}
