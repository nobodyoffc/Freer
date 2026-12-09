package com.fc.freer.data;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SharedDownloadTest {

    /** Records what a screen would be shown. */
    private static final class Screen implements DataSyncManager.TransferProgress {
        final List<String> seen = new CopyOnWriteArrayList<>();

        @Override
        public void onTotal(long totalBytes) {
            seen.add("total " + totalBytes);
        }

        @Override
        public void accept(long bytes) {
            seen.add("bytes " + bytes);
        }
    }

    @Test
    public void aWaitingRequestIsShownTheRunningDownloadsProgress() throws Exception {
        String key = "test-shared-" + System.nanoTime();
        String[] file = new String[1];
        AtomicInteger downloads = new AtomicInteger();
        CountDownLatch halfway = new CountDownLatch(1);
        CountDownLatch secondJoined = new CountDownLatch(1);
        Screen first = new Screen();
        Screen second = new Screen();

        Thread a = new Thread(() -> SharedDownload.run(key, first, true, p -> {
            if (file[0] != null) return file[0];
            downloads.incrementAndGet();
            ((DataSyncManager.TransferProgress) p).onTotal(1000);
            p.accept(400);
            halfway.countDown();
            await(secondJoined);
            p.accept(1000);
            file[0] = "done";
            return file[0];
        }));
        a.start();
        assertTrue(halfway.await(10, TimeUnit.SECONDS));

        Thread b = new Thread(() -> SharedDownload.run(key, second, true, p -> {
            if (file[0] != null) return file[0];
            downloads.incrementAndGet();
            return "again";
        }));
        b.start();
        long deadline = System.currentTimeMillis() + 5000;
        while ((SharedDownload.users(key) < 2 || second.seen.size() < 2)
                && System.currentTimeMillis() < deadline) Thread.sleep(5);
        assertEquals(2, SharedDownload.users(key));
        assertEquals("joining mid-download shows the total and the bytes so far at once",
                List.of("total 1000", "bytes 400"), second.seen);
        secondJoined.countDown();
        a.join(10_000);
        b.join(10_000);

        assertEquals("downloaded once", 1, downloads.get());
        assertEquals("then every update", List.of("total 1000", "bytes 400", "bytes 1000"), second.seen);
        assertEquals(List.of("total 1000", "bytes 400", "bytes 1000"), first.seen);
        assertEquals("nothing left behind", 0, SharedDownload.users(key));
    }

    @Test
    public void withoutTotalTheCallbackDoesNotAskForIt() {
        Object[] given = new Object[1];
        SharedDownload.run("test-plain-" + System.nanoTime(), bytes -> { }, false, p -> given[0] = p);
        assertFalse("asking for the total costs a request", given[0] instanceof DataSyncManager.TransferProgress);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}
