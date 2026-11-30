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

package org.forgerock.http.client;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.testng.annotations.Test;

public class RestletHttpClientLoggingTest {

    @Test
    public void shouldPreserveJulConfigurationOnFirstRequest() throws Exception {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process probe = new ProcessBuilder(java, "-ea", "-cp", classpath, LoggingProbe.class.getName())
                .redirectErrorStream(true).start();
        try {
            assertTrue(probe.waitFor(30, TimeUnit.SECONDS), "Logging probe timed out");
            String output = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(probe.exitValue(), 0, output);
        } finally {
            probe.destroyForcibly();
        }
    }

    public static class LoggingProbe {

        public static void main(String[] args) throws Exception {
            System.clearProperty("java.util.logging.config.file");
            System.clearProperty("java.util.logging.config.class");
            Logger root = Logger.getLogger("");
            for (Handler handler : root.getHandlers()) {
                root.removeHandler(handler);
            }
            Handler handler = new ConsoleHandler();
            root.addHandler(handler);
            root.setLevel(Level.FINE);

            RestletHttpClient client = new RestletHttpClient() { };
            // An unsupported scheme initializes the request and client without opening a socket.
            int status = client.getHttpClientResponse("logging-probe://localhost/", null, null, "GET").getStatusCode();

            assert status >= 400 : "Unexpected HTTP status: " + status;
            Handler[] handlers = root.getHandlers();
            assert handlers.length == 1 && handlers[0] == handler : "Existing JUL handler was replaced";
            assert root.getLevel() == Level.FINE : "Root JUL level changed";
        }
    }
}
