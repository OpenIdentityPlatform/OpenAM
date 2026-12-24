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
    beforeAuth,
    beforePoll
} = {}) {
    let installed = false;
    let initialRequirements;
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
                                if (!state.polls) {
                                    state.firstPollAt = Date.now();
                                }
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
                    ui.compileTemplate = function (url, data) {
                        // UIUtils uses null data to fetch raw source without compiling it.
                        if (data !== null && url && (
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

                        // Observe the timestamp at renderForm entry. Two consecutive reads of a
                        // running Playwright clock can differ by a millisecond.
                        const now = Date.now;
                        let result;
                        Date.now = () => {
                            Date.now = now;
                            state.startedAt = now();
                            return state.startedAt;
                        };
                        try {
                            result = render.apply(this, arguments);
                        } finally {
                            Date.now = now;
                        }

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
                initialRequirements = await response.json();

                requirements = {
                    ...initialRequirements,
                    stage,
                    callbacks: [{
                        type: "PollingWaitCallback",
                        output: [{ name: "waitTime", value: waitTime }]
                    }]
                };
            } else if (beforePoll) {
                const response = await beforePoll(route.request(), initialRequirements);
                if (response) {
                    await route.fulfill(response);
                    return;
                }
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
            } else {
                const templates = await page.evaluate(() =>
                    window.loginProbe.compiles.map(item => item.url)
                );

                expect(templates).toContain("templates/openam/authn/DataStore1.html");
                expect(templates).not.toContain("templates/openam/RESTLoginTemplate.html");
            }
        } finally {
            held.release();
        }
    });
}

for (const generic of [false, true]) {
    test(`ignores a failed partial omitted by the themed ${generic ? "generic" : "stage"} template`,
        async ({ page }) => {
            const theme = "themes/example/";
            const selected = generic ? GENERIC : `${AUTHN}DataStore1.html`;
            const failed = [];

            await page.route(url => url.pathname.endsWith("/partials/login/_RememberLogin.html"),
                async route => {
                    failed.push(new URL(route.request().url()).pathname);
                    await route.fulfill({ status: 503, body: "" });
                });
            await page.route(url => url.pathname.endsWith(selected.replace("/XUI/", `/XUI/${theme}`)),
                async route => {
                    const url = route.request().url().replace(theme, "");
                    const response = await route.fetch({ url });
                    const body = (await response.text()).replace("{{> login/_RememberLogin }}", "");
                    await route.fulfill({ response, body });
                });
            if (generic) {
                await page.route(url => url.pathname.endsWith("/templates/openam/authn/DataStore1.html"),
                    route => route.fulfill({ status: 404, body: "" }));
            }
            await installLoginProbe(page, {
                beforeAuth: async page => {
                    const failedToLoad = await page.evaluate(theme => {
                        const common = name => window.require("org/forgerock/commons/ui/common/" + name);
                        common("main/Configuration").globalData.theme.path = theme;
                        return common("util/UIUtils").preloadPartial("partials/login/_RememberLogin.html")
                            .then(() => false, () => true);
                    }, theme);
                    expect(failedToLoad).toBe(true);
                }
            });

            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            const form = page.locator("#content form.login");
            await expect(form).toHaveAttribute("data-stage", "DataStore1");
            await expect(page.locator(XUI_LOGIN.usernameInput)).toBeVisible();
            await expect(page.locator(XUI_LOGIN.passwordInput)).toBeVisible();
            await expect(form.locator("[name=loginRemember]")).toHaveCount(0);
            await expect(form.locator("[type=submit]").first()).toBeVisible();
            await assertRegisteredBeforeCompile(page, "Password", generic);
            expect(failed.some(path => path.includes(theme))).toBe(true);
            expect(failed.some(path => !path.includes(theme))).toBe(true);
        });
}

for (const generic of [false, true]) {
    test(`shares a pending form partial required by the ${generic ? "generic" : "stage"} login template`,
        async ({ page }) => {
            const url = "partials/form/_AutoCompleteOffFix.html";
            const held = await holdResource(page, `/XUI/${url}`);
            await page.route(url => url.pathname.endsWith(`${AUTHN}DataStore1.html`) || url.pathname.endsWith(GENERIC),
                async route => {
                    const response = await route.fetch();
                    const body = (await response.text()).replace('<fieldset class="row">',
                        '<fieldset class="row">{{> form/_AutoCompleteOffFix }}');
                    await route.fulfill({ response, body });
                });
            if (generic) {
                await missingStage(page, "DataStore1");
            }
            await installLoginProbe(page);

            try {
                await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
                await held.started;
                await page.waitForFunction(url => {
                    const probe = window.loginProbe;
                    return probe && (probe.loads.includes(url) || probe.compiles.length || probe.settlements.length);
                }, url);
                expect(await page.evaluate(() => window.loginProbe.compiles)).toEqual([]);
                await expect(page).toHaveURL(LOGIN);
                held.release();

                await expectLoginForm(page);
                await expect(page.locator("form.login #badFireFoxBad")).toHaveCount(1);
                const records = await page.evaluate(() => window.loginProbe.compiles);
                expect(records[0].url).toBe(generic
                    ? "templates/openam/RESTLoginTemplate.html" : "templates/openam/authn/DataStore1.html");
                for (const record of records) {
                    expect(record.registered).toContain("form/_AutoCompleteOffFix");
                }
                expect(held.requests).toBe(1);
            } finally {
                held.release();
            }
        });
}

