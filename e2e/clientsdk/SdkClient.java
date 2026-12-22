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
import com.sun.identity.authentication.service.AMAuthErrorCode;
import com.sun.identity.idm.AMIdentity;
import com.sun.identity.idm.AMIdentityRepository;
import com.sun.identity.idm.IdSearchControl;
import com.sun.identity.idm.IdSearchResults;
import com.sun.identity.idm.IdType;
import com.sun.identity.security.AdminTokenAction;
import com.sun.identity.sm.ServiceConfig;
import com.sun.identity.sm.ServiceConfigManager;
import com.sun.identity.sm.SMSException;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.callback.Callback;
import javax.security.auth.callback.NameCallback;
import javax.security.auth.callback.PasswordCallback;
import javax.security.auth.callback.TextOutputCallback;

public class SdkClient {
    private static final BufferedReader INPUT =
            new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    private static String stage = "login";

    // The parent consumes only fixed status lines from this process.
    private static void send(String message) {
        System.out.println("CLIENTSDK " + message);
        System.out.flush();
    }

    private static void authenticate(AuthContext context, String user, char[] password) throws Exception {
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

    private static void require(boolean condition) {
        if (!condition) {
            throw new IllegalStateException("SDK check failed");
        }
    }

    // Wait for the proxy to switch phases before starting the next operation.
    private static void phase(String name) throws Exception {
        stage = name;
        send("phase " + name);
        require("continue".equals(INPUT.readLine()));
    }

    private static Set<?> search(AMIdentityRepository repository, String name) throws Exception {
        IdSearchResults results = repository.searchIdentities(IdType.USER, name, new IdSearchControl());
        require(results.getErrorCode() == IdSearchResults.SUCCESS);
        return results.getSearchResults();
    }

    private static AMIdentity find(AMIdentityRepository repository, String name, String universalId)
            throws Exception {
        Set<?> matches = search(repository, name);
        require(matches.size() == 1);
        AMIdentity found = (AMIdentity) matches.iterator().next();
        require(universalId.equals(found.getUniversalId()));
        return found;
    }

    private static void identityLifecycle(SSOToken admin, String realm, String name, String endpoint,
                                          String marker) throws Exception {
        String initial = "Aa1!" + UUID.randomUUID();
        String replacement = "Bb2!" + UUID.randomUUID();
        AMIdentityRepository repository = new AMIdentityRepository(realm, admin);
        phase("create");
        AMIdentity created = repository.createIdentity(IdType.USER, name, Map.of(
                "cn", Set.of(marker), "sn", Set.of("ClientSDK"), "givenname", Set.of("Before"),
                "userpassword", Set.of(initial)));
        require(IdType.USER.equals(created.getType()) && name.equals(created.getName()));
        require(repository.getRealmIdentity().getRealm().equalsIgnoreCase(created.getRealm()));
        String universalId = created.getUniversalId();

        phase("search");
        AMIdentity found = find(repository, name, universalId);
        require(Set.of(marker).equals(found.getAttribute("cn")));

        phase("store");
        Set<String> updated = Set.of("After");
        found.setAttributes(Map.of("givenname", updated));
        found.store();
        phase("refetch");
        AMIdentity fresh = find(repository, name, universalId);
        phase("reread");
        require(updated.equals(fresh.getAttribute("givenname")));

        userLogin(realm, name, universalId, endpoint, "initial", initial, replacement);
        userLogin(realm, name, universalId, endpoint, "replacement", replacement, null);
        userLogin(realm, name, universalId, endpoint, "previous", initial, null);

        phase("ownership");
        require(Set.of(marker).equals(fresh.getAttribute("cn")));
        phase("delete");
        repository.deleteIdentities(Set.of(fresh));
        phase("exists");
        require(!fresh.isExists());
        phase("empty");
        require(search(repository, name).isEmpty());
        phase("done");
    }

    private static void userLogin(String realm, String name, String universalId, String endpoint,
                                  String role, String password, String replacement) throws Exception {
        phase(role);
        AuthContext context = new AuthContext(realm);
        char[] secret = password.toCharArray();
        try {
            authenticate(context, name, secret);
            if (context.getStatus() == AuthContext.Status.SUCCESS) {
                SSOToken token = context.getSSOToken();
                registerSession(endpoint + "/" + role, token.getTokenID().toString());
                require(!"previous".equals(role) && SSOTokenManager.getInstance().isValidToken(token));
                AMIdentity self = new AMIdentity(token);
                require(universalId.equals(self.getUniversalId()));
                if (replacement != null) {
                    phase("change-password");
                    self.changePassword(password, replacement);
                } else {
                    phase("replacement-valid");
                }
            } else {
                require("previous".equals(role) && context.getStatus() == AuthContext.Status.FAILED);
                String code = context.getErrorCode();
                require(AMAuthErrorCode.AUTH_INVALID_PASSWORD.equals(code)
                        || AMAuthErrorCode.AUTH_LOGIN_FAILED.equals(code));
                send("previous-rejected");
            }
        } finally {
            Arrays.fill(secret, (char) 0);
            if (context.getStatus() == AuthContext.Status.SUCCESS) {
                try {
                    context.logout();
                } catch (Exception | LinkageError failure) {
                    send("failure user-logout");
                }
            }
        }
    }

    public static void main(String[] args) {
        if (Runtime.version().feature() != 11) {
            send("failure jdk");
            return;
        }

        AuthContext context = null;
        boolean loggedIn = false;
        try {
            byte[] secret = Base64.getDecoder().decode(INPUT.readLine());
            char[] password = new String(secret, StandardCharsets.UTF_8).toCharArray();
            Arrays.fill(secret, (byte) 0);
            try {
                // The SDK uses its application login when it initializes the SMS client.
                System.setProperty("com.sun.identity.agents.app.username", args[0]);
                System.setProperty("com.iplanet.am.service.password", new String(password));
                context = new AuthContext("/");
                authenticate(context, args[0], password);
                require(context.getStatus() == AuthContext.Status.SUCCESS);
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
            if (!"continue".equals(INPUT.readLine())) {
                throw new IllegalStateException("Server-side session validation failed");
            }

            if (args.length == 6) {
                stage = "repository";
                identityLifecycle(restored, args[1], args[2], args[3], args[5]);
                send("identity");
            } else {
                stage = "read";
                ServiceConfigManager configs = new ServiceConfigManager("amRealmBaseURL", restored);
                try {
                    ServiceConfig config = configs.getOrganizationConfig(args[1], null);
                    require(config != null && Set.of(args[2]).equals(
                            config.getAttributesWithoutDefaultsForRead().get("base-url-fixed-value")));
                    send("read");
                } catch (SMSException fault) {
                    require("userAlreadyExist".equals(fault.getErrorCode()));
                    send("read-fault userAlreadyExist");
                }
            }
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
