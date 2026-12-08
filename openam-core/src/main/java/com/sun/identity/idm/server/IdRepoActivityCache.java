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

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.iplanet.sso.SSOException;
import com.sun.identity.idm.IdRepoException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class IdRepoActivityCache {

    private final boolean cacheDisabled;
    private final Cache<ActivityKey, Boolean> activity;
    // Guarded by this monitor together with publication and invalidation of completed values.
    private final Map<ActivityKey, PendingLookups> pending = new HashMap<>();

    IdRepoActivityCache(int maxSize, int ttlSeconds) {
        this(maxSize, ttlSeconds, Ticker.systemTicker());
    }

    IdRepoActivityCache(int maxSize, int ttlSeconds, Ticker ticker) {
        this.cacheDisabled = maxSize == 0 || ttlSeconds == 0;
        this.activity = CacheBuilder.newBuilder()
                .ticker(ticker)
                .maximumSize(maxSize)
                .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
                .build();
    }

    boolean isActive(String universalId, ActivityLoader loader) throws IdRepoException, SSOException {
        if (cacheDisabled) {
            return loader.load();
        }
        ActivityKey key = new ActivityKey(universalId);
        Boolean active = activity.getIfPresent(key);
        if (active != null) {
            return active;
        }

        PendingLookups lookups;
        synchronized (this) {
            active = activity.getIfPresent(key);
            if (active != null) {
                return active;
            }
            lookups = pending.computeIfAbsent(key, ignored -> new PendingLookups());
            lookups.readers++;
        }

        try {
            active = loader.load();
            return active;
        } finally {
            synchronized (this) {
                lookups.readers--;
                // The first success closes the group. Invalidation can detach it earlier.
                if (active != null || lookups.readers == 0) {
                    boolean stillPending = pending.remove(key, lookups);
                    if (stillPending && active != null) {
                        activity.put(key, active);
                    }
                }
            }
        }
    }

    synchronized void invalidate(String universalId) {
        ActivityKey key = new ActivityKey(universalId);
        activity.invalidate(key);
        pending.remove(key);
    }

    synchronized void invalidateAll() {
        activity.invalidateAll();
        pending.clear();
    }

    private static final class PendingLookups {
        private int readers;
    }

    private static final class ActivityKey {
        private final String universalId;
        private final int hash;

        private ActivityKey(String universalId) {
            this.universalId = universalId;
            // Use the simple Unicode case mappings used by equalsIgnoreCase.
            int foldedHash = 0;
            for (int offset = 0; offset < universalId.length(); ) {
                int codePoint = universalId.codePointAt(offset);
                foldedHash = 31 * foldedHash + Character.toLowerCase(Character.toUpperCase(codePoint));
                offset += Character.charCount(codePoint);
            }
            hash = foldedHash;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ActivityKey && universalId.equalsIgnoreCase(((ActivityKey) other).universalId);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    @FunctionalInterface
    interface ActivityLoader {
        boolean load() throws IdRepoException, SSOException;
    }
}