test("lets other views retry a failed shared preload while login is pending", async ({ page }) => {
    const held = await holdResource(page, "/XUI/partials/form/_AutoCompleteOffFix.html");
    const stage = await holdResource(page, `${AUTHN}DataStore1.html`);
    try {
        const failed = page.waitForResponse(response =>
            response.url().includes("/partials/form/_AutoCompleteOffFix.html") && response.status() === 503
        );
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await Promise.all([held.started, stage.started]);
        held.release(503);
        await failed;
        await page.waitForFunction(() => window.require("jquery").active === 1);
        await page.evaluate(() => window.require("org/forgerock/commons/ui/common/util/UIUtils")
            .preloadPartial("partials/form/_AutoCompleteOffFix.html"));
        expect(held.requests).toBe(2);
        stage.release();
        await expectLoginForm(page);
    } finally {
        held.release();
        stage.release();
    }
});

for (const parent of ["stage", "generic", "callback"]) {
    test(`waits for nested partials in a themed ${parent} template`, async ({ page }) => {
        const held = await holdResource(page, `${PARTIALS}_RememberLogin.html`);
        const unused = await holdResource(page, `${PARTIALS}_Choice.html`);
        const callback = parent === "callback";
        const generic = parent === "generic";
        const partial = callback ? "Password" : "SelfService";
        const condition = callback ? "id" : "showRememberLogin";

        await page.route(url => url.pathname.endsWith(`${AUTHN}DataStore1.html`) || url.pathname.endsWith(GENERIC),
            async route => {
                const response = await route.fetch();
                const body = (await response.text()).replace("{{> login/_RememberLogin }}", "");
                await route.fulfill({ response, body });
            });
        if (generic) {
            await missingStage(page, "DataStore1");
        }
        await page.route(url => url.pathname.endsWith(`${PARTIALS}_${partial}.html`), async route => {
            const response = await route.fetch();
            const nested = `{{#if ${condition}}}{{> login/_RememberLogin }}{{else}}{{> login/_Choice }}{{/if}}`;
            await route.fulfill({ response, body: nested + await response.text() });
        });
        await installLoginProbe(page);

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await Promise.all([held.started, unused.started]);
            await waitForDependency(page, "RememberLogin", generic);
            expect(await page.evaluate(() => window.loginProbe.compiles)).toEqual([]);
            held.release();

            await expectLoginForm(page);
            await assertRegisteredBeforeCompile(page, "RememberLogin", generic);
            expect(await page.evaluate(() => window.loginProbe.loads)).not.toContain("partials/login/_Choice.html");
            expect(held.requests).toBe(1);
            if (!generic) {
                expect(await page.evaluate(() => window.loginProbe.compiles.map(item => item.url)))
                    .not.toContain("templates/openam/RESTLoginTemplate.html");
            }
        } finally {
            held.release();
            unused.release();
        }
    });
}

test("keeps the original render deadline while discovering nested partials", async ({ page }) => {
    await page.clock.install();
    const stage = await holdResource(page, `${AUTHN}DataStore1.html`);
    const nested = await holdResource(page, `${PARTIALS}_Choice.html`);
    await page.route(url => url.pathname.endsWith(`${PARTIALS}_SelfService.html`),
        route => route.fulfill({ body: "{{#if showRememberLogin}}{{> login/_Choice }}{{/if}}" }));
    await installLoginProbe(page);

    try {
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await Promise.all([stage.started, nested.started]);
        await page.clock.fastForward(10000);
        stage.release();
        await waitForDependency(page, "Choice");
        await advanceToTimeout(page);
        await expectTimeout(page);

        nested.release();
        await page.waitForFunction(() => window.loginProbe.completed.includes("partials/login/_Choice.html"));
        await page.clock.fastForward(1000);
        await expectTimeout(page);
        await expect(page.locator("form.login")).toHaveCount(0);
    } finally {
        stage.release();
        nested.release();
    }
});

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

