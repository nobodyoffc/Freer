package com.fc.freer.home;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.fc.fc_ajdk.data.apipData.FcQuery;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fchData.Freer;
import com.fc.fc_ajdk.data.fcData.News;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.manager.FcObjectManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.ui.DetailActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.fc.fc_ajdk.constants.IndicesNames.NEWS;

/**
 * What everyone did on chain, newest first, on the shared list screen. Read only: no tabs, no
 * selection. Sorting by time, type or act asks the chain again; by doer or name sorts the loaded rows.
 * News newer than the last visit is marked ●. The first page is kept for when the network is down.
 */
public class NewsActivity extends RecordListActivity<News> {
    private static final String TAG = "NewsActivity";
    private static final int PAGE_SIZE = 30;

    private static final TabSpec ALL = new TabSpec("all", R.string.record_tab_all, true);
    /** Fields the chain search looks in, in the order of {@link #searchFields()}. */
    private static final String[] FIELD_NAMES = {"doer", "act", "objectType", "objectName", "objectBrief"};

    private FcObjectManager fcObjectManager;
    private final Map<String, String> cids = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        FidManager fm = FidManager.getInstance();
        String fid = fm == null ? null : fm.getLiveFid();
        if (fid != null) {
            try {
                fcObjectManager = FcObjectManager.getInstance(this, fid);
            } catch (Exception e) {
                TimberLogger.e(TAG, "manager: %s", e.getMessage());
            }
        }
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (bottomBar.getChildCount() == 0) bottomBar.setVisibility(View.GONE);
        reload();
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.news);
    }

    @Override
    protected List<TabSpec> tabs() {
        return Collections.singletonList(ALL);
    }

    @Override
    protected TabSpec initialTab() {
        return ALL;
    }

    @Override
    protected String idOf(News row) {
        return row.getId();
    }

    @Override
    protected List<SortSpec<News>> sorts(TabSpec t) {
        List<SortSpec<News>> out = new ArrayList<>();
        out.add(new SortSpec<>("time", R.string.sort_time, null, null, false));
        out.add(new SortSpec<>("type", R.string.sort_type, "objectType",
                (a, b) -> compareText(a.getObjectType(), b.getObjectType()), true));
        out.add(new SortSpec<>("act", R.string.news_field_act, "act", (a, b) -> compareText(a.getAct(), b.getAct()), true));
        // doer is a wildcard field and the name full text: the index cannot sort by them.
        out.add(new SortSpec<>("doer", R.string.news_field_doer, null,
                (a, b) -> compareText(label(a.getDoer()), label(b.getDoer())), true));
        out.add(new SortSpec<>("name", R.string.sort_name, null,
                (a, b) -> compareText(a.getObjectName(), b.getObjectName()), true));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        List<String> out = new ArrayList<>();
        out.add(getString(R.string.news_field_doer));
        out.add(getString(R.string.news_field_act));
        out.add(getString(R.string.sort_type));
        out.add(getString(R.string.sort_name));
        out.add(getString(R.string.news_field_brief));
        return out;
    }

    @Override
    protected boolean matches(News n, String needle, int field) {
        boolean doer = hit(n.getDoer(), needle) || hit(cids.get(n.getDoer()), needle);
        switch (field) {
            case 0: return doer;
            case 1: return hit(n.getAct(), needle);
            case 2: return hit(n.getObjectType(), needle);
            case 3: return hit(n.getObjectName(), needle);
            case 4: return hit(n.getObjectBrief(), needle);
            default: return doer || hit(n.getAct(), needle) || hit(n.getObjectType(), needle)
                    || hit(n.getObjectName(), needle) || hit(n.getObjectBrief(), needle);
        }
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private String label(String who) {
        if (who == null) return null;
        String cid = cids.get(who);
        return cid != null ? cid : who;
    }

    @Override
    protected List<BatchAction<News>> batchActions() {
        return new ArrayList<>();
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        // News has nothing to create or act on.
    }

    @Override
    protected String emptyText() {
        return getString(R.string.no_news_found);
    }

    // ---- loading ----

    @Override
    protected void load(boolean more, int gen) {
        if (fcObjectManager == null) {
            deliverFailed(gen, getString(R.string.images_load_failed));
            return;
        }
        String query = chainQuery;
        int field = chainField;
        String by = chainSortField() == null ? "time" : chainSortField();
        String order = ascending ? "asc" : "desc";
        boolean plainFirst = !more && query == null && chainSortField() == null;
        List<String> after = more ? cursor : null;
        new Thread(() -> {
            Fcdsl fcdsl = new Fcdsl();
            fcdsl.addSize(PAGE_SIZE);
            if (query != null) {
                String value = query;
                // A doer may be searched by CID: the index holds FIDs.
                if (field == 0 && Freer.isCid(value)) {
                    try {
                        String f = CidFidManager.getInstance().getFidByCid(value);
                        if (f != null) value = f;
                    } catch (Exception ignored) {
                        // search as typed
                    }
                }
                FcQuery q = fcdsl.addNewQuery();
                String[] names = field >= 0 && field < FIELD_NAMES.length ? new String[]{FIELD_NAMES[field]} : FIELD_NAMES;
                q.addNewMatch().addNewFields(names).addNewValue(value);
            }
            fcdsl.addSort(by, order);
            if (!"id".equals(by)) fcdsl.addSort("id", order);
            if (after != null) fcdsl.addAfter(after);

            ChainPage<News> page = ChainPage.search(NEWS, fcdsl, News.class);
            List<News> out = new ArrayList<>();
            boolean fromCache = false;
            if (page != null) {
                out.addAll(page.rows);
                try {
                    fcObjectManager.markNewNews(out, plainFirst);
                    if (plainFirst) fcObjectManager.saveCurrentNewsList(out);
                } catch (Exception e) {
                    TimberLogger.w(TAG, "news state: %s", e.getMessage());
                }
            } else if (plainFirst) {
                // Offline: the first page kept from the last visit.
                List<News> cached = fcObjectManager.getCachedNewsList();
                if (cached != null && !cached.isEmpty()) {
                    out.addAll(cached);
                    fromCache = true;
                }
            }
            lookUpCids(out);
            boolean cachedRows = fromCache;
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (page == null && !cachedRows) {
                    deliverFailed(gen, getString(R.string.network_connection_failed));
                    return;
                }
                if (page != null) cursor = page.last;
                deliver(gen, out, more, page != null && page.served >= PAGE_SIZE && page.last != null);
            });
        }).start();
    }

    private void lookUpCids(List<News> rows) {
        List<String> fids = new ArrayList<>();
        for (News n : rows) {
            String f = n.getDoer();
            if (f != null && !cids.containsKey(f) && !fids.contains(f)) fids.add(f);
        }
        if (fids.isEmpty()) return;
        try {
            Map<String, String> found = CidFidManager.getInstance(this).getCidsByFids(fids);
            if (found != null) {
                synchronized (cids) {
                    for (Map.Entry<String, String> e : found.entrySet()) {
                        if (e.getValue() != null && !e.getValue().isEmpty()) cids.put(e.getKey(), e.getValue());
                    }
                }
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "cids: %s", e.getMessage());
        }
    }

    // ---- rows ----

    @Override
    protected void bindRow(RowViews v, News n) {
        String name = n.getObjectName();
        if (name == null || name.isEmpty()) {
            String type = n.getObjectType() == null ? "" : n.getObjectType() + " ";
            name = type + (n.getObjectId() == null ? "" : shortId(n.getObjectId()));
        }
        boolean fresh = Boolean.TRUE.equals(n.getNew());
        v.title.setText(fresh ? "● " + name : name);
        v.title.setTypeface(null, fresh ? Typeface.BOLD : Typeface.NORMAL);
        String brief = n.getObjectBrief() == null ? "" : n.getObjectBrief();
        v.summary.setText(brief);
        v.summary.setVisibility(brief.isEmpty() ? View.GONE : View.VISIBLE);

        StringBuilder meta = new StringBuilder();
        String doer = n.getDoer();
        if (doer != null) {
            String l = label(doer);
            meta.append(l.equals(doer) ? shortId(doer) : l);
        }
        for (String part : new String[]{n.getAct(), n.getObjectType()}) {
            if (part != null && !part.isEmpty()) meta.append(meta.length() > 0 ? " · " : "").append(part);
        }
        if (n.getTime() != null) {
            meta.append(meta.length() > 0 ? " · " : "")
                    .append(com.fc.fc_ajdk.utils.DateUtils.longShortToTime(n.getTime(), com.fc.fc_ajdk.utils.DateUtils.TO_MINUTE));
        }
        v.meta.setText(meta);

        Bitmap avatar = null;
        try {
            if (doer != null) avatar = NobodyUi.avatar(this, doer, AvatarManager.getInstance(this).getAvatarBitmap(doer));
        } catch (Exception ignored) {
            // the icon stays
        }
        if (avatar != null) {
            avatarShape(v);
            v.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.thumb.setImageBitmap(avatar);
        } else {
            v.thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            v.thumb.setImageResource(R.drawable.ic_news);
        }
    }

    @Override
    protected void openRow(News n) {
        Intent intent = new Intent(this, DetailActivity.class);
        intent.putExtra(DetailActivity.EXTRA_ENTITY_JSON, n.toJson());
        intent.putExtra(DetailActivity.EXTRA_ENTITY_CLASS, News.class.getName());
        startActivity(intent);
    }
}
