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

import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.forgerock.oauth2.core.DeviceCode;

/** The browser's pending device verifications, indexed by opaque login return handles. */
final class DeviceVerificationFlow implements Serializable {
    private static final long serialVersionUID = 1L;
    static final String PARAMETER = "device_flow";
    private static final String ATTRIBUTE = DeviceVerificationFlow.class.getName();
    private static final int MAX_FLOWS = 16;

    final String realm;
    final String userCode;
    // Null for the initial realm login, even if its verification URI included an ACR hint.
    final String loginAcrValues;
    private final String deviceCodeId;
    private final long expires;

    private DeviceVerificationFlow(String realm, DeviceCode code) {
        this.realm = realm;
        userCode = code == null ? null : code.getUserCode();
        loginAcrValues = code == null ? null : code.getAcrValues();
        deviceCodeId = code == null ? null : code.getDeviceCode();
        expires = code == null ? Long.MAX_VALUE : code.getExpiryTime();
    }

    boolean accepts(DeviceCode code) {
        return realm.equals(code.getRealm()) && (deviceCodeId == null || deviceCodeId.equals(code.getDeviceCode()));
    }

    static String save(HttpSession session, String realm, DeviceCode code) {
        String id = UUID.randomUUID().toString();
        synchronized (session) {
            LinkedHashMap<String, DeviceVerificationFlow> flows = flows(session);
            flows.values().removeIf(flow -> flow.expires <= currentTimeMillis());
            if (flows.size() >= MAX_FLOWS) {
                flows.remove(flows.keySet().iterator().next());
            }
            flows.put(id, new DeviceVerificationFlow(realm, code));
            session.setAttribute(ATTRIBUTE, flows);
        }
        return id;
    }

    static DeviceVerificationFlow find(HttpSession session, String id) {
        if (session == null) {
            return null;
        }
        synchronized (session) {
            DeviceVerificationFlow flow = flows(session).get(id);
            return flow != null && flow.expires > currentTimeMillis() ? flow : null;
        }
    }

    static void remove(HttpSession session, String id) {
        if (session != null) {
            synchronized (session) {
                LinkedHashMap<String, DeviceVerificationFlow> flows = flows(session);
                flows.remove(id);
                session.setAttribute(ATTRIBUTE, flows);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static LinkedHashMap<String, DeviceVerificationFlow> flows(HttpSession session) {
        LinkedHashMap<String, DeviceVerificationFlow> flows =
                (LinkedHashMap<String, DeviceVerificationFlow>) session.getAttribute(ATTRIBUTE);
        return flows == null ? new LinkedHashMap<>() : flows;
    }
}
