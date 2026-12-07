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
 * Copyright 2026 3A Systems LLC.
 */

package com.sun.identity.idm.server;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.iplanet.sso.SSOException;
import com.sun.identity.idm.IdRepoException;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

final class IdRepoActivityCache {

    private final Cache<String, Entry> activity;

    IdRepoActivityCache(int maxSize, int ttlSeconds) {
        this.activity = CacheBuilder.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
                .build();
    }

    boolean isActive(String universalId, ActivityLoader loader) throws IdRepoException, SSOException {
        String key = universalId.toLowerCase(Locale.ROOT);
        Entry entry = activity.getIfPresent(key);
        if (entry == null) {
            entry = activity.asMap().computeIfAbsent(key, ignored -> new Entry());
        }
        Boolean active = entry.active;
        if (active != null) {
            return active;
        }
        synchronized (entry) {
            if (entry.active == null) {
                entry.active = loader.load();
                // Start the TTL at publication only if invalidation did not detach this entry.
                activity.asMap().replace(key, entry, entry);
            }
            return entry.active;
        }
    }

    void invalidate(String universalId) {
        activity.invalidate(universalId.toLowerCase(Locale.ROOT));
    }

    private static final class Entry {
        private volatile Boolean active;
    }

    void invalidateAll() {
        activity.invalidateAll();
    }

    @FunctionalInterface
    interface ActivityLoader {
        boolean load() throws IdRepoException, SSOException;
    }
}
