package com.fc.freer.im.dock;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.fc.fc_ajdk.data.fcData.DockItem;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.message.FapiResponse;
import com.tencent.mmkv.MMKV;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** What a login has not taken in from a DOCK, the next one gets. */
@RunWith(AndroidJUnit4.class)
public class DockFetchSchedulerTest {

    private static final String URL = "fudp://dock.test:1", ROOM = "room1";
    private final String me = "Ftest" + System.nanoTime();
    private final List<DockItem> stored = new ArrayList<>();
    private final List<String> got = new ArrayList<>();
    /** Whether the user leaves while the DOCK's answer is on its way. */
    private boolean leaves;

    /** A DOCK with {@link #stored}, oldest first. */
    private final class Dock extends FapiClient {
        private final DockFetchScheduler asker;

        Dock(DockFetchScheduler asker) {
            super(null, "peer", "sid");
            this.asker = asker;
        }

        @Override
        public FapiResponse dockFetch(List<String> recipientIds, Fcdsl fcdsl) {
            long after = fcdsl.getAfter() == null ? 0 : Long.parseLong(fcdsl.getAfter().get(0));
            List<DockItem> page = stored.stream().filter(i -> i.getCreateTime() > after).collect(Collectors.toList());
            if (leaves) asker.running = false;
            FapiResponse response = new FapiResponse();
            response.setCode(0);
            response.setData(page);
            if (!page.isEmpty()) {
                DockItem last = page.get(page.size() - 1);
                response.setLast(List.of(String.valueOf(last.getCreateTime()), last.getId()));
            }
            return response;
        }
    }

    @Before
    public void setUp() {
        MMKV.initialize(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }

    private void put(long time) {
        DockItem item = new DockItem();
        item.setId("item" + time);
        item.setCreateTime(time);
        stored.add(item);
    }

    /** One login that fetches once. */
    private DockFetchScheduler login() {
        FapiClient[] client = new FapiClient[1];
        DockFetchScheduler s = new DockFetchScheduler(new DockServiceRegistry(me) {
            @Override
            public FapiClient getClientForDock(String dockUrl) {
                return client[0];
            }
        }, me);
        client[0] = new Dock(s);
        s.setCallback(new DockFetchScheduler.FetchCallback() {
            @Override
            public boolean onItemsFetched(List<DockItem> items, String dockUrl) {
                if (!s.running) return false;
                for (DockItem i : items) got.add(i.getId());
                return true;
            }

            @Override
            public void onFetchError(String dockUrl, String error) {
                fail(error);
            }
        });
        s.running = true;
        s.fetchFromDock(URL, List.of(me, ROOM));
        return s;
    }

    @Test
    public void whatArrivesDuringALogoutIsFetchedAtTheNextLogin() {
        put(1);
        login();
        assertEquals(List.of("item1"), got);

        put(2);
        leaves = true;
        login();
        assertEquals("nobody took it", List.of("item1"), got);

        leaves = false;
        login();
        assertEquals(List.of("item1", "item2"), got);
        login();
        assertEquals("once is enough", List.of("item1", "item2"), got);
    }

    @Test
    public void aChatCanBeFetchedAgainFromTheStart() {
        put(1);
        put(2);
        DockFetchScheduler s = login();
        got.clear();
        put(3);
        s.fetchAgain(URL, ROOM);
        s.fetchFromDock(URL, List.of(me, ROOM));
        assertEquals(List.of("item1", "item2", "item3"), got);
        got.clear();
        s.fetchFromDock(URL, List.of(me, ROOM));
        assertEquals(List.of(), got);
    }
}
