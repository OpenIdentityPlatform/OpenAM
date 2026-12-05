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
 * Copyright 2014-2016 ForgeRock AS.
 * Portions Copyright 2025-2026 3A Systems, LLC.
 */

package org.forgerock.oauth2.core;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.AccessController;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.forgerock.oauth2.core.exceptions.NotFoundException;
import org.forgerock.oauth2.core.exceptions.OAuth2ProviderNotFoundException;
import org.forgerock.oauth2.core.exceptions.ServerException;
import org.forgerock.oauth2.resources.ResourceSetStore;
import org.forgerock.openam.oauth2.AgentClientRegistration;
import org.forgerock.openam.oauth2.OAuth2Constants;
import org.forgerock.openam.oauth2.OAuth2RealmResolver;
import org.forgerock.openam.oauth2.OAuthProblemException;
import org.forgerock.openam.oauth2.resources.ResourceSetStoreFactory;
import org.forgerock.openam.sm.ServiceConfigManagerFactory;
import org.forgerock.openam.utils.OpenAMSettings;
import org.forgerock.openam.utils.OpenAMSettingsImpl;
import org.forgerock.openam.utils.RealmUtils;
import org.forgerock.openam.utils.StringUtils;
import org.forgerock.services.context.Context;
import org.forgerock.util.Reject;
import org.restlet.data.Reference;

import com.iplanet.sso.SSOException;
import com.sun.identity.security.AdminTokenAction;
import com.sun.identity.shared.datastruct.CollectionHelper;
import com.sun.identity.shared.debug.Debug;
import com.sun.identity.sm.DNMapper;
import com.sun.identity.sm.SMSException;
import com.sun.identity.sm.ServiceConfig;
import com.sun.identity.sm.ServiceConfigManager;
import com.sun.identity.sm.ServiceListener;

/**
 * A factory for creating/retrieving OAuth2ProviderSettings instances.
 * <br>
 * It is up to the implementation to provide caching of OAuth2ProviderSettings instance if it wants to supported
 * multiple OAuth2 providers.
 *
 * @since 12.0.0
 */
@Singleton
public class OAuth2ProviderSettingsFactory implements ServiceListener {

    private final Debug logger = Debug.getInstance("OAuth2Provider");
    private final Map<String, OAuth2ProviderSettings> providerSettingsMap = new HashMap<>();
    private Set<URI> absoluteVerificationAddresses;
    private boolean listening;
    private final ResourceSetStoreFactory resourceSetStoreFactory;
    private final OAuth2RealmResolver realmResolver;
    private final ServiceConfigManagerFactory serviceConfigManagerFactory;
    private volatile AgentOAuth2ProviderSettings agentProviderSettings = null;

    /**
     * Constructs a new {@code OpenAMOAuth2ProviderSettingsFactory} instance.
     *
     * @param resourceSetStoreFactory Factory for creating {@code ResourceSetStore} instances.
     * @param realmResolver Used to resolve the realm.
     * @param serviceConfigManagerFactory Factory for creating {@code ServiceConfigManager} instances.
     */
    @Inject
    public OAuth2ProviderSettingsFactory(ResourceSetStoreFactory resourceSetStoreFactory,
            OAuth2RealmResolver realmResolver, ServiceConfigManagerFactory serviceConfigManagerFactory) {
        this.resourceSetStoreFactory = resourceSetStoreFactory;
        this.realmResolver = realmResolver;
        this.serviceConfigManagerFactory = serviceConfigManagerFactory;
        addServiceListener();
    }

    private void addServiceListener() {
        try {
            final ServiceConfigManager serviceConfigManager =
                    serviceConfigManagerFactory.create(OAuth2Constants.OAuth2ProviderService.NAME,
                            OAuth2Constants.OAuth2ProviderService.VERSION);
            listening = serviceConfigManager.addListener(this) != null;
            if (!listening) {
                logger.error("Could not add listener to ServiceConfigManager instance. OAuth2 provider service " +
                        "removals will not be dynamically updated");
            }
        } catch (Exception e) {
            String message = "OAuth2Utils::Unable to construct ServiceConfigManager: " + e;
            logger.error(message, e);
            throw OAuthProblemException.OAuthError.SERVER_ERROR.handle(null, message);
        }
    }

    /**
     * Gets the instance of the OAuth2ProviderSettings defined in the realm.
     *
     * @param realm The realm.
     * @return The OAuth2ProviderSettings instance.
     */
    public OAuth2ProviderSettings getRealmProviderSettings(String realm) throws NotFoundException {
        return getRealmOAuth2ProviderSettings(realm);
    }

    /** A signed-out visitor has no session or device code to identify the provider advertising an alias. */
    public synchronized boolean isConfiguredVerificationAddress(URI address) {
        if (absoluteVerificationAddresses != null) {
            return absoluteVerificationAddresses.contains(normalizeVerificationAddress(address));
        }
        Set<URI> addresses = new HashSet<>();
        try {
            ServiceConfigManager manager = serviceConfigManagerFactory.create(OAuth2Constants.OAuth2ProviderService.NAME,
                    OAuth2Constants.OAuth2ProviderService.VERSION);
            for (String realm : RealmUtils.getRealmNames(AccessController.doPrivileged(AdminTokenAction.getInstance()))) {
                ServiceConfig config = manager.getOrganizationConfig(realm, null);
                if (config == null || !config.exists()) {
                    continue;
                }
                String value = CollectionHelper.getMapAttr(config.getAttributes(),
                        OAuth2Constants.OAuth2ProviderService.DEVICE_VERIFICATION_URL);
                if (StringUtils.isNotBlank(value)) {
                    try {
                        URI uri = new URI(value);
                        if (uri.getHost() != null && uri.getRawUserInfo() == null && uri.isAbsolute()) {
                            addresses.add(normalizeVerificationAddress(uri));
                        }
                    } catch (URISyntaxException ignored) {
                        // A malformed configured URL cannot identify a public form.
                    }
                }
            }
        } catch (SMSException | SSOException e) {
            logger.warning("Unable to read configured device verification addresses", e);
            return false;
        }
        if (listening) {
            absoluteVerificationAddresses = addresses;
        }
        return addresses.contains(normalizeVerificationAddress(address));
    }

