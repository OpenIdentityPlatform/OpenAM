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

import { execFile } from "node:child_process";
import { randomUUID } from "node:crypto";
import { promisify } from "node:util";
import { expect, test } from "@playwright/test";
import { ADMIN_PASS, ADMIN_USER, OPENAM_BASE } from "../common/openam-commons.mjs";

const exec = promisify(execFile);
const CONTAINER = process.env.OPENAM_ACTIVITY_CACHE_CONTAINER;
const USERS_URL = `${OPENAM_BASE}/json/realms/root/users`;
const CACHE_TTL_MS = 120_000;
const REQUEST_TIMEOUT_MS = 30_000;

function userHeaders(adminToken) {
    return {
        "Accept-API-Version": "resource=3.0,protocol=2.1",
        "Content-Type": "application/json",
        iPlanetDirectoryPro: adminToken,
    };
}

function authenticate(username, password) {
    // Fetch has no cookie jar, so each request authenticates using only these credentials.
    return fetch(`${OPENAM_BASE}/json/realms/root/authenticate`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
            "X-OpenAM-Username": username,
            "X-OpenAM-Password": password,
        },
        redirect: "manual",
        signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
}

async function authenticateAdmin() {
    const response = await authenticate(ADMIN_USER, ADMIN_PASS);
    expect(response.status, "administrator authentication failed").toBe(200);
    const { tokenId } = await response.json();
    expect(tokenId).toEqual(expect.stringMatching(/\S/));
    return tokenId;
}

test("a reactivated LDAP user authenticates immediately after a profile update", async ({ request }) => {
    test.skip(!CONTAINER, "Use e2e/idrepo/run.sh to start an isolated OpenAM instance");
    test.setTimeout(360_000);

    const username = `activity-${randomUUID()}`;
    const password = randomUUID();
    const adminToken = await authenticateAdmin();

    const created = await request.post(`${USERS_URL}?_action=create`, {
        headers: userHeaders(adminToken),
        data: { username, userpassword: password, sn: username, cn: username, inetUserStatus: "Inactive" },
        timeout: REQUEST_TIMEOUT_MS,
    });
    expect(created.status(), "the inactive user could not be created").toBe(201);

    // Exclude this user from LDAP change notifications so the profile update must invalidate the cache.
    const filter = `(&(objectclass=*)(!(ou:dn:=services))(!(ou:dn:=tokens))(!(uid=${username})))`;
    const datastoreUpdate = await request.post(`${OPENAM_BASE}/ssoadm.jsp?cmd=update-datastore&submit=`, {
        headers: { Cookie: `iPlanetDirectoryPro=${adminToken}` },
        form: { realm: "/", name: "embedded", attributevalues: `sun-idrepo-ldapv3-config-psearch-filter=${filter}` },
        maxRedirects: 0,
        timeout: REQUEST_TIMEOUT_MS,
    });
    expect(datastoreUpdate.status(), "the embedded datastore update failed").toBe(200);
    expect(await datastoreUpdate.text()).toContain("Datastore profile was updated.");

    await exec("docker", ["restart", CONTAINER], { timeout: 120_000 });
    await expect.poll(async () => {
        const { stdout } = await exec("docker", ["inspect", "--format", "{{.State.Health.Status}}", CONTAINER]);
        return stdout.trim();
    }, { timeout: 180_000 }).toBe("healthy");

    const freshAdminToken = await authenticateAdmin();

    const started = performance.now();
    const inactive = await authenticate(username, password);
    expect(inactive.status).toBe(401);
    expect((await inactive.json()).message).toBe("User not Active");

    const updated = await request.put(`${USERS_URL}/${username.toUpperCase()}`, {
        headers: { ...userHeaders(freshAdminToken), "If-Match": "*" },
        data: { inetUserStatus: "Active" },
        timeout: REQUEST_TIMEOUT_MS,
    });
    expect(updated.status(), "the existing user profile could not be reactivated").toBe(200);

    const active = await authenticate(username, password);
    expect(active.status, "the reactivated user was refused authentication").toBe(200);
    expect((await active.json()).tokenId).toEqual(expect.stringMatching(/\S/));
    expect(performance.now() - started, "the activity cache entry may have expired").toBeLessThan(CACHE_TTL_MS);
});
