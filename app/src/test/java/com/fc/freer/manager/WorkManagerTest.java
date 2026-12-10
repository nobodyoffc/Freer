package com.fc.freer.manager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fc.freer.work.WorkKind;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class WorkManagerTest {
    private static final String DID = "ab".repeat(32);
    private static final String ID = "cd".repeat(32);

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static WorkManager.Fields fields(String title, String did, String lang, List<String> authors,
                                             String format, String summary, List<String> locas) {
        WorkManager.Fields f = new WorkManager.Fields();
        f.title = title;
        f.did = did;
        f.lang = lang;
        f.authors = authors;
        f.format = format;
        f.summary = summary;
        f.locas = locas;
        return f;
    }

    @Test
    public void publishIsFeip24AndOmitsBlanksAndTheSubject() {
        JsonObject feip = parse(WorkManager.publishJson(WorkKind.IMAGE, fields("Logo", DID, "",
                Collections.emptyList(), "image/png", "  ", Collections.singletonList("(sid)" + ID))));
        assertEquals("FEIP", feip.get("type").getAsString());
        assertEquals("24", feip.get("sn").getAsString());
        assertEquals("Image", feip.get("name").getAsString());
        JsonObject data = feip.getAsJsonObject("data");
        assertEquals("publish", data.get("op").getAsString());
        assertEquals(DID, data.get("did").getAsString());
        assertEquals("image/png", data.get("format").getAsString());
        assertEquals("(sid)" + ID, data.getAsJsonArray("locas").get(0).getAsString());
        assertFalse(data.has("imageId"));
        assertFalse(data.has("lang"));
        assertFalse(data.has("summary"));
        assertFalse(data.has("authors"));
    }

    @Test
    public void updateNamesTheImageAndCarriesEveryField() {
        List<String> authors = Arrays.asList("A", "B");
        JsonObject data = parse(WorkManager.updateJson(WorkKind.IMAGE, ID, fields("Logo 2", DID, "en", authors,
                "image/webp", "new", Collections.singletonList("(sid)x")))).getAsJsonObject("data");
        assertEquals("update", data.get("op").getAsString());
        assertEquals(ID, data.get("imageId").getAsString());
        assertEquals("Logo 2", data.get("title").getAsString());
        assertEquals(DID, data.get("did").getAsString());
        assertEquals("en", data.get("lang").getAsString());
        assertEquals(2, data.getAsJsonArray("authors").size());
        assertEquals("new", data.get("summary").getAsString());
    }

    @Test
    public void deleteAndRecoverTakeAList() {
        JsonObject delete = parse(WorkManager.deleteJson(WorkKind.IMAGE, Collections.singletonList(ID)))
                .getAsJsonObject("data");
        assertEquals("delete", delete.get("op").getAsString());
        assertEquals(ID, delete.getAsJsonArray("imageIds").get(0).getAsString());
        JsonObject recover = parse(WorkManager.recoverJson(WorkKind.IMAGE, Collections.singletonList(ID)))
                .getAsJsonObject("data");
        assertEquals("recover", recover.get("op").getAsString());
    }

    @Test
    public void eachKindIsItsOwnProtocolAndSpellsItsOwnSubject() {
        String[][] expected = {{"21", "Text", "textId", "textIds"}, {"24", "Image", "imageId", "imageIds"},
                {"25", "Video", "videoId", "videoIds"}};
        WorkKind[] kinds = {WorkKind.TEXT, WorkKind.IMAGE, WorkKind.VIDEO};
        for (int i = 0; i < kinds.length; i++) {
            WorkKind kind = kinds[i];
            JsonObject feip = parse(WorkManager.updateJson(kind, ID, fields("t", DID, null, null, null, null, null)));
            assertEquals(expected[i][0], feip.get("sn").getAsString());
            assertEquals(expected[i][1], feip.get("name").getAsString());
            JsonObject data = feip.getAsJsonObject("data");
            for (String other : new String[]{"textId", "imageId", "videoId"}) {
                assertEquals(kind + " " + other, other.equals(expected[i][2]), data.has(other));
            }
            JsonObject delete = parse(WorkManager.deleteJson(kind, Collections.singletonList(ID)))
                    .getAsJsonObject("data");
            assertTrue(delete.has(expected[i][3]));
        }
    }

    @Test
    public void onlyTextHasTypeAndAnImageHasNoCover() {
        WorkManager.Fields f = fields("t", DID, null, null, null, null, null);
        f.type = "essay";
        f.cover = ID;
        JsonObject text = parse(WorkManager.publishJson(WorkKind.TEXT, f)).getAsJsonObject("data");
        assertEquals("essay", text.get("type").getAsString());
        assertEquals(ID, text.get("cover").getAsString());
        JsonObject video = parse(WorkManager.publishJson(WorkKind.VIDEO, f)).getAsJsonObject("data");
        assertFalse(video.has("type"));
        assertEquals(ID, video.get("cover").getAsString());
        JsonObject image = parse(WorkManager.publishJson(WorkKind.IMAGE, f)).getAsJsonObject("data");
        assertFalse(image.has("type"));
        assertFalse(image.has("cover"));
    }

    @Test
    public void splitListTrimsAndDropsRepeats() {
        assertEquals(Arrays.asList("A", "B", "C"), WorkManager.splitList(" A, B，A\nC ,"));
    }

    @Test
    public void opReturnLimitIsMeasuredInBytes() {
        assertTrue(WorkManager.fitsOpReturn(WorkManager.publishJson(WorkKind.TEXT,
                fields("t", DID, null, null, null, "x", null))));
        String big = "图".repeat(1400); // 4200 bytes in UTF-8, 1400 chars
        assertFalse(WorkManager.fitsOpReturn(WorkManager.publishJson(WorkKind.TEXT,
                fields("t", DID, null, null, null, big, null))));
    }

    @Test
    public void rateNamesTheSubjectAndDropsABlankCause() {
        JsonObject feip = parse(WorkManager.rateJson(WorkKind.VIDEO, ID, 4, "  "));
        assertEquals("25", feip.get("sn").getAsString());
        JsonObject data = feip.getAsJsonObject("data");
        assertEquals("rate", data.get("op").getAsString());
        assertEquals(ID, data.get("videoId").getAsString());
        assertEquals(4, data.get("rate").getAsInt());
        assertFalse(data.has("cause"));
        JsonObject withCause = parse(WorkManager.rateJson(WorkKind.TEXT, ID, 5, " good ")).getAsJsonObject("data");
        assertEquals(ID, withCause.get("textId").getAsString());
        assertEquals("good", withCause.get("cause").getAsString());
    }

    @Test
    public void searchKeepsPublisherAndDeletedClausesTogether() {
        JsonObject deleted = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.listFcdsl(
                WorkKind.TEXT, WorkManager.Tab.DELETED, "FID1", "cat", null, null, false, null, 20)));
        JsonObject query = deleted.getAsJsonObject("query");
        assertEquals("cat", query.getAsJsonObject("match").get("value").getAsString());
        assertTrue(query.getAsJsonObject("match").getAsJsonArray("fields").toString().contains("type"));
        assertEquals("FID1", query.getAsJsonObject("terms").getAsJsonArray("values").get(0).getAsString());
        assertEquals("deleted", deleted.getAsJsonObject("filter").getAsJsonObject("terms")
                .getAsJsonArray("fields").get(0).getAsString());

        JsonObject discover = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.listFcdsl(
                WorkKind.VIDEO, WorkManager.Tab.DISCOVER, "FID1", "cat", WorkManager.SearchField.TITLE, null, false, null, 20)));
        JsonObject q = discover.getAsJsonObject("query");
        assertFalse(q.has("terms"));
        assertEquals("[\"title\"]", q.getAsJsonObject("match").getAsJsonArray("fields").toString());
        assertTrue(discover.has("except"));
    }

    @Test
    public void listSortsByTheChosenFieldThenIdAndPagesFromTheServerCursor() {
        JsonObject mine = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.listFcdsl(
                WorkKind.IMAGE, WorkManager.Tab.MINE, "FID1", null, null, "tRate", true,
                Arrays.asList("4.5", ID), 20)));
        assertEquals("FID1", mine.getAsJsonObject("query").getAsJsonObject("terms")
                .getAsJsonArray("values").get(0).getAsString());
        assertFalse(mine.getAsJsonObject("query").has("match"));
        String sort = mine.getAsJsonArray("sort").toString();
        assertTrue(sort, sort.indexOf("tRate") >= 0 && sort.indexOf("tRate") < sort.indexOf("\"id\""));
        assertTrue(sort, sort.toLowerCase().contains("asc"));
        assertEquals("[\"4.5\",\"" + ID + "\"]", mine.getAsJsonArray("after").toString());

        JsonObject discover = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.listFcdsl(
                WorkKind.TEXT, WorkManager.Tab.DISCOVER, "FID1", null, null, null, false, null, 20)));
        assertFalse(discover.has("query"));
        assertTrue(discover.getAsJsonArray("sort").toString().contains("lastHeight"));
    }

    @Test
    public void mediaHasNoTypeToSearch() {
        assertFalse(WorkManager.SearchField.of(WorkKind.VIDEO).contains(WorkManager.SearchField.TYPE));
        assertTrue(WorkManager.SearchField.of(WorkKind.TEXT).contains(WorkManager.SearchField.TYPE));
    }

    @Test
    public void followedFeedReadsUpwardFromTheCursor() {
        JsonObject feed = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.followedFcdsl(
                Arrays.asList("A", "B"), 1234, Arrays.asList("1300", ID), 100)));
        JsonObject query = feed.getAsJsonObject("query");
        assertEquals(2, query.getAsJsonObject("terms").getAsJsonArray("values").size());
        assertEquals("1234", query.getAsJsonObject("range").get("gte").getAsString());
        assertEquals("asc", feed.getAsJsonArray("sort").get(0).getAsJsonObject().get("order").getAsString());
        assertEquals("1300", feed.getAsJsonArray("after").get(0).getAsString());
        JsonObject fresh = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.followedFcdsl(
                Arrays.asList("A"), 0, null, 100))).getAsJsonObject("query");
        assertFalse(fresh.has("range"));
    }

    @Test
    public void aRemarkIsFeip22AnchoredByRecordId() {
        JsonObject feip = parse(WorkManager.remarkPublishJson("Nice", ID, null, "", null));
        assertEquals("22", feip.get("sn").getAsString());
        assertEquals("Remark", feip.get("name").getAsString());
        JsonObject data = feip.getAsJsonObject("data");
        assertEquals("publish", data.get("op").getAsString());
        assertEquals(ID, data.get("onId").getAsString());
        assertEquals("Nice", data.get("title").getAsString());
        assertFalse(data.has("did"));
        assertFalse(data.has("format"));
        assertFalse(data.has("summary"));

        JsonObject withBody = parse(WorkManager.remarkPublishJson("Long", ID, DID, "s",
                Collections.singletonList("(sid)x"))).getAsJsonObject("data");
        assertEquals(DID, withBody.get("did").getAsString());
        assertEquals("text/plain", withBody.get("format").getAsString());
        assertEquals("(sid)x", withBody.getAsJsonArray("locas").get(0).getAsString());

        JsonObject delete = parse(WorkManager.remarkDeleteJson(Collections.singletonList(ID))).getAsJsonObject("data");
        assertEquals("delete", delete.get("op").getAsString());
        assertEquals(ID, delete.getAsJsonArray("remarkIds").get(0).getAsString());
    }

    @Test
    public void aThreadReadsLiveRemarksOnTheTargetOldestFirst() {
        JsonObject q = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.remarksFcdsl(ID, null, 50)));
        JsonObject terms = q.getAsJsonObject("query").getAsJsonObject("terms");
        assertEquals("onId", terms.getAsJsonArray("fields").get(0).getAsString());
        assertEquals(ID, terms.getAsJsonArray("values").get(0).getAsString());
        assertTrue(q.has("except"));
        assertEquals("asc", q.getAsJsonArray("sort").get(0).getAsJsonObject().get("order").getAsString());
    }

    @Test
    public void aWholeThreadReadsByRootIdInCarveOrderDeletedIncluded() {
        JsonObject q = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.remarkThreadFcdsl(ID, null, 100)));
        JsonObject terms = q.getAsJsonObject("query").getAsJsonObject("terms");
        assertEquals("rootId", terms.getAsJsonArray("fields").get(0).getAsString());
        assertEquals(ID, terms.getAsJsonArray("values").get(0).getAsString());
        // A deleted remark still holds its replies in place.
        assertFalse(q.has("except"));
        assertEquals("birthHeight", q.getAsJsonArray("sort").get(0).getAsJsonObject().get("field").getAsString());

        com.fc.fc_ajdk.data.feipData.Remark last = new com.fc.fc_ajdk.data.feipData.Remark();
        last.setId(DID);
        last.setBirthHeight(1300L);
        JsonObject next = parse(com.fc.fc_ajdk.utils.JsonUtils.toJson(WorkManager.remarkThreadFcdsl(ID, last, 100)));
        assertEquals("1300", next.getAsJsonArray("after").get(0).getAsString());
        assertEquals(DID, next.getAsJsonArray("after").get(1).getAsString());
    }
}
