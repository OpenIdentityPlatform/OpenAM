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
import com.sun.identity.idm.IdRepoException;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicLong;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class IdCachedServicesActivityTest {

    @DataProvider
    public Object[][] disabledCaches() {
        return new Object[][] { { 1, 0 }, { 0, 120 } };
    }

    @Test(dataProvider = "disabledCaches")
    public void shouldRunConcurrentLookupsWhenActivityCachingIsDisabled(int maxSize, int ttlSeconds) throws Exception {
        IdRepoActivityCache cache = new IdRepoActivityCache(maxSize, ttlSeconds);
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        IdRepoActivityCache.ActivityLoader loader = () -> {
            started.countDown();
            awaitUninterruptibly(release);
            return true;
        };
        FutureTask<Boolean> first = new FutureTask<>(() -> cache.isActive("iris", loader));
        FutureTask<Boolean> second = new FutureTask<>(() -> cache.isActive("iris", loader));
        new Thread(first, "first-activity-reader").start();
        new Thread(second, "second-activity-reader").start();
        try {
            assertTrue(started.await(5, SECONDS), "Both repository lookups should start before either finishes");
        } finally {
            release.countDown();
        }
        assertTrue(first.get(5, SECONDS));
        assertTrue(second.get(5, SECONDS));
    }

    @Test
    public void shouldStartActivityTtlAfterTheLookupCompletes() throws Exception {
        AtomicLong nanos = new AtomicLong();
        Ticker ticker = new Ticker() {
            @Override
            public long read() {
                return nanos.get();
            }
        };
        IdRepoActivityCache cache = new IdRepoActivityCache(1, 1, ticker);
        assertTrue(cache.isActive("iris", () -> {
            nanos.addAndGet(SECONDS.toNanos(2));
            return true;
        }));
        assertTrue(cache.isActive("iris", () -> false), "A successful slow lookup should still be cached");
        nanos.addAndGet(SECONDS.toNanos(1));
        assertFalse(cache.isActive("iris", () -> false), "The cached activity should expire after publication");
    }

    @Test
    public void shouldKeepCachedActivityWhenAnotherLookupFails() throws Exception {
        IdRepoActivityCache cache = new IdRepoActivityCache(1, 120);
        assertTrue(cache.isActive("iris", () -> true));
        expectThrows(IdRepoException.class, () -> cache.isActive("joe", () -> {
            throw new IdRepoException();
        }));
        assertTrue(cache.isActive("iris", () -> false), "A failed lookup should not evict a cached result");
        assertTrue(cache.isActive("joe", () -> true), "A failed lookup should allow another attempt");
    }

    @Test
    public void shouldRunConcurrentLookupsWhenAnActivityLookupFails() throws Exception {
        IdRepoActivityCache cache = new IdRepoActivityCache(100, 120);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        IdRepoException failure = new IdRepoException();
        FutureTask<Boolean> first = new FutureTask<>(() -> cache.isActive("iris", () -> {
            started.countDown();
            awaitUninterruptibly(release);
            return true;
        }));
        FutureTask<Boolean> second = new FutureTask<>(() -> cache.isActive("iris", () -> {
            throw failure;
        }));
        new Thread(first, "first-activity-reader").start();
        try {
            assertTrue(started.await(5, SECONDS), "The first lookup should start");
            new Thread(second, "second-activity-reader").start();
            ExecutionException returned = expectThrows(ExecutionException.class, () -> second.get(5, SECONDS));
            assertSame(returned.getCause(), failure);
        } finally {
            release.countDown();
        }
        assertTrue(first.get(5, SECONDS));
        assertTrue(cache.isActive("iris", () -> false), "The successful lookup should still populate the cache");
    }

    @Test
    public void shouldDiscardActivityReadBeforeGlobalInvalidation() throws Exception {
        IdRepoActivityCache cache = new IdRepoActivityCache(1, 120);
        assertFalse(cache.isActive("iris", () -> {
            cache.invalidateAll();
            return false;
        }));
        assertTrue(cache.isActive("iris", () -> true), "The lookup should not repopulate the cleared cache");
    }

    @Test
    public void shouldDiscardActivityReadBeforeChangeNotification() throws Exception {
        String key = "id=iris,ou=user,dc=example";
        IdRepoActivityCache cache = new IdRepoActivityCache(100, 120);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch resumeReader = new CountDownLatch(1);
        FutureTask<Boolean> read = new FutureTask<>(() -> cache.isActive(key, () -> {
            loading.countDown();
            try {
                assertTrue(resumeReader.await(10, SECONDS), "Reader was not released after invalidation");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            return false;
        }));
        new Thread(read, "activity-reader").start();
        try {
            assertTrue(loading.await(10, SECONDS), "Reader did not start the lookup");
            cache.invalidate(key);
            assertTrue(cache.isActive(key, () -> true), "The updated activity should be visible immediately");
        } finally {
            resumeReader.countDown();
        }
        assertFalse(read.get(10, SECONDS));
        assertTrue(cache.isActive(key, () -> true), "Reader repopulated activity after notification");
    }

    @Test
    public void shouldDiscardInvalidatedActivityBeforeAnyFreshRead() throws Exception {
        String key = "id=iris,ou=user,dc=example";
        IdRepoActivityCache cache = new IdRepoActivityCache(100, 120);

        assertFalse(cache.isActive(key, () -> {
            cache.invalidate(key);
            return false;
        }));

        assertTrue(cache.isActive(key, () -> true), "The first lookup after invalidation should read updated activity");
    }

    @DataProvider
    public Object[][] mixedCaseNames() {
        return new Object[][] {
                { "iris", "IRIS" },
                { "\u039F\u03A3", "\u03BF\u03C3" }
        };
    }

    @Test(dataProvider = "mixedCaseNames")
    public void shouldUseTheSameActivityKeyForMixedCaseIdentifiers(String storedName, String suppliedName)
            throws Exception {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            IdRepoActivityCache cache = new IdRepoActivityCache(100, 120);
            String storedId = "id=" + storedName + ",ou=user,dc=example";
            String suppliedId = "id=" + suppliedName + ",ou=user,dc=example";
            assertFalse(cache.isActive(storedId, () -> false));
            assertFalse(cache.isActive(suppliedId, () -> true), "Case variants should share a cached value");
            cache.invalidate(suppliedId);
            assertTrue(cache.isActive(storedId, () -> true), "Update should invalidate the directory spelling");
        } finally {
            Locale.setDefault(original);
        }
    }
}
