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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly;

final class IdRepoActivityCache {

    private final boolean cacheDisabled;
    private final Cache<String, Boolean> activity;
    // Guarded by this monitor together with publication and invalidation of completed values.
    private final Map<String, CountDownLatch> pending = new HashMap<>();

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
        String key = universalId.toLowerCase(Locale.ROOT);
        Boolean active = activity.getIfPresent(key);
        if (active != null) {
            return active;
        }

        CountDownLatch lookup = new CountDownLatch(1);
        while (true) {
            CountDownLatch inProgress;
            synchronized (this) {
                active = activity.getIfPresent(key);
                if (active != null) {
                    return active;
                }
                inProgress = pending.putIfAbsent(key, lookup);
            }
            if (inProgress == null) {
                break;
            }
            awaitUninterruptibly(inProgress);
        }

        try {
            active = loader.load();
            return active;
        } finally {
            synchronized (this) {
                // An update can detach this lookup while the repository read is in progress.
                if (pending.remove(key, lookup) && active != null) {
                    activity.put(key, active);
                }
            }
            lookup.countDown();
        }
    }

    synchronized void invalidate(String universalId) {
        String key = universalId.toLowerCase(Locale.ROOT);
        activity.invalidate(key);
        CountDownLatch lookup = pending.remove(key);
        if (lookup != null) {
            lookup.countDown();
        }
    }

    synchronized void invalidateAll() {
        activity.invalidateAll();
        pending.values().forEach(CountDownLatch::countDown);
        pending.clear();
    }

    @FunctionalInterface
    interface ActivityLoader {
        boolean load() throws IdRepoException, SSOException;
    }
}
