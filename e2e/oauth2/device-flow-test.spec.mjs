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

/**
 * OAuth2 device flow - the verification endpoint under implied consent.
 *
 * The realm allows clients to skip consent and the client asks for it, so /oauth2/device/user takes the
 * branch that authorizes a device code without rendering a consent page. That branch used to bind the device
 * code to the caller's session with no CSRF check at all (GHSA-545c-rm35-2jj2): a logged-in victim following
 * one cross-site link handed the attacker's client access and ID tokens issued for the victim.
 *
 * This spec pins every half of the fix:
 *   - no navigation to the endpoint, however it is triggered, authorizes anything on its own;
 *   - a navigation carrying a user code does not offer that code back to the user either, so a link cannot
 *     turn the page into a one-click approval;
 *   - the code that gets authorized is the one submitted in the form, never one a link smuggled through the
 *     query string, which the form's own action would otherwise carry back;
 *   - the form is served only from an address carrying no user code, so a browser never submits two of them,
 *     and a request that does carry two is refused;
 *   - the user code form the endpoint renders still completes the flow, because it carries a CSRF token, and
 *     a non-browser client can complete it by submitting its own session id as that token;
 *   - the flow still completes for a visitor who is not logged in yet, which is the normal way in: their
 *     first visit takes them to login before they enter their code.
 */

import { randomUUID } from "node:crypto";
import { createDeviceRealm, deleteDeviceRealm, OIDC_CLIENT_SECRET } from "../common/oauth2-fixtures.mjs";
import { test, expect } from "@playwright/test";
import { OPENAM_BASE, getAdminToken, getAuthToken, submitXuiLogin, USERNAME, PASSWORD } from "../common/openam-commons.mjs";

const REALM = "root";
// A public client (token endpoint auth method "none") with implied consent - the combination that selects
// the skip-consent branch, and the one an attacker needs no secret to drive.
const CLIENT_ID = "test_device_app";
const CONSENT_CLIENT_ID = "test_device_explicit_consent_app";
const SCOPE = "profile";
const ROOT_OAUTH = `${OPENAM_BASE}/oauth2/realms/${REALM}`;
const DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code";

/**
 * Turns implied consent on for the realm's OAuth2 provider, leaving the rest of its configuration alone.
 * Without this the endpoint takes the consent branch and the flow under test never runs.
 *
 * The sibling oauth2 spec provisions the same service, and Playwright runs spec files in parallel workers,
 * so the service can appear or change underneath this hook. Both specs want implied consent enabled, so a
 * lost update can only cost a retry, never leave the wrong value behind - which is also why nothing here
 * restores the previous setting: doing so would break whichever spec is still running.
 */
async function ensureClientsCanSkipConsent(adminToken, request) {
    const path = `${OPENAM_BASE}/json/realms/${REALM}/realm-config/services/oauth-oidc`;
    const headers = {
        "iPlanetDirectoryPro": adminToken,
        "Content-Type": "application/json",
        "Accept-API-Version": "protocol=1.0,resource=1.0",
    };

    let lastFailure = "no attempt was made";

    for (let attempt = 0; attempt < 3; attempt++) {
        const current = await request.get(path, { headers });

        if (current.status() === 404) {
            const created = await request.post(`${path}?_action=create`, {
                headers,
                data: {
                    advancedOAuth2Config: {
                        clientsCanSkipConsent: true,
                        supportedScopes: [SCOPE],
                        defaultScopes: [SCOPE],
                    },
                },
            });
            if (created.ok()) {
                return;
            }
            lastFailure = `create: ${created.status()} ${await created.text()}`;
            continue; // another worker created it first - read it back and merge instead
        }

        expect(current.ok(), `failed to read the OAuth2 provider config: ${current.status()}`).toBeTruthy();

        const config = await current.json();
        const advanced = config.advancedOAuth2Config ?? {};
        const supported = advanced.supportedScopes ?? [];
        const byDefault = advanced.defaultScopes ?? [];
        if (advanced.clientsCanSkipConsent === true && supported.includes(SCOPE) && byDefault.includes(SCOPE)) {
            return;
        }

        // The same three settings the 404 branch above creates, so both paths leave the realm in one state.
        config.advancedOAuth2Config = {
            ...advanced,
            clientsCanSkipConsent: true,
            supportedScopes: [...new Set([...supported, SCOPE])],
            defaultScopes: [...new Set([...byDefault, SCOPE])],
        };
        const updated = await request.put(path, { headers, data: config });
        if (updated.ok()) {
            return;
        }
        lastFailure = `update: ${updated.status()} ${await updated.text()}`;
    }

    throw new Error(`could not enable implied consent on the realm's OAuth2 provider: ${lastFailure}`);
}

