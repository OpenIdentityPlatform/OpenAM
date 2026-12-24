/*
 * The contents of this file are subject to the terms of the Common Development and
 * Distribution License (the License). You may not use this file except in compliance
 * with the License.
 *
 * You can obtain a copy of the License at legal/CDDLv1.0.txt. See the License for the
 * specific language governing permission and limitations under the License.
 *
 * When distributing Covered Software, include this CDDL Header Notice in each file and
 * include the License file at legal/CDDLv1.0.txt. If applicable, add the following
 * below the CDDL Header, with the fields enclosed by brackets [] replaced by your own
 * identifying information: "Portions copyright [year] [name of copyright owner]".
 *
 * Copyright 2026 3A Systems, LLC.
 */

define([
    "jquery",
    "lodash",
    "ThemeManager",
    "org/forgerock/commons/ui/common/main/Configuration",
    "org/forgerock/commons/ui/common/main/EventManager",
    "org/forgerock/commons/ui/common/main/Router",
    "org/forgerock/commons/ui/common/util/Constants",
    "org/forgerock/commons/ui/common/util/UIUtils",
    "org/forgerock/commons/ui/common/util/URIUtils"
], ($, _, ThemeManager, Configuration, EventManager, Router, Constants, UIUtils, URIUtils) => {

    function routeArguments (route) {
        // ViewManager rebinds aliases with the same defaulted arguments. Check the fragment
        // too, since the router may still point at the previous route during navigation.
        const hash = URIUtils.getCurrentFragment();
        if (Router.currentRoute !== route || hash.search(route.url) !== 0) {
            return null;
        }
        return Router.applyDefaultParameters(route, Router.extractParameters(route, hash));
    }

    function rejected () {
        return $.Deferred().reject().promise();
    }

    function render (view, current, target) {
        const base = view.baseTemplate;
        const template = view.template;
        const needsBase = () => !target &&
            Configuration.baseTemplate !== base;

        return ThemeManager.getTheme().then((theme) => {
            if (!current()) {
                return rejected();
            }

            const data = _.extend({}, Configuration.globalData, view.data, { theme });

            const baseReady = needsBase()
                ? UIUtils.renderTemplate(
                    base,
                    $("#wrapper"),
                    data,
                    null,
                    "replace",
                    () => current() && needsBase()
                )
                : $.Deferred().resolve().promise();

            return baseReady.then(() => {
                if (!current()) {
                    return rejected();
                }

                const element = target || $("#content");

                if (!element.length) {
                    return rejected();
                }

                view.data.theme = theme;
                view.setElement(element);
                view.$el.unbind();
                view.delegateEvents();

                if (needsBase()) {
                    Configuration.setProperty("baseTemplate", base);
                    EventManager.sendEvent(Constants.EVENT_CHANGE_BASE_VIEW);
                }

                return UIUtils.renderTemplate(
                    template,
                    element,
                    data,
                    null,
                    view.mode,
                    current
                ).then((result) => {
                    if (result === false || !current()) {
                        return rejected();
                    }
                });
            });
        });
    }

    function error (onRetry, timedOut) {
        const panel = $("<div>", {
            role: "alert",
            tabindex: "-1",
            "data-login-render-error": "",
            "class": "container text-center"
        });

        $("<h1>").text("Unable to load the login form.").appendTo(panel);

        $("<p>").text(timedOut
            ? "The request timed out. Please try again."
            : "Please try again."
        ).appendTo(panel);

        $("<button>", {
            type: "button",
            "class": "btn btn-primary"
        }).text("Try again").one("click", onRetry).appendTo(panel);

        return panel;
    }

    return { routeArguments, render, error };
});
