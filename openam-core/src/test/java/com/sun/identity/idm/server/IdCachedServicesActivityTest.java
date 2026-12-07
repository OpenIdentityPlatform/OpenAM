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

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import org.testng.annotations.Test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class IdCachedServicesActivityTest {

    @Test
    public void shouldDiscardActivityReadBeforeProfileUpdate() throws Exception {
        String key = "test-user";
        ReentrantLock lock = new ReentrantLock();
        IdRepoActivityCache cache = new IdRepoActivityCache(100, 120, ignored -> lock);
        AtomicBoolean storedActivity = new AtomicBoolean(false);
        CountDownLatch loadedActivity = new CountDownLatch(1);
        Semaphore resumeReader = new Semaphore(0);

        FutureTask<Boolean> readActivity = new FutureTask<>(() -> cache.isActive(key, () -> {
            boolean activity = storedActivity.get();
            loadedActivity.countDown();
            resumeReader.acquireUninterruptibly();
            return activity;
        }));
        FutureTask<Void> updateProfile = new FutureTask<>(() -> {
            storedActivity.set(true);
            cache.invalidateAfterUpdate(key);
            return null;
        });
        Thread reader = new Thread(readActivity, "activity-reader");
        Thread writer = new Thread(updateProfile, "profile-writer");

        reader.start();
        try {
            assertTrue(loadedActivity.await(10, SECONDS), "Reader did not load activity from the store");
            writer.start();
            long deadline = System.nanoTime() + SECONDS.toNanos(10);
            while (!lock.hasQueuedThread(writer) && !updateProfile.isDone()) {
                assertTrue(System.nanoTime() - deadline < 0, "Writer did not reach cache invalidation");
                Thread.sleep(1);
            }
        } finally {
            resumeReader.release();
        }

        assertFalse(readActivity.get(10, SECONDS), "The in-flight read should return the original activity");
        updateProfile.get(10, SECONDS);
        assertTrue(cache.isActive(key, storedActivity::get), "The cache still reports the user as inactive");
    }
}
