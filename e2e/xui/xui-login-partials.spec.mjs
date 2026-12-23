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

import { test, expect } from "@playwright/test";
import { OPENAM_BASE, XUI_LOGIN } from "../common/openam-commons.mjs";

const LOGIN = `${OPENAM_BASE}/XUI/#login/`;
const PARTIALS = "/XUI/partials/login/";
const AUTHN = "/XUI/templates/openam/authn/";
const GENERIC = "/XUI/templates/openam/RESTLoginTemplate.html";
const BASE = "/XUI/templates/common/LoginBaseTemplate.html";
const FAILURE = "/XUI/templates/openam/ReturnToLoginTemplate.html";

async function holdResource(page, suffix) {
    let signal;
    let release;
    let requests = 0;

    const started = new Promise(resolve => {
        signal = resolve;
    });
    const released = new Promise(resolve => {
        release = resolve;
    });

    await page.route(url => url.pathname.endsWith(suffix), async route => {
        requests++;

        if (requests > 1) {
            await route.continue();
            return;
        }

        signal();
        const status = await released;

        if (status !== undefined) {
            await route.fulfill({ status, body: "" });
        } else {
            await route.continue();
        }
    });

    return {
        started,
        release,
        get requests() {
            return requests;
        }
    };
}

test("shares pending login partial requests", async ({ page }) => {
    const held = await holdResource(page, `${PARTIALS}_Choice.html`);

    try {
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await held.started;

        await page.evaluate(() => {
            const ui = window.require(
                "org/forgerock/commons/ui/common/util/UIUtils"
            );
            const url = "partials/login/_Choice.html";

            window.choiceLoads = Promise.all([
                ui.preloadPartial(url),
                ui.preloadPartial(url)
            ]);
        });

        await expect(page.locator(XUI_LOGIN.usernameInput)).toBeVisible();

        held.release();
        await page.evaluate(() => window.choiceLoads);

        expect(held.requests).toBe(1);
        expect(await page.evaluate(() =>
            Boolean(window.require("handlebars").partials["login/_Choice"])
        )).toBe(true);
    } finally {
        held.release();
    }
});
