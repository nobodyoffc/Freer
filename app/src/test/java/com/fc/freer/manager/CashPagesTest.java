package com.fc.freer.manager;

import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fchData.Cash;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.fc_ajdk.fapi.FapiCode;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fapi.message.FapiResponse;
import com.fc.freer.initiate.ClientGroup;
import com.fc.freer.utils.ApiCenter;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

public class CashPagesTest {
    private static final String FID = "owner";

    private static final class Client extends FapiClient {
        final List<String> calls = new ArrayList<>();
        final List<List<String>> cursors = new ArrayList<>();
        final Queue<FapiResponse> pages = new LinkedList<>();

        Client(FapiResponse... replies) {
            super(null,"peer","sid");
            pages.addAll(Arrays.asList(replies));
        }

        @Override public FapiResponse query(String api, Fcdsl query) {
            assertEquals("cash",query.getEntity());
            calls.add(api);
            cursors.add(query.getAfter());
            return pages.remove();
        }

        @Override public FapiResponse getLastResponse() {
            throw new AssertionError("Pagination cannot use another request's response");
        }

        @Override public Map<String,List<Cash>> unconfirmedCashes(List<String> fids) {
            return null;
        }
    }

    private static FapiResponse page(int start, int size, long total) {
        List<Cash> rows = new ArrayList<>();
        for (int i=0; i<size; i++) {
            Cash cash = new Cash();
            cash.setId("coin-" + (start+i));
            cash.setOwner(FID);
            cash.setValid(true);
            cash.setLastHeight(90L);
            cash.setValue(1000L);
            rows.add(cash);
        }
        return FapiResponse.success("id",rows,(long)size,total,List.of("cursor-"+(start+size)));
    }

    private static FapiResponse failure() {
        return FapiResponse.error("id",FapiCode.INTERNAL_ERROR,"Search failed");
    }

    @Test public void bothApisReturnAll125RowsOrNone() {
        for (boolean valid : List.of(true,false)) {
            Client ok = new Client(page(0,100,125),page(100,25,125));
            CashPages.Batch batch = CashPages.read(ok,FID,null,valid,!valid,100,2);
            assertEquals(125,batch.rows().size());
            assertFalse(batch.more());
            assertEquals(List.of("cursor-100"),ok.cursors.get(1));
            assertEquals(Collections.nCopies(2,valid ? "base.cashValid" : "base.search"),ok.calls);

            for (FapiResponse bad : Arrays.asList(failure(),null,FapiResponse.error("id",404,"No data found"),
                    page(100,24,125),page(100,25,126),page(0,25,125))) {
                Client interrupted = new Client(page(0,100,125),bad);
                assertNull(CashPages.read(interrupted,FID,null,valid,!valid,100,2));
                assertEquals(2,interrupted.calls.size());
            }
        }
    }

    @Test public void missingOrStalledCursorAndWrongCountsAreRejected() {
        FapiResponse first = page(0,2,6);
        first.setLast(null);
        assertNull(CashPages.read(new Client(first),FID,null,true,false,2,2));
        first = page(0,2,6);
        FapiResponse second = page(2,2,6);
        second.setLast(first.getLast());
        assertNull(CashPages.read(new Client(first,second),FID,null,true,false,2,2));
        first.setGot(1L);
        assertNull(CashPages.read(new Client(first),FID,null,true,false,2,2));
    }

    @Test public void emptyFirstPageStillAllowsMempoolOverlayAndFailureDoesNot() {
        FapiResponse empty = FapiResponse.error("id",FapiCode.NOT_FOUND,"No data found");
        assertTrue(CashPages.read(new Client(empty),FID,null,false,true,100,2).rows().isEmpty());
        assertNull(CashPages.rollback(new Client(empty),FID,70,10));
        empty.setGot(0L);
        empty.setTotal(0L);
        assertTrue(CashPages.read(new Client(empty),FID,null,true,false,100,2).rows().isEmpty());
        assertTrue(CashPages.rollback(new Client(empty),FID,70,10).rows().isEmpty());
        assertNull(CashPages.read(new Client(failure()),FID,null,true,false,100,2));
    }

    @Test public void normalIncrementalPageLimitAndResumeArePreserved() {
        Client client = new Client(page(0,100,225),page(100,100,225));
        var batch = CashPages.read(client,FID,null,true,false,100,2);
        assertTrue(batch.more());
        assertEquals(200,batch.rows().size());
        var next = new Client(page(200,25,225));
        var end = CashPages.read(next,FID,batch.last().getLast(),true,false,100,2);
        assertEquals(List.of("cursor-200"),next.cursors.get(0));
        assertEquals(25,end.rows().size());
        assertFalse(end.more());
    }

