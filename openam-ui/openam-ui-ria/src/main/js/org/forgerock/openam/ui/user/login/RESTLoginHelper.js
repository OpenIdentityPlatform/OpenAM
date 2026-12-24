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
 * Portions copyright 2026 3A Systems, LLC
 */

define([
    "jquery",
    "lodash",
    "org/forgerock/commons/ui/common/main/AbstractConfigurationAware",
    "org/forgerock/commons/ui/common/main/Configuration",
    "org/forgerock/commons/ui/common/main/ServiceInvoker",
    "org/forgerock/commons/ui/common/main/ViewManager",
    "org/forgerock/commons/ui/common/util/Constants",
    "org/forgerock/commons/ui/common/util/URIUtils",
    "org/forgerock/openam/ui/common/services/fetchUrl",
    "org/forgerock/openam/ui/user/login/tokens/SessionToken",
    "org/forgerock/openam/ui/user/services/AuthNService",
    "org/forgerock/openam/ui/user/services/SessionService",
    "org/forgerock/openam/ui/user/UserModel",
    "org/forgerock/openam/ui/user/login/logout",
    "org/forgerock/openam/ui/common/util/uri/query",
    "org/forgerock/openam/ui/user/login/gotoUrl",
    "org/forgerock/openam/ui/common/util/uri/redirectUrl",
    "store/index"
], ($, _, AbstractConfigurationAware, Configuration, ServiceInvoker, ViewManager, Constants, URIUtils,
    fetchUrl, SessionToken, AuthNService, SessionService, UserModel, logout, query, gotoUrl, redirectUrl, store) => {
    var obj = new AbstractConfigurationAware();

    function currentSession () {
        const session = store.default.getState().session;
        return session.sessionHandle || session;
    }

    // RESTLoginView#handleParams has stored the gotoOnFail of the address bar as it stands, and CommonConfig
    // (EVENT_LOGIN_REQUEST, in commons-ui) sends a failed login to it unless it is replaced here, so only the
    // server's verdict on it may stay: the failure URL /json/authenticate answered with, which is that gotoOnFail
    // when it passed the goto URL list. With no answer, or one that is not http(s), it is dropped.
    function keepOnlyTheFailureUrlTheServerAnswered (failureUrl) {
        const urlParams = Configuration.globalData.auth.urlParams;
        if (!_.has(urlParams, "gotoOnFail")) {
            return;
        }
        if (redirectUrl.isHttpUrl(failureUrl)) {
            urlParams.gotoOnFail = failureUrl;
        } else {
            delete urlParams.gotoOnFail;
        }
    }

    obj.login = function (params, successCallback, errorCallback) {
        var self = this;
        // Polls can outlive the form that submitted them. Keep the view predicate out of AJAX options.
        const isCurrentPoll = params && _.isFunction(params.isCurrentPoll) ? params.isCurrentPoll : null;
        const options = isCurrentPoll ? _.omit(params, "isCurrentPoll") : params;
        const isStalePoll = () => isCurrentPoll && !isCurrentPoll();
        const loginFailed = (reason, failureUrl, failedStage) => {
            if (isStalePoll()) {
                return;
            }
            if (failedStage > 1) {
                // re-render login form, sending back to the start of the process.
                ViewManager.refresh();
            }
            keepOnlyTheFailureUrlTheServerAnswered(failureUrl);
            errorCallback(reason);
        };

        if (isStalePoll()) {
            return;
        }
        AuthNService.getRequirements(options, isCurrentPoll).then((requirements) => {
            if (isStalePoll()) {
                return;
            }
            // populate the current set of requirements with the values we have from params
            var populatedRequirements = _.clone(requirements);
            _.each(requirements.callbacks, function (obj, i) {
                if (params.hasOwnProperty(`callback_${i}`)) {
                    populatedRequirements.callbacks[i].input[0].value = params[`callback_${i}`];
                }
            });

            AuthNService.submitRequirements(populatedRequirements, options, isCurrentPoll).then((result) => {
                if (isStalePoll()) {
                    return;
                }
                if (SessionToken.isAuthenticated(result)) {
                    // idFromSession runs independently and may finish after success closes the login view.
                    // UserModel is a singleton, so the accepted session must still match too.
                    let accepted;
                    const ownsLookup = () => {
                        if (!accepted) {
                            return isCurrentPoll();
                        }
                        return Configuration.loggedUser === accepted.user && currentSession() === accepted.session;
                    };
                    obj.getLoggedUser(function (user) {
                        if (isStalePoll()) {
                            return;
                        }
                        const session = isCurrentPoll && currentSession();
                        Configuration.setProperty("loggedUser", user);
                        self.setSuccessURL(result.tokenId, result.successUrl, isCurrentPoll).then(() => {
                            if (isStalePoll()) {
                                return;
                            }
                            if (isCurrentPoll) {
                                accepted = { user, session };
                            }
                            successCallback(user);
                            AuthNService.resetProcess();
                        });
                    }, loginFailed, isCurrentPoll && ownsLookup);
                } else if (result.hasOwnProperty("authId")) {
                    // re-render login form for next set of required inputs
                    if (ViewManager.currentView === "LoginView") {
                        ViewManager.refresh();
                    } else {
                        // TODO: If using a module chain with autologin the user is
                        // currently routed to the first login screen.
                        var href = "#login",
                            realm = Configuration.globalData.auth.subRealm;
                        if (realm) {
                            href += `/${realm}`;
                        }
                        location.href = href;
                    }
                }
            }, (failedStage, errorMsg, failureUrl) => loginFailed(errorMsg, failureUrl, failedStage));
        });
    };

    obj.getLoggedUser = function (successCallback, errorCallback, isCurrentPoll) {
        const sessionToken = SessionToken.get();
        const noSessionHandler = (xhr) => {
            if (isCurrentPoll && !isCurrentPoll()) {
                return;
            }
            // Try to remove any cookie that is lingering, as it is apparently no longer valid
            SessionToken.remove();

            if (_.get(xhr, "responseJSON.code") === 404) {
                errorCallback("loggedIn");
            } else {
                errorCallback();
            }
        };
        // TODO AME-11593 Call to idFromSession is required to populate the fullLoginURL, which we use later to
        // determine the parameters you logged in with. We should remove the support of fragment parameters and use
        // persistent url query parameters instead.
        ServiceInvoker.restCall({
            url: `${Constants.host}/${Constants.context}/json${
                fetchUrl.default("/users?_action=idFromSession")}`,
            headers: { "Accept-API-Version": "protocol=1.0,resource=2.0" },
            type: "POST",
            errorsHandlers: { "serverError": { status: "503" }, "unauthorized": { status: "401" } }
        }).then((data) => {
            if (!isCurrentPoll || isCurrentPoll()) {
                Configuration.globalData.auth.fullLoginURL = data.fullLoginURL;
            }
        });

        // We do not want to trigger an unauthorized error when we are getting the logged user.
        const suppressError = { errorsHandlers : { "Unauthorized": { status: 401 } } };

        if (sessionToken) {
            return SessionService.updateSessionInfo(sessionToken, suppressError).then((data) => {
                if (isCurrentPoll && !isCurrentPoll()) {
                    return;
                }
                return UserModel.fetchById(data.username).then(successCallback);
            }, noSessionHandler);
        } else {
            noSessionHandler();
        }
    };

    obj.getSuccessfulLoginUrlParams = function () {
        // The successfulLoginURL is populated by the server upon successful authentication,
        // not from window.location of the browser.
        const fullLoginURL = Configuration.globalData.auth.fullLoginURL;
        const paramString = fullLoginURL ? fullLoginURL.substring(fullLoginURL.indexOf("?") + 1) : "";
        return query.parseParameters(paramString);
    };


    obj.setSuccessURL = function (tokenId, successUrl, isCurrentPoll) {
        const promise = $.Deferred();
        let context = "";

        // RESTLoginView#handleParams has already stored this goto as it stands in the address bar, and that is
        // what the browser is sent to after login unless it is replaced here, so only the server's verdict on it
        // may stay. /json/authenticate does not judge it: it reads a goto from the request body only.
        const goto = query.parseParameters(URIUtils.getCurrentCompositeQueryString()).goto;

        const useSuccessUrl = () => {
            if (successUrl !== Constants.CONSOLE_PATH) {
                if (!Configuration.globalData.auth.urlParams) {
                    Configuration.globalData.auth.urlParams = {};
                }

                if (!gotoUrl.exists()) {
                    gotoUrl.set(successUrl);
                }
            }
            promise.resolve();
        };

        if (goto) {
            const applyValidation = (data) => {
                if (isCurrentPoll && !isCurrentPoll()) {
                    promise.resolve();
                    return;
                }
                if (!data || !redirectUrl.isHttpUrl(data.successURL)) {
                    gotoUrl.remove();
                    useSuccessUrl();
                    return;
                }
                if (data.successURL.indexOf("/") === 0 &&
                    data.successURL.indexOf(`/${Constants.context}`) !== 0) {
                    context = `/${Constants.context}`;
                }
                gotoUrl.set(encodeURIComponent(context + data.successURL));
                promise.resolve();
            };
            AuthNService.validateGotoUrl(goto).then(applyValidation, () => applyValidation());
        } else {
            useSuccessUrl();
        }
        return promise;
    };

    obj.filterUrlParams = function (params) {
        const filtered = ["arg", "authIndexType", "authIndexValue", "goto", "gotoOnFail", "ForceAuth", "locale"];
        return _.reduce(_.pick(params, filtered), (result, value, key) => `${result}&${key}=${value}`, "");
    };

    // called by commons
    obj.logout = function (successCallback, errorCallback) {
        logout.default().then(successCallback, errorCallback);
    };

    return obj;
});
