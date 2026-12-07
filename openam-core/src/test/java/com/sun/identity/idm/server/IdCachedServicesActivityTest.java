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

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

import org.testng.annotations.Test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class IdCachedServicesActivityTest {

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
    public void shouldUseTheSameActivityKeyForMixedCaseIdentifiers() throws Exception {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            IdRepoActivityCache cache = new IdRepoActivityCache(100, 120);
            String storedId = "id=iris,ou=user,dc=example";
            String suppliedId = "id=IRIS,ou=user,dc=example";
            assertFalse(cache.isActive(storedId, () -> false));
            assertFalse(cache.isActive(suppliedId, () -> true), "Case variants should share a cached value");
            cache.invalidate(suppliedId);
            assertTrue(cache.isActive(storedId, () -> true), "Update should invalidate the directory spelling");
        } finally {
            Locale.setDefault(original);
        }
    }
}
