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

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.function.Function;

final class IdRepoActivityCache {

    private final Cache<String, Boolean> activity;
    private final Function<String, Lock> locks;

    IdRepoActivityCache(int maxSize, int ttlSeconds, Function<String, Lock> locks) {
        this.activity = CacheBuilder.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
                .build();
        this.locks = locks;
    }

    boolean isActive(String key, ActivityLoader loader) throws IdRepoException, SSOException {
        Boolean active = activity.getIfPresent(key);
        if (active != null) {
            return active;
        }

        Lock lock = locks.apply(key);
        lock.lock();
        try {
            active = activity.getIfPresent(key);
            if (active == null) {
                active = loader.load();
                activity.put(key, active);
            }
            return active;
        } finally {
            lock.unlock();
        }
    }

    void invalidateAfterUpdate(String key) {
        // Wait for any in-flight read to finish populating the cache before removing its result.
        Lock lock = locks.apply(key);
        lock.lock();
        try {
            invalidate(key);
        } finally {
            lock.unlock();
        }
    }

    void invalidate(String key) {
        activity.invalidate(key);
    }

    void invalidateAll() {
        activity.invalidateAll();
    }

    @FunctionalInterface
    interface ActivityLoader {
        boolean load() throws IdRepoException, SSOException;
    }
}
