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

async function installLoginProbe(page, {
    stage,
    waitTime = "240000",
    beforeAuth
} = {}) {
    let installed = false;
    let requirements;

    await page.route(
        url => url.pathname.endsWith("/authenticate"),
        async route => {
            if (route.request().method() !== "POST") {
                await route.continue();
                return;
            }

            if (!installed) {
                installed = true;

                await page.evaluate(() => {
                    const ui = window.require(
                        "org/forgerock/commons/ui/common/util/UIUtils"
                    );
                    const view = window.require("LoginView");
                    const handlebars = window.require("handlebars");
                    const events = window.require(
                        "org/forgerock/commons/ui/common/main/EventManager"
                    );
                    const constants = window.require(
                        "org/forgerock/commons/ui/common/util/Constants"
                    );

                    const state = window.loginProbe = {
                        loads: [],
                        compiles: [],
                        completed: [],
                        renders: 0,
                        settlements: [],
                        polls: 0
                    };

                    events.registerListener(
                        constants.EVENT_LOGIN_REQUEST,
                        event => {
                            if (event && event.suppressSpinner) {
                                state.polls++;
                            }
                        }
                    );

                    const preload = ui.preloadPartial;
                    ui.preloadPartial = function (url) {
                        state.loads.push(url);
                        const result = preload.apply(this, arguments);
                        result.always(() => state.completed.push(url));
                        return result;
                    };

                    const compile = ui.compileTemplate;
                    ui.compileTemplate = function (url) {
                        if (url && (
                            url.startsWith("templates/openam/authn/") ||
                            url === "templates/openam/RESTLoginTemplate.html"
                        )) {
                            state.compiles.push({
                                url,
                                registered: Object.keys(handlebars.partials)
                            });
                        }

                        const result = compile.apply(this, arguments);
                        result.always(() => state.completed.push(url));
                        return result;
                    };

                    const render = view.renderForm;

                    view.renderForm = function () {
                        state.renders++;
                        state.startedAt = Date.now();

                        const result = render.apply(this, arguments);

                        result.always(() => {
                            state.settlements.push(result.state());
                        });
                        return result;
                    };
                });

                if (beforeAuth) {
                    await beforeAuth(page);
                }
            }

            if (!stage) {
                await route.continue();
                return;
            }

            if (!requirements) {
                const response = await route.fetch();
                const body = await response.json();

                requirements = {
                    ...body,
                    stage,
                    callbacks: [{
                        type: "PollingWaitCallback",
                        output: [{ name: "waitTime", value: waitTime }]
                    }]
                };
            }

            await route.fulfill({
                status: 200,
                json: requirements
            });
        }
    );
}

async function waitForDependency(page, name, genericOnly = false) {
    await page.waitForFunction(({ name, genericOnly }) => {
        const state = window.loginProbe;

        return state && state.renders > 0 && (
            state.loads.includes(`partials/login/_${name}.html`) ||
            state.compiles.some(item =>
                !genericOnly ||
                item.url === "templates/openam/RESTLoginTemplate.html"
            )
        );
    }, { name, genericOnly });
}

async function assertRegisteredBeforeCompile(page, name, genericOnly = false) {
    const records = await page.evaluate(
        () => window.loginProbe.compiles
    );

    const relevant = records.filter(item =>
        !genericOnly ||
        item.url === "templates/openam/RESTLoginTemplate.html"
    );

    expect(relevant.length).toBeGreaterThan(0);

    for (const record of relevant) {
        expect(record.registered).toContain(`login/_${name}`);
    }
}

async function missingStage(page, stage) {
    await page.route(
        url => url.pathname.endsWith(`${AUTHN}${stage}.html`),
        route => route.fulfill({ status: 404, body: "" })
    );
}

async function expectLoginForm(page) {
    const form = page.locator("#content form.login");

    await expect(form).toHaveCount(1);
    await expect(form).toHaveAttribute("data-stage", "DataStore1");
    await expect(page.locator(XUI_LOGIN.usernameInput)).toBeVisible();
    await expect(page.locator(XUI_LOGIN.passwordInput)).toBeVisible();
    await expect(form.locator("[name=loginRemember]")).toBeVisible();
    await expect(form.locator("[type=submit]").first()).toBeVisible();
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

for (const [template, name, generic] of [
    ["stage", "RememberLogin", false],
    ["generic", "Password", true]
]) {
    test(`renders ${template} after ${name} is registered`, async ({ page }) => {
        const held = await holdResource(page, `${PARTIALS}_${name}.html`);

        await installLoginProbe(page);

        if (generic) {
            await missingStage(page, "DataStore1");
        }

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await held.started;
            await waitForDependency(page, name);

            expect(await page.evaluate(
                () => window.loginProbe.compiles
            )).toEqual([]);

            held.release();

            await expectLoginForm(page);
            await assertRegisteredBeforeCompile(page, name);
            expect(held.requests).toBe(1);

            if (generic) {
                await expect(page.locator("#content form.login"))
                    .toHaveAttribute("autocomplete", "off");

                await assertRegisteredBeforeCompile(page, name, true);
            }
        } finally {
            held.release();
        }
    });
}

test("renders polling without unrelated login partials", async ({ page }) => {
    const polling = await holdResource(page, `${PARTIALS}_PollingWait.html`);
    const unrelated = await holdResource(page, `${PARTIALS}_SelfService.html`);

    await installLoginProbe(page, { stage: "AuthenticatorPush3" });

    try {
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await Promise.all([polling.started, unrelated.started]);
        await waitForDependency(page, "PollingWait");

        expect(await page.evaluate(
            () => window.loginProbe.compiles
        )).toEqual([]);

        polling.release();

        await expect(page.locator(".awaiting-response")).toBeVisible();
        await assertRegisteredBeforeCompile(page, "PollingWait");

        expect(polling.requests).toBe(1);
        expect(unrelated.requests).toBe(1);
    } finally {
        polling.release();
        unrelated.release();
    }
});

test("waits for additional generic template dependencies", async ({ page }) => {
    const held = await holdResource(page, `${PARTIALS}_SelfService.html`);

    await installLoginProbe(page, { stage: "AuthenticatorPush3" });
    await missingStage(page, "AuthenticatorPush3");

    try {
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await held.started;
        await waitForDependency(page, "SelfService", true);

        const compiles = await page.evaluate(
            () => window.loginProbe.compiles
        );

        expect(compiles.some(item =>
            item.url === "templates/openam/RESTLoginTemplate.html"
        )).toBe(false);

        held.release();

        await expect(page.locator("#content form.login")).toBeVisible();
        await assertRegisteredBeforeCompile(page, "SelfService", true);
    } finally {
        held.release();
    }
});
