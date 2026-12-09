package com.fc.freer.utils;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class KeyedLockTest {

    /** The pattern the callers use: check for the result, else make it, under the key's lock. */
    @Test
    public void aSecondCallerWaitsAndFindsTheFirstOnesResult() throws Exception {
        AtomicInteger downloads = new AtomicInteger();
        String[] file = new String[1];
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Runnable fetch = () -> KeyedLock.with("same", () -> {
            if (file[0] != null) return file[0];
            downloads.incrementAndGet();
            entered.countDown();
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            file[0] = "done";
            return file[0];
        });
        Thread first = new Thread(fetch);
        Thread second = new Thread(fetch);
        first.start();
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        second.start();
        long deadline = System.currentTimeMillis() + 5000;
        while (second.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) Thread.sleep(5);
        assertEquals("the second caller waits", Thread.State.BLOCKED, second.getState());
        release.countDown();
        first.join(10_000);
        second.join(10_000);
        assertEquals("made once", 1, downloads.get());
        assertEquals(0, KeyedLock.active());
    }

    @Test
    public void differentKeysRunAtTheSameTime() throws Exception {
        CountDownLatch both = new CountDownLatch(2);
        Runnable a = () -> KeyedLock.with("a", () -> { both.countDown(); return await(both); });
        Runnable b = () -> KeyedLock.with("b", () -> { both.countDown(); return await(both); });
        Thread ta = new Thread(a);
        Thread tb = new Thread(b);
        ta.start();
        tb.start();
        ta.join(10_000);
        tb.join(10_000);
        assertEquals("both were inside at once", 0, both.getCount());
        assertEquals(0, KeyedLock.active());
    }

    @Test
    public void theEntryIsReleasedWhenTheWorkThrows() {
        try {
            KeyedLock.with("throws", () -> { throw new IllegalStateException("boom"); });
            fail();
        } catch (IllegalStateException expected) {
            // fine
        }
        assertEquals(0, KeyedLock.active());
    }

    private static Boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}