    private static void withManager(Client client, java.lang.reflect.InvocationHandler handler,
                                    java.util.function.Consumer<CashManager> test) throws Exception {
        // Exercise CashManager itself with no network, real wallet or persistent database.
        var ctor = CashManager.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var manager = ctor.newInstance();
        manager.setLiveFid(FID);
        var db = CashManager.class.getDeclaredField("cashDB");
        db.setAccessible(true);
        db.set(manager, Proxy.newProxyInstance(LocalDB.class.getClassLoader(),new Class<?>[]{LocalDB.class},handler));
        var key = Service.ServiceType.FAPI_No1_NrC7;
        var groups = ApiCenter.class.getDeclaredField("clientGroupMap");
        groups.setAccessible(true);
        ApiCenter center = ApiCenter.getInstance();
        Object old = groups.get(center);
        try {
            groups.set(center,Map.of(key,new ClientGroup(key) {
                @Override public Object getClient() { return client; }
            }));
            test.accept(manager);
        } finally {
            groups.set(center,old);
        }
    }

    @Test public void failedRefreshAndRollbackLeaveCashAndSyncStateUntouched() throws Exception {
        Client client = new Client(page(0,100,125),failure(),page(0,10,13),failure(),
                page(0,100,225),page(100,100,225),failure(),
                page(0,100,225),failure());
        withManager(client,(proxy,method,args) -> {
            if (method.getName().equals("getStateLong")) return 100L;
            throw new AssertionError("Unexpected database access: "+method.getName());
        },manager -> {
            assertEquals(-1,manager.freshValidCashDB(null));
            assertEquals(-1,manager.rollBack(null));
            assertEquals(List.of("base.cashValid","base.cashValid","base.search","base.search"),client.calls);
            assertEquals(-1,manager.freshValidCashDB(null));
            assertFalse(manager.refreshCashForRetry(null));
            assertEquals(9,client.calls.size());
        });
    }

    @Test public void retryInstallsNewest200AndLeavesTheRestAsEarlierHistory() throws Exception {
        Client client = new Client(page(0,100,225),page(100,100,225));
        Map<String,String> states = new HashMap<>();
        List<String> writes = new ArrayList<>();
        withManager(client,(proxy,method,args) -> {
            writes.add(method.getName());
            switch (method.getName()) {
                case "putState": states.put(String.valueOf(args[0]),String.valueOf(args[1])); return null;
                case "insertAll": assertEquals(200,((List<?>)args[0]).size()); return 200;
                default: return null;
            }
        },manager -> assertTrue(manager.refreshCashForRetry(null)));
        assertEquals(2,client.calls.size());
        assertEquals("clear",writes.get(0));
        assertEquals("true",states.get(DatabaseManager.HAS_MORE_EARLIER));
    }

    @Test public void emptyWalletCanStillDiscoverItsFirstPayment() throws Exception {
        FapiResponse empty = FapiResponse.error("id",FapiCode.NOT_FOUND,"No data found");
        empty.setGot(0L);
        empty.setTotal(0L);
        Client client = new Client(empty,FapiResponse.error("id",404,"No data found"));
        var fetch = CashManager.class.getDeclaredMethod("fetchAllCash",android.content.Context.class,
                List.class,boolean.class,boolean.class);
        fetch.setAccessible(true);
        withManager(client,(proxy,method,args) -> {
            throw new AssertionError("Unexpected checkpoint change: "+method.getName());
        },manager -> {
            try {
                assertEquals(List.of(),fetch.invoke(manager,null,null,true,false));
                assertEquals(List.of(),fetch.invoke(manager,null,List.of("cursor"),true,false));
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
        });
    }

    @Test public void explicitRebuildWaitsForAll225RowsBeforeClearing() throws Exception {
        Client client = new Client(page(0,100,225),page(100,100,225),page(200,25,225));
        List<String> writes = new ArrayList<>();
        withManager(client,(proxy,method,args) -> {
            assertEquals(3,client.calls.size());
            writes.add(method.getName());
            if (method.getName().equals("insertAll")) {
                assertEquals(225,((List<?>)args[0]).size());
                return 225;
            }
            return null;
        },manager -> assertEquals(225,manager.freshValidCashDB(null)));
        assertEquals("clear",writes.get(0));
        assertTrue(writes.contains("insertAll"));
        assertEquals("commit",writes.get(writes.size()-1));
    }

    @Test public void completedRollbackRestoresValidOutputsAndRemovesSpentOnes() throws Exception {
        FapiResponse history = page(0,2,2);
        ((Cash)((List<?>)history.getData()).get(1)).setValid(false);
        Client client = new Client(history,page(0,0,1));
        Map<String,String> changes = new HashMap<>();
        withManager(client,(proxy,method,args) -> {
            switch (method.getName()) {
                case "getStateLong": return 100L;
                case "getList": return List.of();
                case "addAll":
                case "remove":
                    for (Object item : (List<?>)args[0]) changes.put(((Cash)item).getId(),method.getName());
                    break;
            }
            return null;
        },manager -> assertEquals(1,manager.rollBack(null)));
        assertEquals(Map.of("coin-0","addAll","coin-1","remove"),changes);
    }
}
