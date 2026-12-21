package com.fc.freer.home;

import static com.fc.fc_ajdk.constants.Values.DESC;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.fc.fc_ajdk.constants.FieldNames;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.DateUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.FreerApplication;
import com.fc.freer.R;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Every rate carved on one App, Code, Protocol, Service, Team, Remark or Work: who rated,
 * when, the score, the CDD it burned and the reason. Reads the item's {@code <index>_history}
 * index, the rows whose id field names the item and whose op is {@code rate}, newest first.
 * The FID counterpart is {@link RateHistoryActivity}.
 */
public class ItemRatesActivity extends BaseCryptoActivity {
    private static final String TAG = "ItemRatesActivity";

    public static final String EXTRA_HISTORY_INDEX = "extra_history_index";
    public static final String EXTRA_ID_FIELD = "extra_id_field";
    public static final String EXTRA_ITEM_ID = "extra_item_id";

    private static final String OP_RATE = "rate";

    /** The fields of a history row this page reads; the rest of the row is ignored. */
    public static class RateRow {
        public String id;
        public Long height;
        public Long time;
        public String signer;
        public Integer rate;
        public String cause;
        public Long cdd;
    }

    public static Intent intent(Context context, String historyIndex, String idField, String itemId) {
        return new Intent(context, ItemRatesActivity.class)
                .putExtra(EXTRA_HISTORY_INDEX, historyIndex)
                .putExtra(EXTRA_ID_FIELD, idField)
                .putExtra(EXTRA_ITEM_ID, itemId);
    }

    private final int pageSize = Math.min(FreerApplication.DEFAULT_REQUEST_SIZE, FreerApplication.MAX_CONTAINER_SIZE);
    private final List<RateRow> rows = new ArrayList<>();

    private LinearLayout listContainer;
    private SwipeRefreshLayout swipeRefreshLayout;
    private Button loadMoreButton;
    private TextView statisticsText;
    private LinearLayout statisticsContainer;
    private ImageButton backButton;

    private String historyIndex;
    private String idField;
    private String itemId;
    private boolean isLoading = false;
    private boolean hasMore = true;
    private Long totalOnChain = null;

    @Override
    protected int getLayoutId() {
        return R.layout.activity_rate_history;
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.rate_history);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        historyIndex = getIntent().getStringExtra(EXTRA_HISTORY_INDEX);
        idField = getIntent().getStringExtra(EXTRA_ID_FIELD);
        itemId = getIntent().getStringExtra(EXTRA_ITEM_ID);
        if (isBlank(historyIndex) || isBlank(idField) || isBlank(itemId)) {
            ToastUtils.makeText(this, R.string.no_item_to_rate);
            finish();
            return;
        }

