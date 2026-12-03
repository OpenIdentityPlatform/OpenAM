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

package org.forgerock.oauth2.restlet;

import static org.forgerock.openam.utils.Time.currentTimeMillis;

import com.google.common.hash.Hashing;
import com.sun.identity.shared.encode.CookieUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.forgerock.oauth2.core.DeviceCode;
import org.forgerock.openam.cts.CTSPersistentStore;
import org.forgerock.openam.cts.api.tokens.Token;
import org.forgerock.openam.cts.exceptions.CoreTokenException;
import org.forgerock.openam.tokens.CoreTokenField;
import org.forgerock.openam.tokens.TokenType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Browser-bound reference to a pending device code, shared by all servers through CTS. */
final class DeviceVerificationFlow {
    static final String PARAMETER = "device_flow";
    private static final Pattern HANDLE = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Logger logger = LoggerFactory.getLogger("OAuth2Provider");
    private static final CoreTokenField DEVICE = CoreTokenField.STRING_ONE;
    private static final CoreTokenField CLIENT = CoreTokenField.STRING_TWO;
    private static final CoreTokenField REALM = CoreTokenField.STRING_THREE;

    final String deviceCodeId;
    final String clientId;
    final String formRoot;
    private final String storeId;

    private DeviceVerificationFlow(Token token) {
        storeId = token.getTokenId();
        deviceCodeId = token.getAttribute(DEVICE);
        clientId = token.getAttribute(CLIENT);
        formRoot = token.getAttribute(CoreTokenField.STRING_FOUR);
    }

    static String newHandle(boolean secure) {
        // The cookie name must be known before CTS can be read. Older handles use the realm policy.
        return (secure ? "s-" : "") + UUID.randomUUID();
    }

    // Only the browser that submitted the code has both halves of the lookup key.
    private static String storeId(String handle, String secret) {
        return "device-flow-" + Hashing.sha256().hashString(handle + ":" + secret, StandardCharsets.US_ASCII);
    }

    private static String cookieName(String handle, boolean secure) {
        return (secure ? "__Host-" : "") + "am-device-flow-" + handle;
    }

    static void save(CTSPersistentStore store, String handle, DeviceCode code, String formRoot, boolean secure,
            HttpServletResponse response) throws OAuth2RestletException {
        String secret = UUID.randomUUID().toString();
        Token token = new Token(storeId(handle, secret), TokenType.GENERIC);
        token.setAttribute(DEVICE, code.getDeviceCode());
        token.setAttribute(CLIENT, code.getClientId());
        token.setAttribute(REALM, code.getRealm());
        if (formRoot != null) {
            token.setAttribute(CoreTokenField.STRING_FOUR, formRoot);
        }
        Calendar expiry = Calendar.getInstance();
        expiry.setTimeInMillis(code.getExpiryTime());
        token.setExpiryTimestamp(expiry);
        try {
            store.create(token);
        } catch (CoreTokenException e) {
            throw unavailable(e);
        }
        // Per-flow cookies keep concurrent logins in different tabs independent.
        long remaining = Math.max(0, code.getExpiryTime() - currentTimeMillis());
        long seconds = TimeUnit.MILLISECONDS.toSeconds(remaining) + 1;
        setCookie(response, handle, secret, secure, seconds);
    }

    private static void setCookie(HttpServletResponse response, String handle, String secret, boolean secure,
            long maxAge) {
        secure = secure || handle.startsWith("s-");
        String sameSite = CookieUtils.getCookieSameSite();
        response.addHeader("Set-Cookie", cookieName(handle, secure) + "=" + secret + "; Path=/; HttpOnly; Max-Age="
                + maxAge + (secure ? "; Secure" : "") + "; SameSite=" + (sameSite == null ? "Lax" : sameSite));
    }

    static DeviceVerificationFlow find(CTSPersistentStore store, String handle, String realm, boolean secure,
            HttpServletRequest request) throws OAuth2RestletException {
        boolean secureHandle = handle.startsWith("s-");
        if (!HANDLE.matcher(secureHandle ? handle.substring(2) : handle).matches()) {
            return null;
        }
        String secret = CookieUtils.getCookieValueFromReq(request, cookieName(handle, secure || secureHandle));
        if (secret == null || !HANDLE.matcher(secret).matches()) {
            return null;
        }
        try {
            Token token = store.read(storeId(handle, secret));
            if (token == null || token.getType() != TokenType.GENERIC || !realm.equals(token.getAttribute(REALM))
                    || token.getExpiryTimestamp().getTimeInMillis() <= currentTimeMillis()) {
                return null;
            }
            return new DeviceVerificationFlow(token);
        } catch (CoreTokenException e) {
            throw unavailable(e);
        }
    }

    void remove(CTSPersistentStore store, String handle, boolean secure, HttpServletResponse response) {
        setCookie(response, handle, "", secure, 0);
        try {
            store.delete(storeId);
        } catch (CoreTokenException e) {
            // The grant is already terminal; subsequent requests check its status, and CTS expires the reference.
            logger.warn("Could not remove a completed device verification continuation", e);
        }
    }

    private static OAuth2RestletException unavailable(CoreTokenException cause) {
        logger.error("Device verification continuation store unavailable", cause);
        return new OAuth2RestletException(503, "temporarily_unavailable",
                "Device verification is temporarily unavailable", null);
    }
}
