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

import com.iplanet.sso.SSOToken;
import com.iplanet.sso.SSOTokenManager;
import com.sun.identity.authentication.AuthContext;
import com.sun.identity.security.AdminTokenAction;
import com.sun.identity.sm.ServiceConfig;
import com.sun.identity.sm.ServiceConfigManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Set;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.callback.Callback;
import javax.security.auth.callback.NameCallback;
import javax.security.auth.callback.PasswordCallback;
import javax.security.auth.callback.TextOutputCallback;

public class ReadConfig {
    // The parent consumes only fixed status lines from this process.
    private static void send(String message) {
        System.out.println("CLIENTSDK " + message);
        System.out.flush();
    }

    private static void login(AuthContext context, String user, char[] password) throws Exception {
        context.login();
        while (context.hasMoreRequirements()) {
            Callback[] callbacks = context.getRequirements();
            try {
                for (Callback callback : callbacks) {
                    if (callback instanceof NameCallback) {
                        ((NameCallback) callback).setName(user);
                    } else if (callback instanceof PasswordCallback) {
                        ((PasswordCallback) callback).setPassword(password);
                    } else if (!(callback instanceof TextOutputCallback)) {
                        throw new IllegalStateException("Unsupported authentication callback");
                    }
                }
                context.submitRequirements(callbacks);
            } finally {
                for (Callback callback : callbacks) {
                    if (callback instanceof PasswordCallback) {
                        ((PasswordCallback) callback).clearPassword();
                    }
                }
            }
        }
        if (context.getStatus() != AuthContext.Status.SUCCESS) {
            throw new IllegalStateException("Login failed");
        }
    }

    private static void registerSession(String endpoint, String sessionId) throws Exception {
        byte[] body = sessionId.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) URI.create(endpoint).toURL().openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        connection.setInstanceFollowRedirects(false);
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(body.length);
        try {
            try (var stream = connection.getOutputStream()) {
                stream.write(body);
            }
            if (connection.getResponseCode() != 204) {
                throw new IllegalStateException("Could not register the test session with the proxy");
            }
        } finally {
            connection.disconnect();
            Arrays.fill(body, (byte) 0);
        }
    }

    public static void main(String[] args) {
        if (Runtime.version().feature() != 11) {
            send("failure jdk");
            return;
        }

        String stage = "login";
        AuthContext context = null;
        boolean loggedIn = false;
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        try {
            byte[] secret = Base64.getDecoder().decode(input.readLine());
            char[] password = new String(secret, StandardCharsets.UTF_8).toCharArray();
            Arrays.fill(secret, (byte) 0);
            try {
                // The SDK uses its application login when it initializes the SMS client.
                System.setProperty("com.sun.identity.agents.app.username", args[0]);
                System.setProperty("com.iplanet.am.service.password", new String(password));
                context = new AuthContext("/");
                login(context, args[0], password);
                loggedIn = true;
            } finally {
                Arrays.fill(password, (char) 0);
            }

            stage = "issued";
            SSOToken issued = context.getSSOToken();
            String sessionId = issued.getTokenID().toString();
            stage = "register";
            registerSession(args[3], sessionId);
            stage = "restore";
            SSOTokenManager manager = SSOTokenManager.getInstance();
            SSOToken restored = manager.createSSOToken(sessionId);
            stage = "verify";
            if (!manager.isValidToken(restored)) {
                throw new IllegalStateException("Restored session is invalid");
            }
            stage = "principal";
            // Both tokens can share a cached session. Use the root realm administrator's expected DN.
            LdapName expectedPrincipal = new LdapName("ou=user," + args[4]);
            expectedPrincipal.add(new Rdn("id", args[0]));
            String principal = restored.getPrincipal().getName();
            if (!expectedPrincipal.equals(new LdapName(principal))
                    || !principal.equals(issued.getPrincipal().getName())) {
                throw new IllegalStateException("Restored principal did not match the fixture administrator");
            }
            send("restored");

            // The parent verifies this same session on the server before arming the proxy.
            stage = "validate";
            if (!"read".equals(input.readLine())) {
                throw new IllegalStateException("Server-side session validation failed");
            }

            stage = "read";
            ServiceConfig config = new ServiceConfigManager("amRealmBaseURL", restored)
                    .getOrganizationConfig(args[1], null);
            Set<String> stored = config == null ? null
                    : config.getAttributesWithoutDefaultsForRead().get("base-url-fixed-value");
            if (!Set.of(args[2]).equals(stored)) {
                throw new IllegalStateException("Stored configuration did not match");
            }
            send("read");
        } catch (Exception | LinkageError failure) {
            send("failure " + stage);
        } finally {
            if (loggedIn) {
                try {
                    AdminTokenAction.reset();
                } catch (Exception | LinkageError failure) {
                    send("failure bootstrap-logout");
                }
            }
            System.clearProperty("com.iplanet.am.service.password");
            if (loggedIn) {
                try {
                    context.logout();
                    send("logout");
                } catch (Exception | LinkageError failure) {
                    send("failure logout");
                }
            }
        }
        System.exit(0);
    }
}
