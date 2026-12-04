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

define([
    "jquery",
    "squire",
    "sinon"
], ($, Squire, sinon) => {
    const OFF_SITE = "https://app.example.com/";
    const OWN_ORIGIN = `${window.location.origin}/openam/XUI/`;
    // Built rather than written out, so that no linter takes the test data for a script URL.
    const SCRIPT_URL = `${"javascript"}:alert(document.domain)`;

    describe("XUI logout route", () => {
        const encoded = encodeURIComponent("https://app.example.com/search?q=a+b&path=%2F#results");
        let injector;
        let sandbox;
        let configuration;
        let content;
        let originalI18next;
        let originalUrl;
        let validate;
        let router;
        let sendEvent;
        let runLogout;

        beforeEach((done) => {
            originalI18next = window.i18n;
            originalUrl = window.location.href;
            sandbox = sinon.sandbox.create();
            configuration = { globalData: { lang: "en", auth: {} }, setProperty: sinon.stub() };
            validate = sinon.stub().returns($.Deferred().promise());
            sendEvent = sinon.stub();

            injector = new Squire()
                .mock("org/forgerock/commons/ui/common/main/Configuration", configuration)
                .mock("org/forgerock/commons/ui/common/main/EventManager", {
                    sendEvent, registerListener: sinon.stub()
                })
                .mock("org/forgerock/commons/ui/common/util/CookieHelper", { getCookie: sinon.stub().returns(null) })
                .mock("org/forgerock/openam/ui/user/login/validateLogoutGotoUrl", { "default": validate })
                .mock("ThemeManager", { getTheme: () => $.when({ path: "" }) });
            injector.require([
                "config/process/AMConfig",
                "config/routes/CommonRoutesConfig",
                "org/forgerock/commons/ui/common/main/Router"
            ], (processes, routes, Router) => {
                router = Router;
                const logout = processes.find((process) => process.startEvent === routes.logout.event);
                runLogout = (session = {}) => {
                    const args = router.extractParameters(routes.logout, router.getURIFragment());
                    logout.processDescription({ args }, router, configuration, session, { stop: sinon.stub() },
                        { sessionRemoveInfo: sinon.stub() }, { "default": { dispatch: sinon.stub() } });
                };
                done();
            }, done);
        });

        afterEach(() => {
            window.history.replaceState(null, "", originalUrl);
            sandbox.restore();
            window.i18n = originalI18next;
            if (content) {
                content.remove();
                content = undefined;
            }
            injector.remove();
        });

        it("passes the query destination to the validator for a legacy logout", () => {
            window.history.replaceState(null, "", `?realm=%2Fstaff&goto=${encoded}&locale=fr#logout/goto`);
            expect(router.convertCurrentUrlToJSON().params).to.include({ realm: "/staff", locale: "fr" });
            runLogout();
            expect(validate).to.have.been.calledOnce;
            expect(validate).to.have.been.calledWithExactly(encoded);
        });

        it("renders a French logged-out heading when validation rejects the destination", () => {
            window.history.replaceState(null, "", `?locale=fr&goto=${encoded}#logout/goto`);
            validate.returns($.Deferred().resolve(undefined).promise());
            sendEvent.returns($.when());
            content = $('<div id="logout-test-content"></div>').appendTo(document.body);

            // i18next 1.x exports a browser global even in a separate RequireJS context.
            window.i18n = undefined;
            const modules = $.Deferred();
            injector.load(["config/process/CommonConfig", "config/routes/AMRoutesConfig",
                "config/routes/CommonRoutesConfig", "org/forgerock/commons/ui/common/util/Constants",
                "org/forgerock/commons/ui/common/util/CookieHelper",
                "org/forgerock/commons/ui/common/main/i18nManager", "i18next",
                "org/forgerock/commons/ui/common/util/UIUtils",
                "org/forgerock/openam/ui/common/util/Helpers"], modules.resolve, modules.reject);

            return modules.then((processes, amRoutes, commonRoutes, constants, CookieHelper, i18nManager,
                i18next, UIUtils) => {
                const translations = (loggedOut) => ({ translation: { templates: { user: {
                    RestLogoutTemplate: { loggedOut }
                } } } });
                const init = i18next.init;
                sandbox.stub(i18next, "init", (options) => init.call(i18next, Object.assign({}, options, {
                    useCookie: false,
                    resStore: {
                        en: translations("You are now logged out."),
                        fr: translations("Vous êtes déconnecté.")
                    }
                })));

                const started = $.Deferred();
                router.configuration = { routes: Object.assign({}, commonRoutes, amRoutes) };
                router.init = started.resolve;
                UIUtils.configuration = { templateUrls: [], partialUrls: [] };
                const startup = processes.find((process) => process.startEvent === constants.EVENT_APP_INITIALIZED);
                startup.processDescription(null, router, configuration, UIUtils, CookieHelper,
                    { getLoggedUser: (success) => success({}) }, i18nManager);

                return started.then(() => {
                    const finished = $.Deferred();
                    runLogout({ logout: (success) => {
                        success({});
                        finished.resolve();
                    } });
                    return finished;
                }).then(() => {
                    expect(validate).to.have.been.calledOnce;
                    const route = sendEvent.withArgs(constants.EVENT_CHANGE_VIEW).lastCall.args[1].route;
                    expect(route).to.equal(amRoutes.loggedOut);

                    const rendered = $.Deferred();
                    const renderTemplate = UIUtils.renderTemplate;
                    sandbox.stub(UIUtils, "renderTemplate", (...args) => {
                        const result = renderTemplate(...args);
                        result.then(rendered.resolve, rendered.reject);
                        return result;
                    });
                    injector.load([route.view], (view) => {
                        view.element = "#logout-test-content";
                        view.noBaseTemplate = true;
                        view.render();
                    }, rendered.reject);
                    return rendered;
                }).then(() => {
                    expect(content.find("h1").text()).to.equal("Vous êtes déconnecté.");
                });
            });
        });

        it("preserves the startup locale and the destination from a logout form", () => {
            window.history.replaceState(null, "", `?locale=fr#logout/goto=${encoded}`);
            expect(router.convertCurrentUrlToJSON().params.locale).to.equal("fr");
            runLogout();
            expect(validate).to.have.been.calledWithExactly(encoded);
        });

        it("prefers an explicit fragment destination to the query", () => {
            window.history.replaceState(null, "", `?goto=other#logout/&goto=${encoded}`);
            runLogout();
            expect(validate).to.have.been.calledOnce;
            expect(validate).to.have.been.calledWithExactly(encoded);
        });

        it("ignores a previous login destination when signing out from the XUI menu", () => {
            window.history.replaceState(null, "", `?goto=${encoded}#logout/`);
            runLogout();
            expect(validate).to.have.been.calledWithExactly(undefined);
        });
    });

    describe("org/forgerock/openam/ui/user/login/validateLogoutGotoUrl", () => {
        let validate;
        let SessionToken;
        let SessionService;
        let AuthNService;

        beforeEach((done) => {
            const injector = new Squire();

            SessionToken = { get: sinon.stub() };
            SessionService = { isSessionValid: sinon.stub() };
            AuthNService = { validateGotoUrl: sinon.stub() };

            injector
                .mock("org/forgerock/openam/ui/user/login/tokens/SessionToken", SessionToken)
                .mock("org/forgerock/openam/ui/user/services/SessionService", SessionService)
                .mock("org/forgerock/openam/ui/user/services/AuthNService", AuthNService)
                .require(["org/forgerock/openam/ui/user/login/validateLogoutGotoUrl"], (subject) => {
                    validate = subject.default;
                    done();
                });
        });

        function withSession () {
            SessionToken.get.returns("token");
            SessionService.isSessionValid.returns($.Deferred().resolve(true).promise());
        }

        it("answers nothing when there is no goto", () => {
            return validate(undefined).then((url) => {
                expect(url).to.be.undefined;
                expect(AuthNService.validateGotoUrl).not.to.have.been.called;
            });
        });

        describe("without a session", () => {
            it("follows a goto on this server", () => {
                return validate(encodeURIComponent(OWN_ORIGIN)).then((url) => {
                    expect(url).to.eq(OWN_ORIGIN);
                });
            });

            it("follows a relative goto", () => {
                return validate(encodeURIComponent("/openam/XUI/#login/")).then((url) => {
                    expect(url).to.eq("/openam/XUI/#login/");
                });
            });

            it("does not follow a goto leaving this server, and asks no server to judge it", () => {
                return validate(encodeURIComponent(OFF_SITE)).then((url) => {
                    expect(url).to.be.undefined;
                    expect(AuthNService.validateGotoUrl).not.to.have.been.called;
                });
            });

            it("does not follow a protocol relative goto", () => {
                return validate(encodeURIComponent("//evil.example/")).then((url) => {
                    expect(url).to.be.undefined;
                });
            });

            it("does not follow a script URL", () => {
                return validate(encodeURIComponent(SCRIPT_URL)).then((url) => {
                    expect(url).to.be.undefined;
                });
            });

            it("does not ask the server when the session it holds has ended", () => {
                SessionToken.get.returns("token");
                SessionService.isSessionValid.returns($.Deferred().resolve(false).promise());

                return validate(encodeURIComponent(OFF_SITE)).then((url) => {
                    expect(url).to.be.undefined;
                    expect(AuthNService.validateGotoUrl).not.to.have.been.called;
                });
            });
        });

        describe("with a session", () => {
            beforeEach(withSession);

            it("follows a goto leaving this server once the server accepts it", () => {
                AuthNService.validateGotoUrl.returns($.Deferred().resolve({ successURL: OFF_SITE }).promise());

                return validate(encodeURIComponent(OFF_SITE)).then((url) => {
                    expect(AuthNService.validateGotoUrl).to.have.been.calledWith(encodeURIComponent(OFF_SITE));
                    expect(url).to.eq(OFF_SITE);
                });
            });

            it("does not follow a goto the server replaced with another URL", () => {
                AuthNService.validateGotoUrl.returns(
                    $.Deferred().resolve({ successURL: "/openam/console" }).promise());

                return validate(encodeURIComponent(OFF_SITE)).then((url) => {
                    expect(url).to.be.undefined;
                });
            });

            it("holds the goto to this server when the server cannot validate it", () => {
                AuthNService.validateGotoUrl.returns($.Deferred().reject().promise());

                return validate(encodeURIComponent(OFF_SITE)).then((url) => {
                    expect(url).to.be.undefined;
                });
            });

            it("still follows a goto on this server when the server cannot validate it", () => {
                AuthNService.validateGotoUrl.returns($.Deferred().reject().promise());

                return validate(encodeURIComponent(OWN_ORIGIN)).then((url) => {
                    expect(url).to.eq(OWN_ORIGIN);
                });
            });

            it("does not follow a script URL even when the server echoes it", () => {
                AuthNService.validateGotoUrl.returns($.Deferred().resolve({ successURL: SCRIPT_URL }).promise());

                return validate(encodeURIComponent(SCRIPT_URL)).then((url) => {
                    expect(url).to.be.undefined;
                });
            });
        });
    });
});