for (const early of [false, true]) {
    test(`recovers from ${early ? "early" : "render-time"} partial failure`,
        async ({ page }) => {
            const held = await holdResource(
                page, `${PARTIALS}_RememberLogin.html`
            );

            await installLoginProbe(page, {
                beforeAuth: early ? async page => {
                    await held.started;
                    held.release(503);

                    await page.waitForFunction(() => {
                        const failures =
                            window.require("LoginView")._initialPartialFailures;

                        return failures && Object.keys(failures).some(key =>
                            key.endsWith("partials/login/_RememberLogin.html")
                        );
                    });
                } : undefined
            });

            try {
                await page.goto(`${LOGIN}&locale=en&unknown=discard`, {
                    waitUntil: "domcontentloaded"
                });

                if (!early) {
                    await held.started;
                    await waitForDependency(page, "RememberLogin");
                    held.release(503);
                }

                await expect(page).toHaveURL(/#failedLogin\/&locale=en$/);

                const retry = page.locator("[data-return-to-login-page]");
                await expect(retry).toBeVisible();
                await expect(page.locator("[data-login-render-error]")).toHaveCount(0);

                expect(held.requests).toBe(1);
                expect(await page.evaluate(
                    () => window.loginProbe.settlements
                )).toContain("rejected");

                await retry.click();
                await expectLoginForm(page);

                expect(held.requests).toBe(2);
                expect(await page.evaluate(
                    () => window.loginProbe.settlements
                )).toContain("resolved");
            } finally {
                held.release();
            }
        });
}

for (const scenario of ["partial-success", "partial-failure", "generic"]) {
    test(`ignores stale ${scenario} after navigation`, async ({ page }) => {
        await page.clock.install();

        const suffix = scenario === "generic"
            ? GENERIC : `${PARTIALS}_RememberLogin.html`;

        const held = await holdResource(page, suffix);
        await installLoginProbe(page);

        if (scenario === "generic") {
            await missingStage(page, "DataStore1");
        }

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await held.started;

            if (scenario !== "generic") {
                await waitForDependency(page, "RememberLogin");
            }

            await page.evaluate(() => {
                window.location.hash = "loggedOut/";
            });

            const link = page.locator("[data-return-to-login-page]");
            await expect(link).toBeVisible();

            held.release(scenario === "partial-failure" ? 503 : undefined);

            await page.waitForFunction(suffix =>
                window.loginProbe.settlements.includes("rejected") &&
                window.loginProbe.completed.some(url => url && suffix.endsWith(url)),
                suffix
            );

            await page.clock.fastForward(16000);
            await expect(page).toHaveURL(/#loggedOut\/$/);
            await expect(link).toBeVisible();
            await expect(page.locator("[data-login-render-error]")).toHaveCount(0);
            await expect(page.locator("form.login")).toHaveCount(0);
        } finally {
            held.release();
        }
    });
}

for (const [from, to, phase] of [
    ["login", "login/", "template"],
    ["login/", "login", "requirements"],
    ["login&locale=en", "login/&locale=en", "requirements"],
    ["login/&locale=en", "login&locale=en", "template"]
]) {
    test(`preserves pending ${phase} across #${from} to #${to}`, async ({ page }) => {
        const suffix = phase === "template" ? `${AUTHN}DataStore1.html` : "/authenticate";
        const held = await holdResource(page, suffix);
        try {
            await page.goto(`${OPENAM_BASE}/XUI/#${from}`, { waitUntil: "domcontentloaded" });
            await held.started;
            await page.evaluate(hash => new Promise(resolve => {
                window.addEventListener("hashchange", () => resolve(), { once: true });
                window.location.hash = hash;
            }), to);
            held.release();
            await expectLoginForm(page);
            await expect(page).toHaveURL(`${OPENAM_BASE}/XUI/#${to}`);
            expect(held.requests).toBe(1);
        } finally {
            held.release();
        }
    });
}

for (const [stage, from] of [["DataStore1", "login/"], ["AuthenticatorPush3", "login/"], ["DataStore1", "login"]]) {
    test(`resumes ${stage} after a redirect from #${from} back to the same login route`, async ({ page }) => {
        const polling = stage === "AuthenticatorPush3";
        const held = await holdResource(page, `${AUTHN}${stage}.html`);
        await page.clock.install();
        await installLoginProbe(page, polling ? { stage, waitTime: "10000" } : {});

        try {
            await page.goto(`${OPENAM_BASE}/XUI/#${from}`, { waitUntil: "domcontentloaded" });
            await held.started;
            await page.evaluate(() => {
                window.location.hash = "profile/details";
            });
            await page.waitForFunction(() => window.loginProbe.settlements.includes("rejected"));
            await expect(page).toHaveURL(/#login\/$/);
            held.release();

            if (polling) {
                await expect(page.locator(".awaiting-response")).toBeVisible();
                await page.clock.fastForward(10001);
                await page.waitForFunction(() => window.loginProbe.polls > 0);
                expect(await page.evaluate(() => window.loginProbe.polls)).toBe(1);
            } else {
                await expectLoginForm(page);
            }
            await expect(page.locator("[data-login-render-error]")).toHaveCount(0);
        } finally {
            held.release();
        }
    });
}

test("does not poll after a required partial fails", async ({ page }) => {
    const held = await holdResource(page, `${PARTIALS}_PollingWait.html`);

    await installLoginProbe(page, {
        stage: "AuthenticatorPush3",
        waitTime: "0"
    });

    try {
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await held.started;
        await waitForDependency(page, "PollingWait");

        await page.evaluate(() => new Promise(resolve =>
            requestAnimationFrame(() => requestAnimationFrame(resolve))
        ));

        expect(await page.evaluate(() => window.loginProbe.polls)).toBe(0);

        held.release(503);

        await expect(page).toHaveURL(/#failedLogin\/$/);
        await expect(page.locator("[data-return-to-login-page]")).toBeVisible();

        expect(await page.evaluate(() => window.loginProbe.polls)).toBe(0);
    } finally {
        held.release();
    }
});

test("resumes an active polling loop after a redirect back to login", async ({ page }) => {
    await page.clock.install();
    await installLoginProbe(page, { stage: "AuthenticatorPush3", waitTime: "10000" });
    await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
    await expect(page.locator(".awaiting-response")).toBeVisible();
    await page.clock.fastForward(10001);
    await page.waitForFunction(() => window.loginProbe.settlements.length === 2);

    await page.evaluate(() => {
        window.location.hash = "profile/details";
    });
    await expect(page).toHaveURL(/#login\/$/);
    await expect.poll(() => page.evaluate(() => window.loginProbe.settlements.length)).toBe(3);
    await page.clock.fastForward(10001);
    await expect.poll(() => page.evaluate(() => window.loginProbe.polls)).toBe(2);
});

for (const scenario of ["navigation", "logout", "a new login"]) {
    test(`ignores a submitted poll that returns after ${scenario}`, async ({ page }) => {
        await page.clock.install();
        const newLogin = scenario === "a new login";
        const logout = scenario === "logout";
        let release;
        const held = new Promise(resolve => {
            release = resolve;
        });

        await installLoginProbe(page, {
            stage: "AuthenticatorPush3",
            waitTime: "10000",
            beforePoll: (request, initial) => {
                if (newLogin && request.url().includes("DataStore")) {
                    return { json: initial };
                }
                return held;
            }
        });

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await expect(page.locator(".awaiting-response")).toBeVisible();

            await page.evaluate(() => {
                const service = window.require(
                    "org/forgerock/openam/ui/user/services/AuthNService"
                );
                const call = service.serviceCall;
                service.serviceCall = function (options) {
                    service.serviceCall = call;
                    window.loginProbe.pollOptions = Object.keys(options);
                    return call.apply(this, arguments);
                };
                const submit = service.submitRequirements;
                service.submitRequirements = function () {
                    const result = submit.apply(this, arguments);
                    window.loginProbe.submission = result;
                    return result;
                };
            });

            const submitted = page.waitForRequest(request =>
                request.method() === "POST" &&
                new URL(request.url()).pathname.endsWith("/authenticate")
            );
            await page.clock.fastForward(10001);
            await submitted;
            const pollOptions = await page.evaluate(() => window.loginProbe.pollOptions);
            expect(pollOptions).toContain("suppressSpinner");
            expect(pollOptions).not.toContain("isCurrentPoll");

            const target = newLogin ? "login/&service=DataStore" : logout ? "logout/" : "loggedOut/";
            await page.evaluate(hash => {
                window.location.hash = hash;
            }, target);
            const link = page.locator("[data-return-to-login-page]");
            if (newLogin) {
                await expectLoginForm(page);
            } else {
                await expect(link).toBeVisible();
            }

            release(logout ? {
                status: 401,
                json: {
                    code: 401, reason: "Unauthorized", message: "Poll failed",
                    detail: { failureUrl: `${new URL(LOGIN).pathname}#login/&locale=expired` }
                }
            } : undefined);
            // RESTLoginHelper registered its continuation on this Deferred first.
            const succeeded = await page.evaluate(() => window.loginProbe.submission.then(() => true, () => false));
            expect(succeeded).toBe(!logout);
            await page.clock.fastForward(10001);

            expect(await page.evaluate(() => window.loginProbe.polls)).toBe(1);
            if (newLogin) {
                await expectLoginForm(page);
                expect(await page.evaluate(async () => {
                    const service = window.require("org/forgerock/openam/ui/user/services/AuthNService");
                    return (await service.getRequirements()).stage;
                })).toBe("DataStore1");
                await page.locator(XUI_LOGIN.usernameInput).fill("example");
                await page.locator(XUI_LOGIN.passwordInput).fill("example");
                const next = page.waitForRequest(request =>
                    request.method() === "POST" && new URL(request.url()).pathname.endsWith("/authenticate")
                );
                await page.locator("form.login [type=submit]").first().click();
                expect((await next).postDataJSON().stage).toBe("DataStore1");
            } else {
                await expect(page).toHaveURL(/#loggedOut\/$/);
                await expect(link).toBeVisible();
                await expect(page.locator("form.login")).toHaveCount(0);
            }
        } finally {
            release();
        }
    });
}

for (const phase of ["session lookup", "goto validation"]) {
    for (const outcome of ["success", "failure"]) {
        test(`ignores late poll ${phase} ${outcome} after navigation`, async ({ page }) => {
            await page.clock.install();
            await installLoginProbe(page, { stage: "AuthenticatorPush3", waitTime: "10000" });
            await page.goto(`${LOGIN}&goto=%2Fstart`, { waitUntil: "domcontentloaded" });
            await expect(page.locator(".awaiting-response")).toBeVisible();

            await page.evaluate(phase => {
                const $ = window.require("jquery");
                const user = name => window.require("org/forgerock/openam/ui/user/" + name);
                const main = name => window.require("org/forgerock/commons/ui/common/main/" + name);
                const helper = user("login/RESTLoginHelper");
                const service = user("services/AuthNService");
                const token = user("login/tokens/SessionToken");
                const invoker = main("ServiceInvoker");
                const identity = $.Deferred();
                const gate = $.Deferred();
                const lookup = phase === "session lookup";
                const method = lookup ? "getLoggedUser" : "setSuccessURL";
                const original = helper[method];

                // Navigation can immediately use the same services for an HttpOnly session check.
                const respondOnce = (object, key, response) => {
                    const method = object[key];
                    object[key] = () => {
                        object[key] = method;
                        return response;
                    };
                };
                respondOnce(service, "submitRequirements", $.Deferred().resolve({
                    tokenId: "example", successUrl: "/fallback"
                }));
                respondOnce(token, "get", "example");
                respondOnce(invoker, "restCall", identity);
                respondOnce(user("services/SessionService"), "updateSessionInfo",
                    lookup ? gate : $.Deferred().resolve({ username: "example" }));
                if (!lookup) {
                    respondOnce(user("UserModel"), "fetchById", $.Deferred().resolve({}));
                    respondOnce(service, "validateGotoUrl", gate);
                }

                helper[method] = function () {
                    helper[method] = original;
                    const result = original.apply(this, arguments);
                    window.finishPoll = async outcome => {
                        if (result.state() !== "pending") {
                            throw new Error(`Poll ${phase} completed before release`);
                        }
                        const auth = main("Configuration").globalData.auth;
                        auth.fullLoginURL = "/current";
                        auth.urlParams.goto = "/current";
                        const effects = [];
                        token.remove = () => effects.push("remove token");
                        user("UserModel").fetchById = () => {
                            effects.push("fetch user");
                            return $.Deferred().resolve({});
                        };

                        identity.resolve({ fullLoginURL: "/old" });
                        if (outcome === "success") {
                            gate.resolve({ username: "old", successURL: "/old" });
                        } else {
                            gate.reject();
                        }
                        await Promise.all([identity, result]);
                        return { effects, fullLoginURL: auth.fullLoginURL, goto: auth.urlParams.goto };
                    };
                    return result;
                };
            }, phase);

            await page.clock.fastForward(10001);
            await page.waitForFunction(() => Boolean(window.finishPoll));
            await page.evaluate(() => {
                window.location.hash = "loggedOut/";
            });
            await expect(page.locator("[data-return-to-login-page]")).toBeVisible();

            expect(await page.evaluate(outcome => window.finishPoll(outcome), outcome))
                .toEqual({ effects: [], fullLoginURL: "/current", goto: "/current" });
            await expect(page).toHaveURL(/#loggedOut\/$/);
        });
    }
}

for (const session of ["unchanged", "logged out", "replaced"]) {
    test(`checks the ${session} session for late identity after a successful poll`, async ({ page }) => {
        await page.goto(LOGIN);
        await expectLoginForm(page);

        const locale = await page.evaluate(async session => {
            const $ = window.require("jquery");
            const user = name => window.require("org/forgerock/openam/ui/user/" + name);
            const main = name => window.require("org/forgerock/commons/ui/common/main/" + name);
            const configuration = main("Configuration");
            const router = main("Router");
            const helper = user("login/RESTLoginHelper");
            const model = user("UserModel");
            const store = window.require("store/index").default;
            const actions = window.require("store/actions/creators");
            const info = { username: "example", realm: "/", sessionHandle: "accepted" };
            const identity = $.Deferred();

            user("services/AuthNService").submitRequirements = () => $.Deferred().resolve({
                tokenId: "example", successUrl: "/fallback"
            });
            user("login/tokens/SessionToken").get = () => "example";
            main("ServiceInvoker").restCall = () => identity;
            user("services/SessionService").updateSessionInfo = () => {
                store.dispatch(actions.sessionAddInfo(info));
                return $.Deferred().resolve(info);
            };
            model.fetchById = () => $.Deferred().resolve(model);

            const isCurrentPoll = () => router.getCurrentHash() === "login/";
            await new Promise((resolve, reject) => {
                helper.login({ isCurrentPoll, suppressSpinner: true }, () => {
                    router.navigate("profile/");
                    resolve();
                }, reject);
            });

            configuration.globalData.auth.fullLoginURL = "/login?locale=current";
            if (session === "logged out") {
                configuration.setProperty("loggedUser", null);
            } else if (session === "replaced") {
                // The same UserModel instance represents a different session.
                store.dispatch(actions.sessionAddInfo({ ...info, sessionHandle: "new" }));
            }
            identity.resolve({ fullLoginURL: "/login?locale=accepted" });
            await identity;
            return helper.getSuccessfulLoginUrlParams().locale;
        }, session);

        await expect(page).toHaveURL(/#profile\/$/);
        expect(locale).toBe(session === "unchanged" ? "accepted" : "current");
    });
}

test("preserves polling deadlines and the existing polling form",
    async ({ page }) => {
        await page.clock.install();

        const held = await holdResource(page, `${PARTIALS}_PollingWait.html`);

        await installLoginProbe(page, {
            stage: "AuthenticatorPush3",
            waitTime: "10000"
        });

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await held.started;
            await waitForDependency(page, "PollingWait");

            const startedAt = await page.evaluate(() => window.loginProbe.startedAt);
            await page.clock.fastForward(10001);
            expect(await page.evaluate(() => window.loginProbe.polls)).toBe(0);

            held.release();

            await expect(page.locator(".awaiting-response")).toBeVisible();

            await page.waitForFunction(() =>
                window.loginProbe.polls === 1 &&
                window.loginProbe.renders >= 2
            );

            const firstPollAt = await page.evaluate(() => window.loginProbe.firstPollAt);
            expect(firstPollAt - startedAt).toBeLessThan(15000);

            await page.evaluate(() => {
                window.firstPollingForm = document.querySelector("form.login");
            });

            await page.clock.fastForward(10001);

            await page.waitForFunction(() =>
                window.loginProbe.polls === 2 &&
                window.loginProbe.settlements.length >= 3
            );

            expect(await page.evaluate(() =>
                window.firstPollingForm === document.querySelector("form.login")
            )).toBe(true);
        } finally {
            held.release();
        }
    });

async function openBackgroundLogin(page) {
    await page.evaluate(() => new Promise((resolve, reject) => {
        window.require(["LoginDialog"], dialog => {
            dialog.render();
            resolve();
        }, reject);
    }));
}

test("opens a fresh background dialog for the same polling stage", async ({ page }) => {
    await page.clock.install();
    await installLoginProbe(page, { stage: "AuthenticatorPush3", waitTime: "10000" });
    await page.goto(`${OPENAM_BASE}/XUI/#loggedOut/`, { waitUntil: "domcontentloaded" });
    const link = page.locator("[data-return-to-login-page]");
    await expect(link).toBeVisible();

    await openBackgroundLogin(page);
    const form = page.locator(".login-dialog .awaiting-response");
    await expect(form).toBeVisible();
    await page.evaluate(() => {
        const user = name => window.require("org/forgerock/openam/ui/user/" + name);
        const helper = user("login/RESTLoginHelper");
        const login = helper.login;
        helper.login = (params, success) => {
            helper.login = login;
            // This synthetic success creates no server session for the periodic validator to check.
            const config = window.require("org/forgerock/commons/ui/common/main/Configuration");
            config.globalData.xuiUserSessionValidationEnabled = false;
            success(user("UserModel"));
            user("services/AuthNService").resetProcess();
        };
    });
    await page.clock.fastForward(10001);
    await expect(form).toHaveCount(0);

    await openBackgroundLogin(page);
    await expect(form).toBeVisible();
    await expect(link).toBeVisible();
    await expect(page).toHaveURL(/#loggedOut\/$/);
});

test("retries a failed background partial inside the login dialog", async ({ page }) => {
    const held = await holdResource(page, `${PARTIALS}_RememberLogin.html`);
    await installLoginProbe(page);

    try {
        await page.goto(`${OPENAM_BASE}/XUI/#loggedOut/`, { waitUntil: "domcontentloaded" });
        const link = page.locator("[data-return-to-login-page]");
        await expect(link).toBeVisible();
        await held.started;
        await page.evaluate(() => {
            const common = name => window.require("org/forgerock/commons/ui/common/" + name);
            window.underlyingLink = document.querySelector("[data-return-to-login-page]");
            common("main/EventManager").sendEvent(common("util/Constants").EVENT_SHOW_LOGIN_DIALOG, {});
        });
        await waitForDependency(page, "RememberLogin");
        held.release(503);

        const dialog = page.locator(".login-dialog");
        const panel = dialog.locator("[data-login-render-error]");
        await expect(panel).toBeVisible();
        await expect(panel).not.toContainText("timed out");
        await expect(page).toHaveURL(/#loggedOut\/$/);
        await panel.getByRole("button", { name: "Try again" }).click();

        await expect(dialog.locator("form.login")).toBeVisible();
        await expect(dialog).toHaveCount(1);
        await expect(link).toBeVisible();
        await expect(page).toHaveURL(/#loggedOut\/$/);
        expect(await page.evaluate(() => window.underlyingLink.isConnected)).toBe(true);
        expect(held.requests).toBe(2);
    } finally {
        held.release();
    }
});

test("renders background login without replacing the underlying view",
    async ({ page }) => {
        const held = await holdResource(page, `${PARTIALS}_RememberLogin.html`);

        await installLoginProbe(page);

        try {
            await page.goto(`${OPENAM_BASE}/XUI/#loggedOut/`, {
                waitUntil: "domcontentloaded"
            });

            const link = page.locator("[data-return-to-login-page]");
            await expect(link).toBeVisible();
            await held.started;

            await openBackgroundLogin(page);
            await waitForDependency(page, "RememberLogin");

            await page.evaluate(() => {
                window.location.hash = "sessionExpired/";
            });

            held.release();

            await expect(page.locator(".login-dialog form.login")).toBeVisible();
            await expect(link).toBeVisible();
            expect(held.requests).toBe(1);
        } finally {
            held.release();
        }
    });

async function pauseAtRenderTime(page, elapsed) {
    const startedAt = await page.evaluate(
        () => window.loginProbe.startedAt
    );

    await page.clock.pauseAt(new Date(startedAt + elapsed));
}

async function expectTimeout(page, scope = page) {
    const alert = scope.locator('[data-login-render-error][role="alert"]');

    await expect(alert).toBeVisible();
    await expect(alert).toContainText("Unable to load the login form");
    await expect(alert).toContainText("timed out");

    const retry = alert.getByRole("button", { name: "Try again" });
    await expect(retry).toBeVisible();
    await expect(retry).toBeEnabled();

    expect(await page.evaluate(
        () => window.loginProbe.settlements
    )).toContain("rejected");

    return retry;
}

async function advanceToTimeout(page) {
    await pauseAtRenderTime(page, 14999);

    expect(await page.locator("[data-login-render-error]").count()).toBe(0);

    await page.clock.runFor(1);

    expect(await page.locator("[data-login-render-error]").count()).toBe(1);

    await page.clock.resume();
}

test("renders after a 14-second delay and clears the deadline",
    async ({ page }) => {
        await page.clock.install();

        const held = await holdResource(page, `${PARTIALS}_RememberLogin.html`);

        await installLoginProbe(page, {
            beforeAuth: async page => {
                await page.clock.fastForward(16000);
                expect(await page.locator("[data-login-render-error]").count())
                    .toBe(0);
            }
        });

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await held.started;
            await waitForDependency(page, "RememberLogin");

            await pauseAtRenderTime(page, 14000);
            held.release();

            await expect.poll(async () => {
                await page.clock.runFor(10);
                return page.locator("#content form.login").count();
            }).toBe(1);

            await page.clock.runFor(2000);
            await page.clock.resume();

            await expectLoginForm(page);
            await expect(page.locator("[data-login-render-error]")).toHaveCount(0);

            expect(await page.evaluate(
                () => window.loginProbe.settlements
            )).toEqual(["resolved"]);
        } finally {
            held.release();
        }
    });

for (const status of [200, 503]) {
    test(`ignores a late partial response with HTTP ${status}`,
        async ({ page }) => {
            await page.clock.install();

            const held = await holdResource(
                page, `${PARTIALS}_RememberLogin.html`
            );
            const failurePage = await holdResource(page, FAILURE);

            await installLoginProbe(page);

            try {
                await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
                await held.started;
                await waitForDependency(page, "RememberLogin");

                await advanceToTimeout(page);
                await expectTimeout(page);

                expect(failurePage.requests).toBe(0);

                held.release(status === 503 ? 503 : undefined);

                await page.waitForFunction(() =>
                    window.loginProbe.completed.some(url =>
                        url.endsWith("_RememberLogin.html")
                    )
                );

                await page.clock.fastForward(1000);

                await expectTimeout(page);
                await expect(page.locator("form.login")).toHaveCount(0);
                await expect(page).toHaveURL(/#login\/$/);

                expect(await page.evaluate(
                    () => window.loginProbe.settlements
                )).toEqual(["rejected"]);
            } finally {
                held.release();
                failurePage.release();
            }
        });
}

for (const [name, suffix] of [
    ["stage", `${AUTHN}DataStore1.html`],
    ["generic", GENERIC],
    ["base", BASE]
]) {
    test(`times out a stalled ${name} template`, async ({ page }) => {
        await page.clock.install();

        const held = await holdResource(page, suffix);
        const stage = name === "generic"
            ? await holdResource(page, `${AUTHN}DataStore1.html`)
            : undefined;

        await installLoginProbe(page);

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });

            if (stage) {
                await stage.started;
                await page.clock.fastForward(10000);
                stage.release(404);
            }

            await held.started;
            await advanceToTimeout(page);
            await expectTimeout(page);

            held.release();

            await page.waitForFunction(suffix =>
                window.loginProbe.completed.some(url =>
                    url && suffix.endsWith(url)
                ), suffix
            );

            await page.clock.fastForward(1000);
            await expectTimeout(page);
            await expect(page.locator("form.login")).toHaveCount(0);
        } finally {
            held.release();

            if (stage) {
                stage.release(404);
            }
        }
    });
}

test("prevents a late final template from overwriting the timeout UI",
    async ({ page }) => {
        await page.clock.install();

        await installLoginProbe(page, {
            beforeAuth: async page => {
                await page.evaluate(() => {
                    const ui = window.require(
                        "org/forgerock/commons/ui/common/util/UIUtils"
                    );
                    const $ = window.require("jquery");
                    const original = ui.compileTemplate;
                    const render = ui.renderTemplate;
                    const template = "templates/openam/authn/DataStore1.html";
                    const gate = $.Deferred();
                    let count = 0;

                    ui.renderTemplate = function (url) {
                        const result = render.apply(this, arguments);
                        if (url === template) {
                            window.releaseFinalTemplate = () => {
                                gate.resolve();
                                return result;
                            };
                        }
                        return result;
                    };

                    ui.compileTemplate = function (url, data) {
                        const result = original.apply(this, arguments);

                        if (data !== null && url === template && ++count === 2) {
                            window.finalTemplateHeld = true;

                            return result.then(html =>
                                gate.then(() => html)
                            );
                        }

                        return result;
                    };
                });
            }
        });

        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await page.waitForFunction(() => window.finalTemplateHeld);

        await advanceToTimeout(page);
        await expectTimeout(page);

        // Wait until renderTemplate has checked its validation predicate before inspecting the DOM.
        expect(await page.evaluate(() => window.releaseFinalTemplate())).toBe(false);

        await page.clock.fastForward(1000);

        await expectTimeout(page);
        await expect(page.locator("form.login")).toHaveCount(0);
    });

test("retries a timed-out login through a fresh document",
    async ({ page }) => {
        await page.clock.install();

        const held = await holdResource(page, `${PARTIALS}_RememberLogin.html`);

        await installLoginProbe(page);

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await held.started;
            await waitForDependency(page, "RememberLogin");

            await advanceToTimeout(page);
            const retry = await expectTimeout(page);

            await page.evaluate(() => {
                window.expiredDocument = true;
            });

            await Promise.all([
                page.waitForEvent("domcontentloaded"),
                retry.click()
            ]);

            await expectLoginForm(page);

            expect(await page.evaluate(
                () => Boolean(window.expiredDocument)
            )).toBe(false);

            expect(held.requests).toBe(2);
        } finally {
            held.release();
        }
    });

test("shows a background timeout without replacing the underlying page",
    async ({ page }) => {
        await page.clock.install();

        const held = await holdResource(page, `${PARTIALS}_RememberLogin.html`);

        await installLoginProbe(page);

        try {
            await page.goto(`${OPENAM_BASE}/XUI/#loggedOut/`, {
                waitUntil: "domcontentloaded"
            });

            const underlying = page.locator("[data-return-to-login-page]");
            await expect(underlying).toBeVisible();

            await openBackgroundLogin(page);
            await waitForDependency(page, "RememberLogin");

            await page.evaluate(() => {
                window.location.hash = "sessionExpired/";
            });

            await advanceToTimeout(page);

            await expectTimeout(page, page.locator(".login-dialog"));
            await expect(underlying).toBeVisible();

            held.release();
            await page.waitForFunction(() => window.loginProbe.completed.some(
                url => url && url.endsWith("_RememberLogin.html")
            ));
            await page.clock.fastForward(1000);

            await expectTimeout(page, page.locator(".login-dialog"));
            await expect(page.locator(".login-dialog form.login")).toHaveCount(0);
            await expect(underlying).toBeVisible();
        } finally {
            held.release();
        }
    });

test("never starts polling after a render timeout", async ({ page }) => {
    await page.clock.install();

    const held = await holdResource(page, `${PARTIALS}_PollingWait.html`);

    await installLoginProbe(page, {
        stage: "AuthenticatorPush3",
        waitTime: "1000"
    });

    try {
        await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
        await held.started;
        await waitForDependency(page, "PollingWait");

        await advanceToTimeout(page);
        await expectTimeout(page);

        held.release();
        await page.waitForFunction(() => window.loginProbe.completed.some(
            url => url && url.endsWith("_PollingWait.html")
        ));
        await page.clock.fastForward(30000);

        await expectTimeout(page);
        expect(await page.evaluate(() => window.loginProbe.polls)).toBe(0);
        await expect(page.locator(".awaiting-response")).toHaveCount(0);
    } finally {
        held.release();
    }
});

for (const throughLogin of [false, true]) {
    test(`keeps retry across failure route aliases ${throughLogin ? "after a partial failure" : "on direct entry"}`,
        async ({ page }) => {
            const failure = await holdResource(page, FAILURE);
            const params = throughLogin ? "&locale=en" : "";
            if (throughLogin) {
                await page.route(url => url.pathname.endsWith(`${PARTIALS}_RememberLogin.html`),
                    route => route.fulfill({ status: 503, body: "" }));
            }

            try {
                const start = throughLogin ? LOGIN : `${OPENAM_BASE}/XUI/#failedLogin/`;
                await page.goto(start + params, { waitUntil: "domcontentloaded" });
                await failure.started;
                await expect(page).toHaveURL(`${OPENAM_BASE}/XUI/#failedLogin/${params}`);
                const retry = page.getByRole("button", { name: "Try again" });
                await expect(retry).toBeVisible();
                await page.evaluate(params => new Promise(resolve => {
                    window.addEventListener("hashchange", () => resolve(), { once: true });
                    window.location.hash = `failedLogin${params}`;
                }), params);
                await expect(retry).toBeVisible();
                failure.release();

                const link = page.locator("[data-return-to-login-page]");
                await expect(link).toBeVisible();
                await expect(link).toHaveAttribute("href", `#login/${params}`);
                await expect(retry).toHaveCount(0);
                expect(failure.requests).toBe(1);
            } finally {
                failure.release();
            }
        });
}

test("only the latest matching failure render owns the retry action", async ({ page }) => {
    await page.goto(`${OPENAM_BASE}/XUI/#failedLogin/&goto=%2Fcurrent`);
    await expect(page.locator("[data-return-to-login-page]")).toBeVisible();

    const result = await page.evaluate(() => {
        const login = name => window.require("org/forgerock/openam/ui/user/login/" + name);
        const view = login("LoginFailureView");
        const panel = () => document.querySelector("[data-login-render-error]");
        const renders = [];
        let removals = 0;
        login("tokens/SessionToken").remove = () => removals++;
        login("tokens/AuthenticationToken").remove = () => removals++;
        login("loginRendering").render = (view, current) => {
            const gate = window.require("jquery").Deferred();
            renders.push({ current, gate });
            return gate;
        };

        view.showRetry();
        const provisional = panel();
        // ViewManager passes decoded arguments after the route's configuration check.
        view.render(["/", "&goto=/previous"]);
        const stale = { removals, renders: renders.length, preserved: provisional === panel() };

        view.render(["/", "&goto=/current"]);
        const first = panel();
        view.render();
        const second = panel();
        const [previous, latest] = renders.slice(-2);
        const replaced = !first.isConnected && !previous.current();
        previous.gate.resolve();
        const active = latest.current() && panel() === second;
        latest.gate.resolve();
        return { stale, params: view.data.params, replaced, active, cleared: panel() === null };
    });

    expect(result).toEqual({
        stale: { removals: 0, renders: 0, preserved: true },
        params: "&goto=%2Fcurrent", replaced: true, active: true, cleared: true
    });
});

test("offers retry during the failure session check and ignores it after navigation",
    async ({ page }) => {
        await page.clock.install();
        const partial = await holdResource(page, `${PARTIALS}_RememberLogin.html`);
        await installLoginProbe(page);

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await partial.started;
            await waitForDependency(page, "RememberLogin");
            await page.evaluate(() => {
                const common = name => window.require("org/forgerock/commons/ui/common/" + name);
                const config = common("SiteConfigurator");
                const configure = config.configurePage;
                config.configurePage = () => {
                    config.configurePage = configure;
                    const gate = window.require("jquery").Deferred();
                    common("main/SpinnerManager").showSpinner(10);
                    window.releaseFailureCheck = () => new Promise(resolve => {
                        const login = name => window.require("org/forgerock/openam/ui/user/login/" + name);
                        const failure = login("LoginFailureView");
                        const render = failure.render;
                        const effects = [];
                        login("tokens/SessionToken").remove = () => effects.push("session");
                        login("tokens/AuthenticationToken").remove = () => effects.push("authentication");
                        login("loginRendering").render = () => {
                            effects.push("render");
                            return window.require("jquery").Deferred();
                        };
                        failure.render = function () {
                            render.apply(this, arguments);
                            resolve(effects);
                        };
                        gate.resolve();
                    });
                    return gate;
                };
            });
            partial.release(503);
            await page.waitForFunction(() => Boolean(window.releaseFailureCheck));
            await expect(page).toHaveURL(/#failedLogin\/$/);
            await page.clock.fastForward(16000);
            const retry = page.getByRole("button", { name: "Try again" });
            await retry.click({ trial: true });

            await page.evaluate(() => {
                window.location.hash = "loggedOut/";
            });
            const link = page.locator("[data-return-to-login-page]");
            await expect(link).toBeVisible();
            await expect(retry).toHaveCount(0);
            expect(await page.evaluate(() => window.releaseFailureCheck())).toEqual([]);
            await expect(link).toBeVisible();
            await expect(page).toHaveURL(/#loggedOut\/$/);
        } finally {
            partial.release();
        }
    });

test("keeps a local retry action while failure-page assets are stalled",
    async ({ page }) => {
        await page.clock.install();

        const partial = await holdResource(
            page, `${PARTIALS}_RememberLogin.html`
        );
        const failure = await holdResource(page, FAILURE);
        const scripts = [];
        page.on("request", request => {
            if (new URL(request.url()).pathname.endsWith("/LoginFailureView.js")) {
                scripts.push(request.url());
            }
        });

        await installLoginProbe(page);

        try {
            await page.goto(LOGIN, { waitUntil: "domcontentloaded" });
            await partial.started;
            await waitForDependency(page, "RememberLogin");

            partial.release(503);

            await expect(page).toHaveURL(/#failedLogin\/$/);
            await failure.started;

            const retry = page.getByRole("button", { name: "Try again" });
            await expect(retry).toBeVisible();
            expect(scripts).toEqual([]);

            await page.clock.fastForward(15000);

            await expect(retry).toBeVisible();
            await expect(retry).toBeEnabled();

            await Promise.all([
                page.waitForEvent("domcontentloaded"),
                retry.click()
            ]);

            await expectLoginForm(page);
        } finally {
            partial.release();
            failure.release();
        }
    });
