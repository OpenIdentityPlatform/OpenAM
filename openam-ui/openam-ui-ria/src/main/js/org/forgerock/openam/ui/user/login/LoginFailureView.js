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
 * Copyright 2015-2016 ForgeRock AS.
 * Portions copyright 2026 3A Systems, LLC.
 */


define([
    "jquery",
    "org/forgerock/commons/ui/common/main/AbstractView",
    "org/forgerock/commons/ui/common/main/Router",
    "org/forgerock/commons/ui/common/util/URIUtils",
    "org/forgerock/openam/ui/user/login/loginRendering",
    "org/forgerock/openam/ui/user/login/tokens/SessionToken",
    "org/forgerock/openam/ui/user/login/tokens/AuthenticationToken"
], ($, AbstractView, Router, URIUtils, loginRendering, SessionToken, AuthenticationToken) => {

    var LoginFailureView = AbstractView.extend({
        template: "templates/openam/ReturnToLoginTemplate.html",
        baseTemplate: "templates/common/LoginBaseTemplate.html",
        data: {},
        showRetry (args) {
            const hash = Router.getCurrentHash();
            const route = Router.configuration.routes.loginFailure;
            if (Router.currentRoute !== route || hash.search(route.url) !== 0) {
                return;
            }

            // A previous configuration check may finish on the same route with different parameters.
            // Router applies defaults before ViewManager decodes the arguments passed to render.
            if (args) {
                const raw = Router.extractParameters(route, URIUtils.getCurrentFragment());
                const expected = Router.applyDefaultParameters(route, raw);
                if (args.length !== expected.length ||
                    expected.some((value, i) => decodeURIComponent(value || "") !== args[i])) {
                    return;
                }
            }

            if (this._failureRender) {
                this._failureRender.removePanel();
            }

            const params = URIUtils.getCurrentFragmentQueryString();
            const generation = { params: params ? `&${params}` : "" };
            this._failureRender = generation;

            generation.current = () => this._failureRender === generation &&
                Router.currentRoute === route && Router.getCurrentHash() === hash;

            const retry = () => {
                window.history.replaceState(window.history.state, "", `#login/${generation.params}`);
                window.location.reload();
            };

            const panel = loginRendering.error(retry, false);
            generation.panel = panel;
            // The base template replaces the wrapper's contents before the failure template is ready.
            $("#wrapper").after(panel);

            const onNavigation = () => {
                if (!generation.current()) {
                    generation.removePanel();
                }
            };

            generation.removePanel = () => {
                panel.remove();
                $(window).off("hashchange", onNavigation);
                if (this._failureRender === generation) {
                    delete this._failureRender;
                }
            };

            $(window).on("hashchange", onNavigation);
            return generation;
        },
        render (args) {
            const generation = this.showRetry(args);
            if (!generation || !generation.current()) {
                return;
            }

            SessionToken.remove();
            AuthenticationToken.remove();
            this.data.params = generation.params;
            this.data.title = $.t("openam.authentication.unavailable");

            loginRendering.render(this, generation.current)
                .done(generation.removePanel)
                .fail(() => {
                    if (generation.current()) {
                        generation.panel.trigger("focus");
                    } else {
                        generation.removePanel();
                    }
                });
        }
    });

    return new LoginFailureView();
});
