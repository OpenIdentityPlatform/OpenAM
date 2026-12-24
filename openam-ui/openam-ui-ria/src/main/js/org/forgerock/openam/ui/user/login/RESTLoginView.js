/**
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
 * Portions copyright 2011-2016 ForgeRock AS.
 * Portions copyright 2021-2026 3A Systems, LLC
 */

define([
    "jquery",
    "lodash",
    "ThemeManager",
    "org/forgerock/commons/ui/common/main/AbstractView",
    "org/forgerock/openam/ui/user/services/AuthNService",
    "org/forgerock/commons/ui/common/components/BootstrapDialog",
    "org/forgerock/commons/ui/common/main/Configuration",
    "org/forgerock/commons/ui/common/util/Constants",
    "org/forgerock/commons/ui/common/util/CookieHelper",
    "org/forgerock/commons/ui/common/main/EventManager",
    "form2js",
    "handlebars",
    "org/forgerock/commons/ui/common/main/i18nManager",
    "org/forgerock/commons/ui/common/components/Messages",
    "org/forgerock/openam/ui/user/login/LoginFailureView",
    "org/forgerock/openam/ui/user/login/RESTLoginHelper",
    "org/forgerock/openam/ui/common/util/isRealmChanged",
    "org/forgerock/commons/ui/common/main/Router",
    "org/forgerock/commons/ui/common/main/SessionManager",
    "org/forgerock/commons/ui/common/util/UIUtils",
    "org/forgerock/commons/ui/common/util/URIUtils",
    "org/forgerock/openam/ui/user/login/loginRendering",
    "org/forgerock/openam/ui/user/login/logout",
    "org/forgerock/openam/ui/common/util/uri/query",
    "org/forgerock/openam/ui/user/login/gotoUrl",
    "org/forgerock/openam/ui/user/login/tokens/SessionToken",
    "store/index"
], ($, _, ThemeManager, AbstractView, AuthNService, BootstrapDialog, Configuration, Constants, CookieHelper,
    EventManager, Form2js, Handlebars, i18nManager, Messages, LoginFailureView, RESTLoginHelper, isRealmChanged,
    Router, SessionManager, UIUtils, URIUtils, loginRendering, logout, query, gotoUrl, SessionToken, store) => {
    const LOGIN_RENDER_TIMEOUT_MS = 15000;

    isRealmChanged = isRealmChanged.default;

    function hasSsoRedirectOrPost (goto) {
        let decodedGoto;
        if (goto) {
            decodedGoto = decodeURIComponent(goto);
        }
        return goto && (_.startsWith(decodedGoto, "/SSORedirect") || _.startsWith(decodedGoto, "/SSOPOST"));
    }

    function populateTemplate () {
        // self-service links should be shown only on the first stage of the username/password stages

        this.data.firstUserNamePassStage = Configuration.globalData.auth.currentStage === 1 &&
                                        this.userNamePasswordStage;
        this.data.showForgotPassword = this.userNamePasswordStage && Configuration.globalData.forgotPassword === "true";
        this.data.showForgotUserName = this.userNamePasswordStage && Configuration.globalData.forgotUsername === "true";
        this.data.showForgotten = this.data.showForgotPassword || this.data.showForgotUserName;
        this.data.showSelfRegistration = this.userNamePasswordStage &&
                                        Configuration.globalData.selfRegistration === "true";
        this.data.showRememberLogin = this.userNamePasswordStage;
        // socialImplementations links should be shown only on the first stage of the username/password stages
        // and should not show on the upgrade session page
        this.data.showSocialLogin = this.data.firstUserNamePassStage && !Configuration.loggedUser &&
                                        !_.isEmpty(Configuration.globalData.socialImplementations);
    }

    function showLoginDialog (content) {
        const dialog = BootstrapDialog.show({
            title: $.t("common.form.sessionExpired"),
            cssClass: "login-dialog",
            // A backdrop transition defers attaching the dialog past the render deadline.
            animate: false,
            closable: false,
            message: content
        });
        // BootstrapDialog leaves aria-hidden on the visible modal.
        dialog.getModal().removeAttr("aria-hidden");
        return dialog;
    }

    function showLocalError (attempt, timedOut, retry) {
        const panel = loginRendering.error(retry, timedOut);

        if (attempt.background) {
            if (attempt.dialogTarget) {
                attempt.dialogTarget.empty().append(panel);
            } else {
                attempt.dialog = showLoginDialog(panel);
            }
        } else {
            const content = $("#content");
            const target = content.length ? content : $("#wrapper");
            target.empty().append(panel);
        }

        panel.trigger("focus");
    }

    function routeToLoginUnavailable (fragmentParams) {

        // We cannot use the Router.getLink() method here and simply apply the subrealm to the route because
        // Router.getLink() does more than its title suggests. It also applies the default properties to the route and
        // these are not always correct if there has been a previous successful login request.
        // FIXME: Remove any session specific properties from the UI upon session end.
        Router.routeTo(Router.configuration.routes.loginFailure, {
            args: [fragmentParams],
            trigger: true
        });
    }

    /**
     * Checks if the "PollingWaitCallback" is present on the current stage.
     * @param {Object} requirements Information about current stage
     * @returns {Boolean} if the "PollingWaitCallback" is present on the current stage
     */
    function hasPollingCallback (requirements) {
        return _.some(requirements.callbacks, "type", "PollingWaitCallback");
    }

    function loginRouteArguments () {
        const hash = URIUtils.getCurrentFragment();
        const route = Router.configuration.routes.login;
        // ViewManager rebinds the same login for aliases such as #login and #login/.
        // Check the fragment too, since the router may still point at login during navigation.
        if (Router.currentRoute === route && hash.search(route.url) === 0) {
            return Router.applyDefaultParameters(route, Router.extractParameters(route, hash));
        }
        return hash;
    }

    function loginContext () {
        return {
            route: Router.currentRoute,
            routeArguments: loginRouteArguments(),
            background: Boolean(Configuration.backgroundLogin)
        };
    }

    function isCurrentContext (context) {
        if (context.background) {
            return Boolean(Configuration.backgroundLogin);
        }

        return !Configuration.backgroundLogin &&
            Router.currentRoute === context.route &&
            _.isEqual(loginRouteArguments(), context.routeArguments);
    }

    function isCurrentAttempt (view, attempt) {
        return view._loginAttempt === attempt &&
            isCurrentContext(attempt);
    }

    function clearRenderTimer (attempt) {
        clearTimeout(attempt.renderTimer);
        delete attempt.renderTimer;
    }

    function stopPolling (view, attempt) {
        clearTimeout(attempt.pollTimer);
        delete attempt.pollTimer;

        if (view._loginAttempt === attempt) {
            view.pollingInProgress = false;
        }
    }

    function invalidateAttempt (view, attempt, error) {
        if (!attempt) {
            return;
        }

        clearRenderTimer(attempt);
        stopPolling(view, attempt);

        if (attempt.onNavigation) {
            $(window).off("hashchange", attempt.onNavigation);
            delete attempt.onNavigation;
        }

        if (view._loginAttempt === attempt) {
            if (attempt.request && !isCurrentContext(attempt)) {
                attempt.request.interrupted = true;
            }
            delete view._loginAttempt;
        }

        if (attempt.deferred.state() === "pending") {
            attempt.deferred.reject(error);
        }
    }

    function expireLoginRender (view, attempt) {
        if (view._loginAttempt !== attempt || attempt.deferred.state() !== "pending") {
            return;
        }

        if (!isCurrentContext(attempt)) {
            invalidateAttempt(view, attempt);
            return;
        }

        view._evictLoginPartials();
        invalidateAttempt(view, attempt, new Error("Login form rendering timed out"));
        showLocalError(attempt, true, () => window.location.reload());
    }

    function renderingAllowed (view, attempt) {
        if (!isCurrentAttempt(view, attempt) || attempt.deferred.state() !== "pending") {
            return false;
        }

        // A continuation can run after the deadline but before the timer is dispatched.
        if (Date.now() >= attempt.deadline) {
            expireLoginRender(view, attempt);
            return false;
        }

        return true;
    }

    function schedulePoll (view, attempt, deadline) {
        if (deadline === undefined || !isCurrentAttempt(view, attempt)) {
            return;
        }

        clearTimeout(attempt.pollTimer);

        attempt.pollTimer = _.delay(() => {
            delete attempt.pollTimer;

            if (!isCurrentAttempt(view, attempt) ||
                !hasPollingCallback(view.reqs)) {
                return;
            }

            view.pollingInProgress = true;

            EventManager.sendEvent(Constants.EVENT_LOGIN_REQUEST, {
                isCurrentPoll: () => isCurrentAttempt(view, attempt),
                suppressSpinner: true
            });
        }, Math.max(0, deadline - Date.now()));
    }

    function failLoginRender (view, attempt, error) {
        const current = isCurrentAttempt(view, attempt);

        invalidateAttempt(view, attempt, error);

        if (!current) {
            return;
        }

        if (attempt.background) {
            showLocalError(attempt, false, () => {
                attempt.dialog.close();
                if (isCurrentContext(attempt)) {
                    view.render();
                }
            });
            return;
        }

        const params = RESTLoginHelper.filterUrlParams(
            query.parseParameters(URIUtils.getCurrentFragmentQueryString())
        );

        routeToLoginUnavailable(`/${params}`);
        // Page configuration can wait indefinitely for a session check before calling render.
        LoginFailureView.showRetry();
    }

    /**
     * Checks if the "ConfirmationCallback" is present on the current stage.
     * @param {Object} requirements Information about current stage
     * @returns {Boolean} if the "ConfirmationCallback" is present on the current stage
     */
    function hasConfirmationCallback (requirements) {
        return _.some(requirements.callbacks, "type", "ConfirmationCallback");
    }

    function callbackPartialName (callback) {
        const output = callback.output || [];

        switch (callback.type) {
            case "PasswordCallback":
                return "Password";
            case "TextInputCallback":
                return "TextInput";
            case "TextOutputCallback": {
                const type = _.find(output, { name: "messageType" });
                // Magic number 4 is for a <script>, taken from ScriptTextOutputCallback.java
                return type && type.value === "4"
                    ? "ScriptTextOutput" : "TextOutput";
            }
            case "ConfirmationCallback": {
                const options = _.find(output, { name: "options" });
                return options && options.value && options.value.length
                    ? "Confirmation" : null;
            }
            case "ChoiceCallback": {
                const choices = _.find(output, { name: "choices" });
                return choices && choices.value !== undefined ? "Choice" : null;
            }
            case "HiddenValueCallback":
                return "HiddenValue";
            case "RedirectCallback":
                return "Redirect";
            case "PollingWaitCallback":
                return "PollingWait";
            default:
                return "Default";
        }
    }

    function renderCallback (renderOptions) {
        var result = "", self = this, prompt = "", options, defaultOption, btnClass = "", renderContext;

        const partialName = callbackPartialName(this);

        if (!partialName) {
            return new Handlebars.SafeString("");
        }

        _.find(this.output, function (obj) {
            if (obj.name === "prompt" && obj.value !== undefined && obj.value.length) {
                prompt = obj.value.replace(/:$/, "");
            }
        });

        function generateId (name) {
            return _.isEmpty(name) ? "" : _.camelCase(name);
        }

        renderContext = {
            id: generateId(this.input.name),
            index: this.input.index,
            value: this.input.value,
            prompt
        };

        function renderPartial (context) {
            return _.find(renderOptions.partials || Handlebars.partials, (code, templateName) =>
                templateName.indexOf(`login/_${partialName}`) !== -1
            )(_.merge(renderContext, context), renderOptions);
        }

        switch (this.type) {
            case "TextOutputCallback":
                options = {
                    message: _.find(this.output, { name: "message" }),
                    type: _.find(this.output, { name: "messageType" })
                };

                if (partialName === "ScriptTextOutput") {
                    result += renderPartial({
                        messageValue: options.message.value
                    });
                } else {
                    result += renderPartial({
                        typeValue: options.type.value,
                        messageValue: options.message.value
                    });
                }
                break;
            case "ConfirmationCallback":
                options = _.find(this.output, { name: "options" });

                // if there is only one option then mark it as default.
                defaultOption = options.value.length > 1
                    ? _.find(this.output, { name: "defaultOption" }) : { "value": 0 };

                _.each(options.value, function (option, key) {
                    btnClass = (defaultOption && defaultOption.value === key) ? "btn-primary" : "btn-default";
                    result += renderPartial({
                        btnClass,
                        key,
                        option
                    });
                });
                break;
            case "ChoiceCallback":
                options = _.find(this.output, { name: "choices" });

                result += renderPartial({
                    values: _.map(options.value, function (option, key) {
                        return {
                            active: self.input.value === key,
                            key,
                            value: option
                        };
                    })
                });
                break;
            default:
                result += renderPartial();
                break;
        }

        return new Handlebars.SafeString(result);
    }

    function discoverPartials (source, data) {
        const template = Handlebars.compile(source);
        const missing = {};
        const partials = {};
        const helpers = {
            callbackRender () {
                return renderCallback.call(this, { helpers, partials });
            }
        };

        // Only selected branches call these local placeholders. Replace each one with its
        // loaded partial so the next pass can discover nested calls with their actual context.
        _.each(UIUtils.configuration.partialUrls, (url) => {
            if (_.startsWith(url, "partials/login/")) {
                const name = url.slice("partials/".length, -".html".length);
                partials[name] = () => {
                    missing[name] = url;
                    return "";
                };
            }
        });

        return () => {
            template(data, { helpers, partials });
            if (_.isEmpty(missing)) {
                return null;
            }
            return $.when(..._.map(missing, (url, name) => UIUtils.preloadPartial(url).then(() => {
                partials[name] = Handlebars.partials[name];
                delete missing[name];
            })));
        };
    }

    function selectLoginTemplate (view, template, current) {
        const rejected = (error) => $.Deferred().reject(error).promise();

        function dependenciesFor (url) {
            return ThemeManager.getTheme().then((theme) => {
                if (!current()) {
                    return rejected();
                }

                const key = (theme.path || "") + url;
                // With null data UIUtils fetches the raw source, including the theme's default-path
                // fallback. A cache hit always compiles, so read the cached source directly.
                const source = UIUtils.templates[key] || UIUtils.compileTemplate(url, null);
                return $.when(source).then((html) => {
                    if (!current()) {
                        return rejected();
                    }

                    UIUtils.templates[key] = html;
                    const data = _.extend({}, Configuration.globalData, view.data, { theme });
                    return { data, discover: discoverPartials(html, data) };
                });
            });
        }

        function prepare (url, fallback) {
            if (!current()) {
                return rejected();
            }

            return dependenciesFor(url).then(({ data, discover }) => {
                // Only a missing or invalid template selects the fallback. A required partial
                // that failed to load must reach the render error handler.
                function compileWhenReady () {
                    if (!current()) {
                        return rejected();
                    }

                    let pending;
                    try {
                        pending = discover();
                    } catch (error) {
                        return fallback(error);
                    }
                    if (pending) {
                        return pending.then(compileWhenReady);
                    }

                    return UIUtils.compileTemplate(url, data).then((compiled) => {
                        return typeof compiled === "string" ? url : fallback();
                    }, fallback);
                }
                return compileWhenReady();
            }, fallback);
        }

        return prepare(template, () => prepare(view.genericTemplate, rejected));
    }

    function getFragmentParamString () {
        const params = URIUtils.getCurrentFragmentQueryString();
        return _.isEmpty(params) ? "" : `&${params}`;
    }

    var LoginView = AbstractView.extend({
        template: "templates/openam/RESTLoginTemplate.html",
        genericTemplate: "templates/openam/RESTLoginTemplate.html",
        baseTemplate: "templates/common/LoginBaseTemplate.html",

        data: {},
        events: {
            "click input[type=submit]": "formSubmit"
        },

        initialize () {
            AbstractView.prototype.initialize.call(this);
            EventManager.registerListener(Constants.EVENT_REQUEST_RESEND_REQUIRED, () => {
                if (this.unlock) {
                    this.unlock();
                }
            });
        },

        handleExistingSession (requirements) {
            // If we have a token, let's see who we are logged in as....
            SessionManager.getLoggedUser((user) => {
                if (isRealmChanged()) {
                    location.href = "#confirmLogin/";
                } else {
                    Configuration.setProperty("loggedUser", user);
                    RESTLoginHelper.setSuccessURL(requirements.tokenId, requirements.successUrl).then(() => {

                        if (gotoUrl.exists()) {
                            window.location.href = gotoUrl.toHref();
                            $("body").empty();
                            return false;
                        }

                        EventManager.sendEvent(Constants.EVENT_AUTHENTICATION_DATA_CHANGED, {
                            anonymousMode: false
                        });

                        // Copied from EVENT_LOGIN_REQUEST handler
                        if (Configuration.gotoURL &&
                            _.indexOf(["#", "", "#/", "/#"], Configuration.gotoURL) === -1) {
                            console.log(`Auto redirect to ${Configuration.gotoURL}`);
                            Router.navigate(Configuration.gotoURL, { trigger: true });
                            delete Configuration.gotoURL;
                        } else {
                            Router.navigate("", { trigger: true });
                        }
                    });
                }
            }, () => {
                logout.default();
            });
        },

        autoLogin () {
            var index,
                submitContent = {},
                auth = Configuration.globalData.auth;

            _.each(_.keys(auth.urlParams), function (key) {
                if (key.indexOf("IDToken") > -1) {
                    index = parseInt(key.substring(7), 10) - 1;
                    submitContent[`callback_${index}`] = auth.urlParams[`IDToken${key.substring(7)}`];
                }
            });
            auth.autoLoginAttempts = 1;
            EventManager.sendEvent(Constants.EVENT_LOGIN_REQUEST, submitContent);
        },

        isZeroPageLoginAllowed () {
            var referer = document.referrer,
                whitelist = Configuration.globalData.zeroPageLogin.refererWhitelist;

            if (!Configuration.globalData.zeroPageLogin.enabled) {
                return false;
            }

            if (!referer) {
                return Configuration.globalData.zeroPageLogin.allowedWithoutReferer;
            }

            return !whitelist || !whitelist.length || whitelist.indexOf(referer) > -1;
        },

        formSubmit (e) {
            var submitContent,
                expire;

            e.preventDefault();
            // disabled button before login
            $(e.currentTarget).prop("disabled", true);

            submitContent = new Form2js(this.$el[0]);
            submitContent[$(e.target).attr("name")] = $(e.target).attr("index");

            // START CUSTOM STAGE-SPECIFIC LOGIC HERE

            // Known to be used by username/password based authn stages
            if (this.$el.find("[name=loginRemember]:checked").length !== 0) {
                expire = new Date();
                expire.setDate(expire.getDate() + 20);
                // An assumption that the login name is the first text input box
                CookieHelper.setCookie("login", this.$el.find("input[type=text]:first").val(), expire);
            } else if (this.$el.find("[name=loginRemember]").length !== 0) {
                CookieHelper.deleteCookie("login");
            }

            // END CUSTOM STAGE-SPECIFIC LOGIC HERE

            EventManager.sendEvent(Constants.EVENT_LOGIN_REQUEST, {
                submitContent,
                failureCallback () {
                    // enabled the login button if login failure
                    $(e.currentTarget).prop("disabled", false);
                    // If its not the first stage then render the Login Unavailable view with link back to login screen.
                    if (Configuration.globalData.auth.currentStage > 1) {
                        let fragmentParams = URIUtils.getCurrentFragmentQueryString();
                        if (fragmentParams) {
                            fragmentParams = `&${fragmentParams}`;
                        }
                        // Go to the Login Unavailable view with all the original fragment parameters.
                        routeToLoginUnavailable(fragmentParams);
                    }
                }
            });
        },

        rebind () {
            // A protected route can redirect to the same login view without mounting a new view.
            const request = this._loginRequest;
            if (request && request.interrupted && isCurrentContext(request)) {
                this.render(request.args);
            } else {
                AbstractView.prototype.rebind.call(this);
            }
        },

        render (args) {
            const request = loginContext();
            request.args = args;
            this._loginRequest = request;

            const previous = this._loginAttempt;

            if (previous && previous.deferred.state() === "pending") {
                invalidateAttempt(this, previous);
            }

            const addtionalArguments = args ? args[1] : undefined;
            let params = {};
            const auth = Configuration.globalData.auth;

            // TODO: The first undefined argument is the deprecated realm which is defined in the
            // CommonRoutesConfig login route. This needs to be removed as part of AME-11109.
            this.data.args = [undefined, getFragmentParamString()];


            if (args) {
                auth.additional = addtionalArguments;
                auth.urlParams = {};
                params = this.handleParams();

                // If there are IDTokens try to login with the provided credentials
                if (params.IDToken1 && this.isZeroPageLoginAllowed() && !auth.autoLoginAttempts) {
                    this.autoLogin();
                }
            }

            AuthNService.getRequirements().then(_.bind(function (reqs) {
                if (this._loginRequest !== request || !isCurrentContext(request)) {
                    request.interrupted = true;
                    return;
                }

                // Clear out existing session if instructed
                if (SessionToken.isAuthenticated(reqs) && params.arg === "newsession") {
                    logout.default();
                }

                // If simply by asking for the requirements, we end up with a token,
                // then we must have already had a session
                if (SessionToken.isAuthenticated(reqs)) {
                    this.handleExistingSession(reqs);
                } else { // We aren't logged in yet, so render a form...
                    this.renderForm(reqs, params, request);

                    if (CookieHelper.getCookie("invalidRealm")) {
                        CookieHelper.deleteCookie("invalidRealm");
                        EventManager.sendEvent(Constants.EVENT_DISPLAY_MESSAGE_REQUEST, "invalidRealm");
                    }
                }
            }, this), _.bind(function (error) {
                if (this._loginRequest !== request || !isCurrentContext(request)) {
                    request.interrupted = true;
                    return;
                }

                if (error) {
                    Messages.addMessage({
                        type: Messages.TYPE_DANGER,
                        message: error.message
                    });
                }

                /**
                 * We havent managed to get a successful responce from the server
                 * This could be due to many reasons, including that the params are incorrect
                 * For example requesting service=thewrongname. So here we use the RESTLoginHelper.filterUrlParams
                 * function to only return the params we which to save. The authIndexType and authIndexValue
                 * would normally only be applied when the user has logged in, so they should not contain invalid values
                 */

                const paramString = URIUtils.getCurrentFragmentQueryString();
                routeToLoginUnavailable(RESTLoginHelper.filterUrlParams(query.parseParameters(paramString)));

            }, this));
        },
        renderForm (reqs, urlParams, request) {
            const startedAt = Date.now();
            var requirements = _.clone(reqs),
                promise = $.Deferred(),
                usernamePasswordStages = ["DataStore1", "AD1", "JDBC1", "LDAP1", "Membership1", "RADIUS1"],
                self = this;
            let pollDeadline;

            this.userNamePasswordStage = _.contains(usernamePasswordStages, reqs.stage);

            requirements.callbacks = [];

            _.each(reqs.callbacks, (element) => {
                let redirectForm;
                let redirectCallback;

                if (element.type === "RedirectCallback") {
                    redirectCallback = _.object(_.map(element.output, (o) => {
                        return [o.name, o.value];
                    }));

                    redirectForm = $(`<form action='${redirectCallback.redirectUrl}' method='POST'></form>`);

                    if (redirectCallback.redirectMethod === "POST") {
                        _.each(redirectCallback.redirectData, (v, k) => {
                            redirectForm.append(
                                `<input type='hidden' name='${k}' value='${v}' aria-hidden='true' />`);
                        });
                        redirectForm.appendTo("body").submit();
                    } else {
                        window.location.replace(redirectCallback.redirectUrl);
                    }
                } else if (element.type === "PollingWaitCallback") {
                    const waitTime = _.find(element.output, { name: "waitTime" });
                    pollDeadline = Date.now() + Number(waitTime.value);
                }

                requirements.callbacks.push({
                    input: {
                        index: requirements.callbacks.length,
                        name: element.input ? element.input[0].name : null,
                        value: element.input ? element.input[0].value : null
                    },
                    output: element.output,
                    type: element.type
                });
            });

            if (!hasConfirmationCallback(reqs) && !hasPollingCallback(reqs)) {
                requirements.callbacks.push({
                    "input": {
                        index: requirements.callbacks.length,
                        name: "loginButton",
                        value: 0
                    },
                    output: [{
                        name: "options",
                        value: [$.t("common.user.login")]
                    }],
                    type: "ConfirmationCallback"
                });
            }

            const previous = this._loginAttempt;
            const context = request || loginContext();

            const repeatPoll = previous &&
                this.pollingInProgress &&
                previous.stage === reqs.stage &&
                hasPollingCallback(reqs) &&
                isCurrentAttempt(this, previous);

            this.reqs = reqs;
            this.data.reqs = requirements;

            // Wait for the first autologin attempt to fail before displaying the form.
            if (urlParams.IDToken1 && Configuration.globalData.auth.autoLoginAttempts === 1) {
                Configuration.globalData.auth.autoLoginAttempts++;
                return promise.resolve();
            }

            if (repeatPoll) {
                previous.request = request;
                schedulePoll(this, previous, pollDeadline);
                return promise.resolve();
            }

            invalidateAttempt(this, previous);

            const attempt = _.extend({}, context, {
                request,
                stage: reqs.stage,
                deferred: promise,
                deadline: startedAt + LOGIN_RENDER_TIMEOUT_MS
            });

            this._loginAttempt = attempt;

            const current = () => renderingAllowed(self, attempt);

            attempt.renderTimer = window.setTimeout(
                () => expireLoginRender(self, attempt),
                Math.max(0, attempt.deadline - Date.now())
            );

            attempt.onNavigation = () => {
                if (!isCurrentAttempt(self, attempt)) {
                    invalidateAttempt(self, attempt);
                }
            };

            $(window).on("hashchange", attempt.onNavigation);

            promise.always(() => {
                clearRenderTimer(attempt);
                delete self._initialPartialFailures;
            });

            if (!current()) {
                invalidateAttempt(self, attempt);
                return promise;
            }

            const template = `templates/openam/authn/${reqs.stage}.html`;
            populateTemplate.call(self);

            selectLoginTemplate(self, template, current)
                .then((selected) => {
                    if (!current()) {
                        return $.Deferred().reject().promise();
                    }

                    self.template = selected;
                    if (attempt.background) {
                        attempt.dialogTarget = $("<div>");
                        attempt.dialog = showLoginDialog(attempt.dialogTarget);
                        attempt.dialog.getModal().one("hidden.bs.modal", () => invalidateAttempt(self, attempt));
                    }

                    return loginRendering.render(self, current, attempt.dialogTarget);
                })
                .done(() => {
                    if (!current()) {
                        return;
                    }

                    self.prefillLoginData();

                    if (!current()) {
                        return;
                    }

                    clearRenderTimer(attempt);
                    promise.resolve();

                    if (pollDeadline === undefined) {
                        invalidateAttempt(self, attempt);
                    } else {
                        schedulePoll(self, attempt, pollDeadline);
                    }
                })
                .fail((error) => {
                    if (self._loginAttempt !== attempt || promise.state() !== "pending") {
                        return;
                    }

                    if (!isCurrentAttempt(self, attempt)) {
                        invalidateAttempt(self, attempt, error);
                    } else if (Date.now() >= attempt.deadline) {
                        expireLoginRender(self, attempt);
                    } else {
                        failLoginRender(self, attempt, error);
                    }
                });

            return promise;
        },
        prefillLoginData () {
            var login = CookieHelper.getCookie("login");

            if (this.$el.find("[name=loginRemember]").length !== 0 && login) {
                this.$el.find("input[type=text]:first").val(login);
                this.$el.find("[name=loginRemember]").attr("checked", "true");
                this.$el.find("[type=password]").focus();
            } else {
                this.$el.find(":input:not([type='radio']):not([type='checkbox'])" +
                    ":not([type='submit']):not([type='button']):first").focus();
            }
        },

        handleParams () {
            // TODO: Remove support for fragment params and change to URIUtils.getCurrentQueryString()
            // as currently we are checking both the framgent and query with framgent over-riding.
            const paramString = URIUtils.getCurrentCompositeQueryString();
            const params = query.parseParameters(paramString);
            // Rest does not accept the params listed in the array below as is
            // they must be transformed into the "authIndexType" and "authIndexValue" params
            // but if composite_advice set that must be adhered to
            if (!params.authIndexType || params.authIndexType !== "composite_advice") {
                _.each(["authlevel", "module", "service", "user", "resource"], function (param) {
                    if (params[param]) {
                        params.authIndexType = ((param === "authlevel") ? "level" : param);
                        params.authIndexValue = params[param];
                        //*** Note special case for authLevel
                        Configuration.globalData.auth.additional += `&authIndexType=${
                            ((param === "authlevel") ? "level" : param)
                        }&authIndexValue=${params[param]}`;
                    }
                });
            }
            // Special case for SSORedirect and SSOPOST
            if (hasSsoRedirectOrPost(params.goto)) {
                params.goto = `/${Constants.context}${params.goto}`;
                Configuration.globalData.auth.additional.replace("&goto=", `&goto=/${Constants.context}`);
            }

            Configuration.globalData.auth.urlParams = params;
            return params;
        }
    });

    Handlebars.registerHelper("callbackRender", function () {
        return renderCallback.call(this, {});
    });

    Handlebars.registerHelper("intendedRealmParameter", () => {
        const sessionInfoIntendedRealm = store.default.getState().server.realm;
        return sessionInfoIntendedRealm ? `&realm=${sessionInfoIntendedRealm}` : "";
    });

    Handlebars.registerHelper("gotoParameter", () => {
        return gotoUrl.exists() ? `&goto=${gotoUrl.get()}` : "";
    });

    return new LoginView();
});