async function ensureDeviceClientExists(adminToken, request, clientId, isConsentImplied) {
    const path = `${OPENAM_BASE}/json/realms/${REALM}/realm-config/agents/OAuth2Client/${clientId}`;
    const headers = {
        "iPlanetDirectoryPro": adminToken,
        "Content-Type": "application/json",
        "Accept-API-Version": "protocol=2.0,resource=1.0",
    };

    const responseTypes = "com.forgerock.openam.oauth2provider.responseTypes";
    const existing = await request.get(path, { headers });
    if (existing.ok()) {
        const client = await existing.json();
        if (client[responseTypes]?.includes("[0]=token") && client.isConsentImplied === isConsentImplied) {
            return;
        }
    }
    expect([200, 404]).toContain(existing.status());

    const created = await request.put(path, {
        headers,
        data: {
            "com.forgerock.openam.oauth2provider.clientType": "Public",
            "com.forgerock.openam.oauth2provider.scopes": [`[0]=${SCOPE}`],
            "com.forgerock.openam.oauth2provider.defaultScopes": [`[0]=${SCOPE}`],
            "com.forgerock.openam.oauth2provider.grantTypes": [`[0]=${DEVICE_GRANT}`],
            [responseTypes]: ["[0]=token"],
            "com.forgerock.openam.oauth2provider.tokenEndPointAuthMethod": "none",
            isConsentImplied,
            "sunIdentityServerDeviceStatus": "Active",
        },
    });
    expect(created.ok(), `failed to create the device client: ${created.status()}`).toBeTruthy();
}

/** Starts a device authorization, as the attacker's device would. */
async function startDeviceAuthorization(request, clientId = CLIENT_ID, endpoint = ROOT_OAUTH, parameters = {}) {
    const response = await request.post(`${endpoint}/device/code`, {
        form: {
            client_id: clientId,
            response_type: "token",
            scope: SCOPE,
            ...parameters,
        },
        headers: { "Accept": "application/json" },
    });
    expect(response.ok(), `device authorization failed: ${response.status()}`).toBeTruthy();

    const body = await response.json();
    expect(body).toHaveProperty("user_code");
    expect(body).toHaveProperty("device_code");
    return body;
}

/** One poll of the token endpoint, exactly as the waiting device would do it. */
function pollForTokens(request, deviceCode, clientId = CLIENT_ID, endpoint = ROOT_OAUTH, clientSecret) {
    return request.post(`${endpoint}/access_token`, {
        form: {
            grant_type: DEVICE_GRANT,
            client_id: clientId,
            ...(clientSecret && { client_secret: clientSecret }),
            device_code: deviceCode,
        },
        headers: { "Accept": "application/json" },
    });
}

/**
 * Asserts the device code has not been bound to anyone. A poll that arrives inside the provider's poll
 * interval answers "slow_down" instead of "authorization_pending"; both mean the same thing here - no tokens.
 */
async function expectStillPending(request, deviceCode, because, clientId = CLIENT_ID, endpoint = ROOT_OAUTH, clientSecret) {
    const response = await pollForTokens(request, deviceCode, clientId, endpoint, clientSecret);
    expect(response.status(), because).toBe(400);
    const body = await response.json();
    expect(["authorization_pending", "slow_down"], because).toContain(body.error);
}

test.beforeAll(async ({ request }) => {
    const adminToken = await getAdminToken(request);
    if (!adminToken) {
        test.skip("Skipping: could not authenticate as the OpenAM administrator");
    }
    await ensureClientsCanSkipConsent(adminToken, request);
    await ensureDeviceClientExists(adminToken, request, CLIENT_ID, true);
    await ensureDeviceClientExists(adminToken, request, CONSENT_CLIENT_ID, false);
});