        load(false);
    }

    @Override
    protected void initializeViews() {
        listContainer = findViewById(R.id.fragment_container);
        swipeRefreshLayout = findViewById(R.id.swipe_refresh_layout);
        loadMoreButton = findViewById(R.id.load_more_button);
        statisticsText = findViewById(R.id.statistics_text);
        statisticsContainer = findViewById(R.id.statistics_container);
        backButton = findViewById(R.id.back_button);

        if (swipeRefreshLayout != null) {
            swipeRefreshLayout.setOnRefreshListener(() -> load(false));
        }
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {
    }

    @Override
    protected void setupButtons() {
        if (loadMoreButton != null) {
            loadMoreButton.setOnClickListener(v -> load(true));
        }
        if (backButton != null) {
            backButton.setOnClickListener(v -> finish());
        }
    }

    /** First page when {@code more} is false (initial load and pull-to-refresh), else the next page. */
    private void load(boolean more) {
        if (isLoading || (more && !hasMore)) {
            if (swipeRefreshLayout != null) swipeRefreshLayout.setRefreshing(false);
            return;
        }
        isLoading = true;
        setLoadMoreEnabled(false);
        RateRow after = more && !rows.isEmpty() ? rows.get(rows.size() - 1) : null;

        new Thread(() -> {
            List<RateRow> result = null;
            String error = null;
            try {
                result = fetch(after);
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error loading rates: %s", e.getMessage());
                error = e.getMessage();
            }
            final List<RateRow> page = result;
            final String failure = error;
            runOnUiThread(() -> {
                isLoading = false;
                setLoadMoreEnabled(true);
                if (swipeRefreshLayout != null) swipeRefreshLayout.setRefreshing(false);
                if (isFinishing() || isDestroyed()) return;

                if (failure != null) {
                    showToast(getString(R.string.error_with_message, failure));
                    return;
                }
                if (!more) rows.clear();
                if (page != null && !page.isEmpty()) {
                    rows.addAll(page);
                    hasMore = page.size() >= pageSize;
                } else {
                    hasMore = false;
                    showToast(getString(more ? R.string.no_more_data : R.string.no_rate_history_found));
                }
                populateList();
                updateStatistics();
            });
        }).start();
    }

    private List<RateRow> fetch(RateRow after) {
        FapiClient fapiClient = loadFapiClient();
        if (fapiClient == null) {
            throw new IllegalStateException(getString(R.string.toast_no_fapi_client));
        }

        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addNewQuery().addNewTerms().addNewFields(idField).addNewValues(itemId);
        fcdsl.addNewFilter().addNewTerms().addNewFields(FieldNames.OP).addNewValues(OP_RATE);
        fcdsl.addSort(FieldNames.HEIGHT, DESC).addSort(FieldNames.ID, DESC);
        fcdsl.addSize(pageSize);
        if (after != null) {
            List<String> afterValues = new ArrayList<>();
            afterValues.add(after.height != null ? String.valueOf(after.height) : "0");
            afterValues.add(after.id != null ? after.id : "");
            fcdsl.addAfter(afterValues);
        }

        List<RateRow> result = fapiClient.entitySearch(historyIndex, fcdsl, RateRow.class);
        // No records is an empty page; any other failure is an error, so a dead
        // server never reads as "nobody rated this".
        Integer code = fapiClient.getLastResponse() != null ? fapiClient.getLastResponse().getCode() : null;
        if (result == null && !fapiClient.isDataNoFound() && (code == null || code != 0)) {
            String message = fapiClient.getLastResponse() != null
                    ? fapiClient.getLastResponse().getMessage() : null;
            throw new IllegalStateException(message != null ? message : getString(R.string.toast_no_fapi_client));
        }
        if (fapiClient.getLastResponse() != null && fapiClient.getLastResponse().getTotal() != null) {
            totalOnChain = fapiClient.getLastResponse().getTotal();
        }
        return result;
    }

    private FapiClient loadFapiClient() {
        try {
            Object client = ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7);
            if (client instanceof FapiClient) return (FapiClient) client;
        } catch (Exception e) {
            TimberLogger.e(TAG, "Error loading FapiClient: %s", e.getMessage());
        }
        return null;
    }

    private void populateList() {
        if (listContainer == null) return;
        listContainer.removeAllViews();

        List<String> raters = new ArrayList<>();
        for (RateRow row : rows) {
            if (row.signer != null) raters.add(row.signer);
        }
        CidFidManager cidFidManager = CidFidManager.getInstance(this);
        Map<String, String> cidMap = cidFidManager != null ? cidFidManager.getCidsByFids(raters) : null;
        AvatarManager avatarManager = AvatarManager.getInstance(this);
        LayoutInflater inflater = LayoutInflater.from(this);

        for (RateRow row : rows) {
            View card = inflater.inflate(R.layout.item_item_rate_card, listContainer, false);
            ImageView avatarView = card.findViewById(R.id.rater_avatar);
            TextView nameView = card.findViewById(R.id.rater_name);
            TextView causeView = card.findViewById(R.id.cause_text);
            TextView scoreView = card.findViewById(R.id.score_text);
            TextView cddView = card.findViewById(R.id.cdd_text);
            TextView idView = card.findViewById(R.id.id_text);
            TextView timeView = card.findViewById(R.id.time_text);

            String rater = row.signer;
            if (rater != null) {
                String cid = cidMap != null ? cidMap.get(rater) : null;
                nameView.setText(cid != null && !cid.isEmpty() ? cid : rater);
                Bitmap avatar = avatarManager.getAvatarBitmap(rater);
                if (avatar != null) avatarView.setImageBitmap(avatar);
                else avatarView.setImageResource(R.drawable.ic_person);
                nameView.setOnClickListener(v -> copyToClipboard(rater, "FID"));
                avatarView.setOnClickListener(v -> AvatarManager.showAvatarDialog(this, rater));
            } else {
                nameView.setText("-");
            }

            scoreView.setText(row.rate != null ? "★" + row.rate : "-");
            cddView.setText(String.format(Locale.ROOT, "%d cd", row.cdd != null ? row.cdd : 0L));
            timeView.setText(row.time != null
                    ? DateUtils.longToTime(row.time * 1000, DateUtils.TO_MINUTE) : "-");

            if (row.cause != null && !row.cause.trim().isEmpty()) {
                causeView.setText(row.cause.trim());
                causeView.setVisibility(View.VISIBLE);
            } else {
                causeView.setVisibility(View.GONE);
            }

            if (row.id != null && !row.id.isEmpty()) {
                String txid = row.id;
                idView.setText(truncateMiddle(txid));
                idView.setOnClickListener(v -> copyToClipboard(txid, "ID"));
            } else {
                idView.setVisibility(View.GONE);
            }

            listContainer.addView(card);
        }
    }

    private void updateStatistics() {
        if (statisticsText == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.above_in_statistics)).append(rows.size());
        if (totalOnChain != null) {
            sb.append(getString(R.string.onchain_in_statistics)).append(totalOnChain);
        }
        statisticsText.setText(sb.toString());
        statisticsContainer.setVisibility(View.VISIBLE);
        if (loadMoreButton != null) {
            loadMoreButton.setVisibility(hasMore ? View.VISIBLE : View.GONE);
        }
    }

    private void setLoadMoreEnabled(boolean enabled) {
        if (loadMoreButton == null) return;
        loadMoreButton.setEnabled(enabled);
        loadMoreButton.setAlpha(enabled ? 1.0f : 0.5f);
    }

    private static String truncateMiddle(String text) {
        if (text == null || text.length() <= 16) return text;
        return text.substring(0, 8) + "..." + text.substring(text.length() - 8);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
