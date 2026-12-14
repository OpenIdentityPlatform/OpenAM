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
package com.sun.identity.shared.jaxrpc;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.sun.identity.shared.jaxrpc.golden.GoldenCase;
import com.sun.identity.shared.jaxrpc.golden.GoldenCases;
import com.sun.identity.shared.jaxrpc.golden.GoldenValues;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.testng.Assert.expectThrows;

/** Shared assertions for replaying committed RI fixtures from a module's test classpath. */
public abstract class GoldenReplay {
    protected static Object[][] cases(int expectedCount, Function<Class<?>, List<GoldenCase>> catalogue,
            Class<?>... interfaces) throws IOException {
        Locale previous = useLocale(Locale.US);
        try {
            List<Object[]> rows = new ArrayList<>();
            for (Class<?> endpoint : interfaces) {
                List<GoldenCase> cases = catalogue.apply(endpoint);
                Set<String> ids = cases.stream().map(GoldenCase::id).collect(Collectors.toSet());
                Properties statuses = new Properties();
                statuses.load(new ByteArrayInputStream(read(directory(endpoint) + "status.properties")));
                assertThat(ids).as("%s unique catalogue IDs", endpoint.getSimpleName()).hasSize(cases.size());
                assertThat(statuses.stringPropertyNames()).as("%s recorded IDs", endpoint.getSimpleName())
                        .containsExactlyInAnyOrderElementsOf(ids);
                for (GoldenCase golden : cases) {
                    rows.add(new Object[] {golden, Integer.parseInt(statuses.getProperty(golden.id()))});
                }
            }
            assertThat(rows).as("catalogue size").hasSize(expectedCount);
            return rows.toArray(new Object[0][]);
        } finally {
            useLocale(previous);
        }
    }

    protected static void assertReplays(GoldenCase golden, int status) throws Exception {
        Locale previous = useLocale(Locale.US);
        try {
            String base = directory(golden.iface()) + golden.id();
            List<Object[]> arguments = new ArrayList<>();
            SOAPRPCDispatcher dispatcher = new SOAPRPCDispatcher(golden.iface(),
                    GoldenCases.target(golden, arguments));
            SOAPRPCDispatcher.Response actual = dispatcher.dispatch(
                    new ByteArrayInputStream(read(base + ".request.xml")));
            assertThat(actual.getStatus()).as("%s HTTP status", golden).isEqualTo(status);

            try (InputStream recorded = resource(base + ".args")) {
                if (recorded == null) {
                    assertThat(arguments).as("%s target calls", golden).isEmpty();
                } else {
                    assertThat(arguments).as("%s target calls", golden).hasSize(1);
                    assertThat(GoldenValues.describe(arguments.get(0)).getBytes(UTF_8))
                            .as("%s target arguments", golden).containsExactly(recorded.readAllBytes());
                }
            }

            byte[] expected = read(base + ".response.xml");
            if (golden.clientObservableOnly()) {
                assertClientOutcome(golden, status, expected, actual.getBody());
            } else {
                assertThat(actual.getBody()).as("%s SOAP bytes", golden).containsExactly(expected);
            }
        } finally {
            useLocale(previous);
        }
    }

    private static void assertClientOutcome(GoldenCase golden, int status, byte[] expected, byte[] actual)
            throws Exception {
        SOAPClient client = new SOAPClient();
        if (status == 200) {
            assertThat(client.decodeResponse(new ByteArrayInputStream(actual), false))
                    .as("%s decoded result", golden)
                    .isEqualTo(client.decodeResponse(new ByteArrayInputStream(expected), false));
            return;
        }
        assertThat(status).as("%s SOAP fault status", golden).isEqualTo(500);
        Exception recorded = expectThrows(Exception.class,
                () -> client.decodeResponse(new ByteArrayInputStream(expected), true));
        assertThat(recorded).as("%s recorded exception", golden)
                .isExactlyInstanceOf(Exception.class).hasMessage("unknown-exception");
        assertThatThrownBy(() -> client.decodeResponse(new ByteArrayInputStream(actual), true))
                .as("%s decoded exception", golden)
                .isExactlyInstanceOf(recorded.getClass()).hasMessage(recorded.getMessage());

        String soap = new String(actual, UTF_8);
        if ("noSuchMethod__unknownOperation".equals(golden.id())) {
            assertThat(soap).as("%s client fault", golden).contains("<faultcode>env:Client</faultcode>");
        } else {
            assertThat(soap).as("%s server fault", golden).contains("<faultcode>env:Server</faultcode>",
                    "<faultstring>Internal Server Error</faultstring>");
        }
    }

    private static Locale useLocale(Locale locale) {
        Locale previous = Locale.getDefault();
        Locale.setDefault(locale);
        ResourceBundle.clearCache();
        return previous;
    }

    private static String directory(Class<?> endpoint) {
        return GoldenCases.RESOURCE_ROOT + endpoint.getSimpleName() + "/";
    }

    private static InputStream resource(String path) {
        return GoldenReplay.class.getClassLoader().getResourceAsStream(path);
    }

    private static byte[] read(String path) throws IOException {
        try (InputStream input = resource(path)) {
            if (input == null) {
                throw new FileNotFoundException(path);
            }
            return input.readAllBytes();
        }
    }
}