test.describe("OAuth2 device verification endpoint", () => {

    /** Types a user code into the rendered form, submits it, and returns the response to the POST. */
    async function submitUserCodeForm(page, userCode) {
        await page.locator("#deviceUserCode").fill(userCode);
        const [response] = await Promise.all([
            page.waitForResponse((r) => r.request().method() === "POST" && r.url().includes("/device/user")),
            page.locator("button[type=\"submit\"]").click(),
        ]);
        return response;
    }

    /** Logs the browser in as the victim, exactly as it would be when a link from another site is followed. */
    async function loginInTheBrowser(page, request) {
        const sessionToken = await getAuthToken(request, USERNAME, PASSWORD);
        expect(sessionToken).toBeTruthy();
        await page.context().addCookies([{
            name: "iPlanetDirectoryPro",
            value: sessionToken,
            domain: new URL(OPENAM_BASE).hostname,
            path: "/",
        }]);
        return sessionToken;
    }

    test("A navigation carrying a user code neither authorizes it nor keeps it in the address",
        async ({ page, request }) => {
            const { user_code, device_code } = await startDeviceAuthorization(request);
            await loginInTheBrowser(page, request);

            // The whole attack from the advisory: one top-level GET, which SameSite=Lax still lets the session
            // cookie ride along on.
            await page.goto(
                `${OPENAM_BASE}/oauth2/realms/${REALM}/device/user?user_code=${encodeURIComponent(user_code)}`);

            // The victim gets an empty form. Filling the code in would leave the link one click from success,
            // on a page that names neither the client nor the scopes it is about to grant.
            const userCodeInput = page.locator("#deviceUserCode");
            await expect(userCodeInput).toBeVisible();
            await expect(userCodeInput).toHaveValue("");

            // The form has no action, so it posts back to the address it was served from. The code is
            // redirected out of that address rather than left in it, or the submission would carry two.
            expect(new URL(page.url()).searchParams.get("user_code"),
                "the address the form is served from must carry no user code").toBeNull();

            await expectStillPending(request, device_code,
                "a mere navigation to the verification endpoint must not authorize the device code");
        });

    test("A link carrying one code cannot decide what the form submits", async ({ page, request }) => {
        const attacker = await startDeviceAuthorization(request);
        const victim = await startDeviceAuthorization(request);
        await loginInTheBrowser(page, request);

        // The query string used to win over the body, which made the code the victim typed irrelevant.
        await page.goto(
            `${OPENAM_BASE}/oauth2/realms/${REALM}/device/user?user_code=${encodeURIComponent(attacker.user_code)}`);
        await submitUserCodeForm(page, victim.user_code);
        await expect(page.locator("#deviceUserCode")).toHaveCount(0);

        // What the user typed is what was authorized, and the link got nothing.
        const tokens = await pollForTokens(request, victim.device_code);
        expect(tokens.ok(), `expected tokens for the code the user typed: ${tokens.status()}`).toBeTruthy();
        await expectStillPending(request, attacker.device_code,
            "the code from the link must not be authorized by a form the user filled in with another code");
    });

    /**
     * The redirect keeps a browser from ever submitting two codes at once. A client that builds the request
     * itself is not bound by it, so the endpoint refuses such a request as well.
     */
    test("A request carrying two different user codes is refused", async ({ request }) => {
        const attacker = await startDeviceAuthorization(request);
        const victim = await startDeviceAuthorization(request);
        const sessionToken = await getAuthToken(request, USERNAME, PASSWORD);

        const response = await request.post(
            `${OPENAM_BASE}/oauth2/realms/${REALM}/device/user`
                + `?user_code=${encodeURIComponent(attacker.user_code)}`, {
                form: { user_code: victim.user_code, csrf: sessionToken },
                headers: { "iPlanetDirectoryPro": sessionToken },
                maxRedirects: 0,
            });
        expect(response.status()).toBe(400);

        await expectStillPending(request, attacker.device_code,
            "a request carrying two different user codes must authorize neither of them");
        await expectStillPending(request, victim.device_code,
            "a request carrying two different user codes must authorize neither of them");
    });

    test("Submitting the rendered form completes the flow", async ({ page, request }) => {
        const { user_code, device_code } = await startDeviceAuthorization(request);
        await loginInTheBrowser(page, request);

        // The verification URI OpenAM hands out carries no code; the user types theirs in.
        await page.goto(`${OPENAM_BASE}/oauth2/realms/${REALM}/device/user`);
        await expect(page.locator("#deviceUserCode")).toBeVisible();

        // The form carries the token that makes its submission distinguishable from a forged one.
        const csrfField = page.locator("input[name=\"csrf\"]");
        await expect(csrfField).toBeAttached();
        expect(await csrfField.inputValue()).not.toBe("");

        await submitUserCodeForm(page, user_code);
        await expect(page.locator("#deviceUserCode")).toHaveCount(0);

        const response = await pollForTokens(request, device_code);
        expect(response.ok(), `expected tokens after the form was submitted: ${response.status()}`).toBeTruthy();
        const tokens = await response.json();
        expect(tokens).toHaveProperty("access_token");

        const userInfo = await request.get(`${OPENAM_BASE}/oauth2/realms/${REALM}/userinfo`, {
            headers: { "Authorization": `Bearer ${tokens.access_token}`, "Accept": "application/json" },
        });
        expect(userInfo.ok()).toBeTruthy();
        expect((await userInfo.json()).sub).toBe(USERNAME);
    });

    test("A direct post without a csrf value is rejected", async ({ request }) => {
        const { user_code, device_code } = await startDeviceAuthorization(request);
        const sessionToken = await getAuthToken(request, USERNAME, PASSWORD);

        const response = await request.post(`${OPENAM_BASE}/oauth2/realms/${REALM}/device/user`, {
            form: { user_code },
            headers: { "iPlanetDirectoryPro": sessionToken },
            maxRedirects: 0,
        });

        expect(response.status()).toBe(400);
        await expectStillPending(request, device_code,
            "a post without a csrf value must not authorize the device code");
    });

    test("A non-browser client completes the flow with its session id as the csrf value", async ({ request }) => {
        const { user_code, device_code } = await startDeviceAuthorization(request);
        const sessionToken = await getAuthToken(request, USERNAME, PASSWORD);

        const response = await request.post(`${OPENAM_BASE}/oauth2/realms/${REALM}/device/user`, {
            form: { user_code, csrf: sessionToken },
            headers: { "iPlanetDirectoryPro": sessionToken },
            maxRedirects: 0,
        });
        expect(response.ok(), `direct submission failed: ${response.status()}`).toBeTruthy();

        const tokens = await pollForTokens(request, device_code);
        expect(tokens.ok(), `expected tokens after the direct submission: ${tokens.status()}`).toBeTruthy();
        expect(await tokens.json()).toHaveProperty("access_token");
    });

    test("Losing the session before submitting the form redirects to login without the code", async ({ page, request }) => {
        const { user_code, device_code, verification_uri } = await startDeviceAuthorization(request);
        await loginInTheBrowser(page, request);
        await page.goto(verification_uri);
        await expect(page.locator("#deviceUserCode")).toBeVisible();
        await page.context().clearCookies({ name: "iPlanetDirectoryPro" });
        const submission = await submitUserCodeForm(page, user_code);

        expect([301, 302, 303, 307],
            `an unauthenticated submission should be redirected to login, got ${submission.status()}`)
            .toContain(submission.status());
        const location = submission.headers()["location"];
        expect(location, "the redirect to login should name where to return to").toContain("goto");
        expect(decodeURIComponent(location), "the login redirect must not carry the user code")
            .not.toContain("user_code");

        await expectStillPending(request, device_code,
            "being sent to login must not authorize the device code");
    });

    for (const [consent, clientId] of [["implied", CLIENT_ID], ["explicit", CONSENT_CLIENT_ID]]) {
        test(`A signed-out visitor enters the device code once with ${consent} consent`, async ({ page, request }) => {
            const { user_code, device_code, verification_uri } = await startDeviceAuthorization(request, clientId);

            await page.goto(verification_uri);
            await submitXuiLogin(page, USERNAME, PASSWORD);
            await expect(page.locator("#deviceUserCode")).toHaveValue("", { timeout: 30_000 });
            await expectStillPending(request, device_code, "login alone must leave the device pending", clientId);
            await submitUserCodeForm(page, user_code);

            if (clientId === CONSENT_CLIENT_ID) {
                const allow = page.locator('button[name="decision"][value="allow"]');
                await expect(allow).toBeVisible({ timeout: 30_000 });
                await allow.click();
            }
            await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible({ timeout: 30_000 });
            const tokens = await pollForTokens(request, device_code, clientId);
            expect(tokens.ok(), `device token exchange failed: ${tokens.status()}`).toBeTruthy();
            expect(await tokens.json()).toHaveProperty("access_token");
        });
    }

    test("A legacy HTTP bookmark upgrades before code entry and resumes after HTTPS login", async ({ page, request }) => {
        const bookmark = process.env.OPENAM_DEVICE_LEGACY_HTTP_URL;
        test.skip(!bookmark, "Requires an HTTP verification URL with a same-host HTTPS Base URL Source");
        const code = await startDeviceAuthorization(request);
        await page.goto(bookmark);
        const field = page.locator("#deviceUserCode");
        await expect(field).toBeVisible();
        const form = new URL(page.url());
        expect(form.protocol).toBe("https:");
        expect(form.hostname).toBe(new URL(bookmark).hostname);
        expect(form.searchParams.has("realm")).toBe(false);

        const submitted = await submitUserCodeForm(page, code.user_code);
        expect(submitted.status()).toBe(303);
        const cookie = (await submitted.headerValues("set-cookie")).find(value => value.startsWith("__Host-am-device-flow-"));
        expect(cookie).toMatch(/; Secure(?:;|$)/i);
        await submitXuiLogin(page, USERNAME, PASSWORD);
        await expect(field).toHaveValue(code.user_code);
        await expectStillPending(request, code.device_code, "login alone cannot approve the device");
        await page.locator('button[type="submit"]').click();
        await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
        expect((await pollForTokens(request, code.device_code)).ok()).toBeTruthy();
    });

    test.describe("Verification in a child realm on a shared hostname", () => {
        const sharedBase = process.env.OPENAM_DEVICE_SHARED_BASE_URL ?? OPENAM_BASE;
        const formBase = process.env.OPENAM_DEVICE_SHARED_FORM_BASE_URL ?? sharedBase;
        let realm, admin, realmUrl, oauthUrl, username;
        const clientId = "device_verification_client";
        const chain = "DeviceVerificationChain";

        test.beforeAll(async ({ request }) => {
            admin = await getAdminToken(request);
            realm = `deviceverify${randomUUID().replaceAll("-", "")}`;
            username = `user${realm}`;
            ({ realmUrl, oauthUrl } = await createDeviceRealm(admin, request, realm, clientId,
                { username, password: PASSWORD }, {
                    userpassword: OIDC_CLIENT_SECRET,
                    "com.forgerock.openam.oauth2provider.clientType": "Confidential",
                    "com.forgerock.openam.oauth2provider.tokenEndPointAuthMethod": "client_secret_post",
                    "com.forgerock.openam.oauth2provider.responseTypes": ["[0]=token"],
                    "com.forgerock.openam.oauth2provider.scopes": ["[0]=profile", "[1]=openid"],
                    "com.forgerock.openam.oauth2provider.idTokenSignedResponseAlg": "RS256",
                }));

            const headers = { iPlanetDirectoryPro: admin, "Accept-API-Version": "protocol=1.0,resource=1.0" };
            const created = await request.post(`${realmUrl}/realm-config/authentication/chains?_action=create`, {
                headers,
                data: { _id: chain, authChainConfiguration: [{ module: "DataStore", criteria: "REQUIRED" }] },
            });
            expect(created.ok(), `create device login chain: ${await created.text()}`).toBeTruthy();
            const provider = `${realmUrl}/realm-config/services/oauth-oidc`;
            const config = await (await request.get(provider, { headers })).json();
            config.advancedOIDCConfig.loaMapping = { device: chain };
            config.advancedOAuth2Config.supportedScopes = [SCOPE, "openid"];
            const updated = await request.put(provider, { headers, data: config });
            expect(updated.ok(), `configure device ACR: ${await updated.text()}`).toBeTruthy();

            // In the HTTP-alias profile only root supplies the fixed HTTPS destination.
            if (new URL(sharedBase).protocol === "http:" && new URL(formBase).protocol === "https:") {
                const childBase = new URL(sharedBase).origin;
                const base = await request.post(`${realmUrl}/realm-config/services/baseurl?_action=create`, {
                    headers, data: { source: "FIXED_VALUE", fixedValue: childBase },
                });
                expect(base.ok(), `configure child Base URL: ${await base.text()}`).toBeTruthy();
            }
        });

        test.afterAll(async ({ request }) => {
            if (admin && realm) await deleteDeviceRealm(admin, request, realm, username);
        });

        test("The issued URI logs the user into the issuing realm", async ({ page, request }) => {
            const code = await startDeviceAuthorization(request, clientId, oauthUrl);
            await page.goto(code.verification_uri);
            await submitXuiLogin(page, username, PASSWORD);
            await submitUserCodeForm(page, code.user_code);
            await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
            expect((await pollForTokens(request, code.device_code, clientId, oauthUrl, OIDC_CLIENT_SECRET)).ok()).toBeTruthy();
        });

        test("An existing child session can verify through the legacy URI", async ({ page, request }) => {
            const code = await startDeviceAuthorization(request, clientId, oauthUrl);
            const login = await request.post(`${realmUrl}/authenticate`, { headers: {
                "X-OpenAM-Username": username, "X-OpenAM-Password": PASSWORD,
                "Accept-API-Version": "resource=2.0,protocol=1.0", "Content-Type": "application/json",
            } });
            expect(login.ok()).toBeTruthy();
            await page.context().addCookies([{ name: "iPlanetDirectoryPro", value: (await login.json()).tokenId,
                url: new URL(OPENAM_BASE).origin }]);
            await page.goto(`${OPENAM_BASE}/oauth2/device/user`);
            await submitUserCodeForm(page, code.user_code);
            await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
            expect((await pollForTokens(request, code.device_code, clientId, oauthUrl, OIDC_CLIENT_SECRET)).ok()).toBeTruthy();
        });

        test("A legacy HTTP bookmark restores the code when only the child realm uses HTTPS", async ({ page, request }) => {
            const secureOrigin = process.env.OPENAM_DEVICE_CHILD_HTTPS_ORIGIN;
            test.skip(!secureOrigin, "Requires a same-host HTTPS listener and an HTTP root realm");
            const headers = { iPlanetDirectoryPro: admin, "Accept-API-Version": "protocol=1.0,resource=1.0" };
            const path = `${realmUrl}/realm-config/services/baseurl`;
            const original = await request.get(path, { headers });
            expect([200, 404]).toContain(original.status());
            const data = { source: "FIXED_VALUE", fixedValue: secureOrigin };
            const updated = original.ok() ? await request.put(path, { headers, data: { ...await original.json(), ...data } })
                : await request.post(`${path}?_action=create`, { headers, data });
            expect(updated.ok(), await updated.text()).toBeTruthy();
            try {
                const code = await startDeviceAuthorization(request, clientId, oauthUrl);
                await page.goto(`${OPENAM_BASE}/oauth2/device/user`);
                const field = page.locator("#deviceUserCode");
                await expect(field).toBeVisible();
                expect(new URL(page.url()).protocol).toBe("http:");
                const submitted = await submitUserCodeForm(page, code.user_code);
                expect(await submitted.headerValues("set-cookie")).not.toEqual(expect.arrayContaining([
                    expect.stringMatching(/^__Host-am-device-flow-/)
                ]));
                await submitXuiLogin(page, username, PASSWORD);
                await expect(field).toHaveValue(code.user_code);
                expect(new URL(page.url()).origin).toBe(secureOrigin);
                expect((await page.context().cookies()).some(cookie =>
                    cookie.name.startsWith("__Host-am-device-flow-") && cookie.secure && cookie.httpOnly)).toBeTruthy();
                await expectStillPending(request, code.device_code, "the restored code awaits confirmation",
                    clientId, oauthUrl, OIDC_CLIENT_SECRET);
                await page.locator('button[type="submit"]').click();
                await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
                expect((await pollForTokens(request, code.device_code, clientId, oauthUrl, OIDC_CLIENT_SECRET)).ok()).toBeTruthy();
            } finally {
                const restored = original.ok() ? await request.put(path, { headers, data: await original.json() })
                    : await request.delete(path, { headers });
                expect(restored.ok(), await restored.text()).toBeTruthy();
            }
        });

        for (const sessionRealm of ["child", "root", "signed-out"]) {
            test(`A configured shared Verification URL accepts a child code from a ${sessionRealm} session`,
                async ({ page, request }) => {
                    const path = "/oauth2/device/user?realm=%2F&ui_locales=en";
                    const shared = sharedBase + path;
                    const provider = `${realmUrl}/realm-config/services/oauth-oidc`;
                    const headers = { iPlanetDirectoryPro: admin, "Accept-API-Version": "protocol=1.0,resource=1.0" };
                    const original = await (await request.get(provider, { headers })).json();
                    const config = { ...original, deviceCodeConfig: { ...original.deviceCodeConfig, verificationUrl: shared } };
                    expect((await request.put(provider, { headers, data: config })).ok()).toBeTruthy();
                    try {
                        const code = await startDeviceAuthorization(request, clientId, oauthUrl);
                        expect(code.verification_uri).toBe(shared);
                        if (sessionRealm === "signed-out") {
                            const first = await request.get(shared, { maxRedirects: 0 });
                            expect(first.status()).toBe(303);
                            const login = new URL(first.headers().location);
                            expect(login.origin + login.pathname).toBe(`${formBase}/UI/Login`);
                            await page.goto(shared);
                            await submitXuiLogin(page, USERNAME, PASSWORD);
                        } else {
                            const login = new URL(`${formBase}/UI/Login`);
                            const landing = new URL(`${formBase}/isAlive.jsp`);
                            login.searchParams.set("realm", sessionRealm === "child" ? `/${realm}` : "/");
                            login.searchParams.set("goto", landing.pathname);
                            await page.goto(login.href);
                            await submitXuiLogin(page, sessionRealm === "child" ? username : USERNAME, PASSWORD);
                            await expect(page).toHaveURL(landing.href, { timeout: 30_000 });
                            const initial = await page.request.get(shared, { maxRedirects: 0 });
                            expect(initial.status(), "the existing session opens the code form").toBe(200);
                            await page.goto(shared, { waitUntil: "commit" });
                        }
                        await expect(page).toHaveURL(formBase + path, { timeout: 30_000 });
                        await expect(page.locator("#deviceUserCode")).toBeVisible();
                        const submitted = await submitUserCodeForm(page, code.user_code);
                        if (sessionRealm !== "child") {
                            expect(submitted.status()).toBe(303);
                            expect(new URL(submitted.headers().location).searchParams.get("realm")).toBe(`/${realm}`);
                            await expectStillPending(request, code.device_code, "child login is required",
                                clientId, oauthUrl, OIDC_CLIENT_SECRET);
                            const switchRealm = page.getByRole("link", { name: "Log in to new site" });
                            await expect(switchRealm.or(page.locator("#idToken1")).first()).toBeVisible({ timeout: 30_000 });
                            if (await switchRealm.isVisible()) await switchRealm.click();
                            await submitXuiLogin(page, username, PASSWORD);
                            await expect(page.locator("#deviceUserCode")).toHaveValue(code.user_code);
                            await page.locator('button[type="submit"]').click();
                        }
                        await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
                        expect((await pollForTokens(request, code.device_code, clientId, oauthUrl, OIDC_CLIENT_SECRET)).ok()).toBeTruthy();
                    } finally {
                        const restored = await request.put(provider, { headers, data: original });
                        expect(restored.ok(), "restore the shared verification URL: " + restored.status()).toBeTruthy();
                    }
                });
        }

        async function expectDeviceAcr(request, deviceCode) {
            const exchange = await pollForTokens(request, deviceCode, clientId, oauthUrl, OIDC_CLIENT_SECRET);
            expect(exchange.ok(), `exchange approved device code: ${exchange.status()}`).toBeTruthy();
            const { id_token } = await exchange.json();
            const claims = JSON.parse(Buffer.from(id_token.split(".")[1], "base64url").toString("utf8"));
            expect(claims.acr).toBe("device");
        }

        test("The issued URI selects the mapped chain at the first login", async ({ page, request }) => {
            const code = await startDeviceAuthorization(request, clientId, oauthUrl, { acr_values: "device", scope: "openid" });
            const redirect = page.waitForResponse(r => r.url() === code.verification_uri && r.status() === 303);
            await page.goto(code.verification_uri);
            expect(new URL((await redirect).headers().location).searchParams.get("service")).toBe(chain);
            await submitXuiLogin(page, username, PASSWORD);
            await submitUserCodeForm(page, code.user_code);
            await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
            await expectDeviceAcr(request, code.device_code);
        });

        async function submitCodeFromBookmark(page, request) {
            const code = await startDeviceAuthorization(request, clientId, oauthUrl, { acr_values: "device", scope: "openid" });
            // The generic address used by a bookmark has no hint about the chain for this particular code.
            const bookmark = new URL(code.verification_uri);
            bookmark.searchParams.delete("acr_values");
            await page.goto(bookmark.href);
            await submitXuiLogin(page, username, PASSWORD);
            const submission = await submitUserCodeForm(page, code.user_code);
            return { code, login: new URL(submission.headers().location), submission };
        }

        test("A mapped chain resumes the submitted code after authentication", async ({ page, request }) => {
            const { code, login, submission } = await submitCodeFromBookmark(page, request);
            expect(login.searchParams.get("service")).toBe(chain);
            const returnAddress = login.searchParams.get("goto");
            expect(returnAddress).not.toContain(code.user_code);
            await expectStillPending(request, code.device_code, "the mapped login is pending", clientId, oauthUrl, OIDC_CLIENT_SECRET);

            // A second browser has the URL but no cookie binding it to this verification.
            const copied = await request.get(returnAddress, { maxRedirects: 0 });
            expect(copied.status()).toBe(303);
            expect(new URL(copied.headers().location).searchParams.has("device_flow")).toBeFalsy();

            const returned = page.waitForResponse(r => r.url() === returnAddress && r.request().method() === "GET");
            await submitXuiLogin(page, username, PASSWORD);
            const confirmationForm = await returned;
            expect(confirmationForm.status()).toBe(200);
            await expect(page.locator("#deviceUserCode")).toHaveValue(code.user_code);
            await expectStillPending(request, code.device_code, "return from login is read-only", clientId, oauthUrl, OIDC_CLIENT_SECRET);
            const confirmed = page.waitForResponse(r => r.url() === returnAddress && r.request().method() === "POST");
            await page.locator('button[type="submit"]').click();
            const responses = [submission, confirmationForm, await confirmed];
            // On a two-node site, the test proxy identifies the upstream in this response header.
            const nodeHeader = process.env.OPENAM_CLUSTER_NODE_HEADER;
            if (nodeHeader) {
                const [start, resume, finish] = await Promise.all(responses.map(r => r.headerValue(nodeHeader)));
                expect(start).toBeTruthy();
                expect(resume).toBeTruthy();
                expect(resume).not.toBe(start);
                expect(finish).toBe(start);
            }
            await expectDeviceAcr(request, code.device_code);
        });

        test("A lost verification continuation lets the user submit a new device code", async ({ page, context, request }) => {
            const { code } = await submitCodeFromBookmark(page, request);
            await submitXuiLogin(page, username, PASSWORD);
            await expect(page.locator("#deviceUserCode")).toHaveValue(code.user_code);
            const confirmation = new URL(page.url());
            expect(confirmation.searchParams.has("device_flow")).toBeTruthy();

            // Keep the SSO and CSRF cookies while losing the pending verification.
            await context.clearCookies({ name: /^(?:JSESSIONID|(?:__Host-)?am-device-flow-.*)$/ });
            await page.locator('button[type="submit"]').click();
            await expect(page).toHaveURL(url => !url.searchParams.has("device_flow"));
            await expect(page.locator("#deviceUserCode")).toHaveValue("");
            await expectStillPending(request, code.device_code, "the stale confirmation must leave the device pending",
                clientId, oauthUrl, OIDC_CLIENT_SECRET);

            const next = await startDeviceAuthorization(request, clientId, oauthUrl, { acr_values: "device", scope: "openid" });
            await submitUserCodeForm(page, next.user_code);
            await expectDeviceAcr(request, next.device_code);
        });

        test("A replacement session can confirm the saved code after forced mapped login", async ({ page, context, request }) => {
            const { code } = await submitCodeFromBookmark(page, request);
            await submitXuiLogin(page, username, PASSWORD);
            await expect(page.locator("#deviceUserCode")).toHaveValue(code.user_code);

            const otherTab = await context.newPage();
            await otherTab.goto(`${OPENAM_BASE}/XUI/#logout/`);
            await otherTab.waitForURL(url => /^#(loggedOut|login)/.test(url.hash));
            const landing = `${OPENAM_BASE}/isAlive.jsp`;
            await otherTab.goto(`${OPENAM_BASE}/UI/Login?realm=/${realm}&goto=${encodeURIComponent(landing)}`);
            await submitXuiLogin(otherTab, username, PASSWORD);
            await otherTab.waitForURL(landing);

            const [confirmation] = await Promise.all([
                page.waitForResponse(r => r.request().method() === "POST" && r.url().includes("/device/user")),
                page.locator('button[type="submit"]').click(),
            ]);
            expect(confirmation.status()).toBe(303);
            const login = new URL(confirmation.headers().location);
            expect(login.searchParams.get("ForceAuth")).toBe("true");
            expect(login.searchParams.get("service")).toBe(chain);
            await submitXuiLogin(page, username, PASSWORD);
            await expect(page.locator("#deviceUserCode")).toHaveValue(code.user_code);
            await expectStillPending(request, code.device_code, "the replacement session must confirm", clientId, oauthUrl, OIDC_CLIENT_SECRET);
            await page.locator('button[type="submit"]').click();
            await expect(page.getByRole("heading", { name: "Done!" })).toBeVisible();
            await expectDeviceAcr(request, code.device_code);
        });

        for (const [result, useMappedChain] of [["returns the default chain", false], ["honors the ACR", true]]) {
            test(`A custom login that ${result}`, async ({ page, request }) => {
                const provider = `${realmUrl}/realm-config/services/oauth-oidc`;
                const headers = { iPlanetDirectoryPro: admin, "Accept-API-Version": "protocol=1.0,resource=1.0" };
                const settings = await request.get(provider, { headers });
                expect(settings.ok(), "read the realm's login configuration").toBeTruthy();
                const original = await settings.json();
                const template = `${OPENAM_BASE}/UI/Login?realm=/${realm}&goto=\${goto}`
                    + (useMappedChain ? `<#if (acrValues!"") == "device">&service=${chain}</#if>` : "");
                const config = {
                    ...original,
                    advancedOAuth2Config: { ...original.advancedOAuth2Config, customLoginUrlTemplate: template },
                };
                const updated = await request.put(provider, { headers, data: config });
                expect(updated.ok(), `configure custom login: ${await updated.text()}`).toBeTruthy();
                try {
                    const { code, login } = await submitCodeFromBookmark(page, request);
                    expect(login.searchParams.get("service")).toBe(useMappedChain ? chain : null);
                    if (useMappedChain) {
                        await submitXuiLogin(page, username, PASSWORD);
                        await expect(page.locator("#deviceUserCode")).toHaveValue(code.user_code);
                        await expectStillPending(request, code.device_code, "confirmation is required", clientId, oauthUrl, OIDC_CLIENT_SECRET);
                        await page.locator('button[type="submit"]').click();
                        await expectDeviceAcr(request, code.device_code);
                    } else {
                        await expect(page.getByRole("alert")).toContainText(/sign in.*required authentication method \(device\)/i);
                        await expect(page.locator("#deviceUserCode")).toHaveCount(0);
                        await expectStillPending(request, code.device_code, "the default chain cannot approve the device", clientId, oauthUrl, OIDC_CLIENT_SECRET);
                    }
                } finally {
                    const restored = await request.put(provider, { headers, data: original });
                    expect(restored.ok(), "restore the realm's login configuration").toBeTruthy();
                }
            });
        }
    });

    /**
     * The dev guide's curl example repeats the user code in the query string and in the body. Refusing a
     * request that carries two different codes must not refuse one that carries the same code twice.
     */
    test("The documented direct post, with the user code in both the query string and the body, still works",
        async ({ request }) => {
            const { user_code, device_code } = await startDeviceAuthorization(request);
            const sessionToken = await getAuthToken(request, USERNAME, PASSWORD);

            const response = await request.post(
                `${OPENAM_BASE}/oauth2/realms/${REALM}/device/user?user_code=${encodeURIComponent(user_code)}`, {
                    form: { user_code, csrf: sessionToken },
                    headers: { "iPlanetDirectoryPro": sessionToken },
                    maxRedirects: 0,
                });
            expect(response.ok(), `documented direct submission failed: ${response.status()}`).toBeTruthy();

            const tokens = await pollForTokens(request, device_code);
            expect(tokens.ok(), `expected tokens after the documented submission: ${tokens.status()}`).toBeTruthy();
            expect(await tokens.json()).toHaveProperty("access_token");
        });
});