    private static URI normalizeVerificationAddress(URI address) {
        Reference target = new Reference(address);
        target.setFragment(null);
        if (target.hasQuery()) {
            target.setQuery(target.getQueryAsForm().getQueryString());
        }
        return target.normalize().toUri();
    }

    /** Whether this realm explicitly advertises the address used to open the device form. */
    public boolean advertisesVerificationAddress(String realm, URI address, boolean fixedHttpsDestination)
            throws ServerException {
        try {
            String configured = getRealmProviderSettings(realm).getVerificationUrl();
            if (StringUtils.isBlank(configured)) {
                return false;
            }
            URI advertised = new URI(configured);
            if (!advertised.isAbsolute() && !configured.startsWith("/")) {
                return false;
            }
            Reference target = new Reference(normalizeVerificationAddress(address.resolve(advertised)));
            // An HTTP alias can land on the public HTTPS port or on the route realm's fixed HTTPS address.
            Reference form = new Reference(address).normalize();
            if ("http".equalsIgnoreCase(target.getScheme()) && "https".equalsIgnoreCase(form.getScheme())) {
                target.setScheme("https");
                // Initial GET prefers an explicitly configured HTTPS alias over the fixed base.
                if (fixedHttpsDestination && advertised.getHost() != null && advertised.getRawUserInfo() == null
                        && !advertised.getHost().equalsIgnoreCase(form.getHostDomain())
                        && !isConfiguredVerificationAddress(target.toUri())) {
                    target.setHostDomain(form.getHostDomain());
                }
                target.setHostPort(form.getHostPort() == -1 ? null : form.getHostPort());
            }
            return target.normalize().toUri().equals(form.toUri());
        } catch (NotFoundException | URISyntaxException e) {
            return false;
        }
    }

    /**
     * Gets the instance of the OAuth2ProviderSettings.
     *
     * @param context The context that can be used to obtain the base deployment url.
     * @return The OAuth2ProviderSettings instance.
     */
    public OAuth2ProviderSettings get(Context context) throws NotFoundException {
        return getRealmOAuth2ProviderSettings(realmResolver.resolveFrom(context));
    }

    /**
     * Gets the instance of the OAuth2ProviderSettings
     *
     * @param request The OAuth2 request.
     * @return The OAuth2ProviderSettings instance.
     */
    public OAuth2ProviderSettings get(OAuth2Request request) throws NotFoundException {
        return isAgentRequest(request)
                ? getAgentOAuth2ProviderSettings()
                : getRealmOAuth2ProviderSettings(realmResolver.resolveFrom(request));
    }

    private boolean isAgentRequest(OAuth2Request request) {
        return (request.getClientRegistration() instanceof AgentClientRegistration);
    }

    private OAuth2ProviderSettings getAgentOAuth2ProviderSettings() {
        if (agentProviderSettings == null) {
            agentProviderSettings = new AgentOAuth2ProviderSettings();
        }
        return agentProviderSettings;
    }

    private OAuth2ProviderSettings getRealmOAuth2ProviderSettings(String realm) throws OAuth2ProviderNotFoundException {
        Reject.ifNull(realm, "realm cannot be null");
        synchronized (providerSettingsMap) {
            OAuth2ProviderSettings providerSettings = providerSettingsMap.get(realm);
            if (providerSettings == null) {
                ResourceSetStore resourceSetStore = resourceSetStoreFactory.create(realm);
                OpenAMSettings settings = new OpenAMSettingsImpl(OAuth2Constants.OAuth2ProviderService.NAME,
                        OAuth2Constants.OAuth2ProviderService.VERSION);
                providerSettings = new RealmOAuth2ProviderSettings(settings, realm,
                        resourceSetStore, serviceConfigManagerFactory);
                if (providerSettings.exists()) {
                    providerSettingsMap.put(realm, providerSettings);
                } else {
                    throw new OAuth2ProviderNotFoundException("No OpenID Connect provider for realm " + realm);
                }
            }
            return providerSettings;
        }
    }

    @Override
    public synchronized void schemaChanged(String serviceName, String version) {
        absoluteVerificationAddresses = null;
    }

    @Override
    public synchronized void globalConfigChanged(String serviceName, String version, String groupName,
                                    String serviceComponent, int type) {
        absoluteVerificationAddresses = null;
    }

    @Override
    public synchronized void organizationConfigChanged(String serviceName, String version, String orgName, String groupName,
            String serviceComponent, int type) {
        absoluteVerificationAddresses = null;
        if (type == ServiceListener.REMOVED) {
            String realm = DNMapper.orgNameToRealmName(orgName);
            logger.message("Removing OAuth2 provider for realm {}", realm);
            synchronized (providerSettingsMap) {
                providerSettingsMap.remove(realm);
            }
        }
    }
}