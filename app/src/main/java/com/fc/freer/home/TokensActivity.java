package com.fc.freer.home;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.core.fch.TxHandler;
import com.fc.fc_ajdk.data.apipData.FcQuery;
import com.fc.fc_ajdk.data.apipData.Fcdsl;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.fc_ajdk.data.feipData.Feip;
import com.fc.fc_ajdk.data.feipData.Service;
import com.fc.fc_ajdk.data.feipData.Token;
import com.fc.fc_ajdk.data.feipData.TokenHolder;
import com.fc.fc_ajdk.data.feipData.TokenOpData;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.listing.ChainPage;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.AvatarManager;
import com.fc.freer.manager.CashManager;
import com.fc.freer.manager.CidFidManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.TokenLogoManager;
import com.fc.freer.manager.TokenManager;
import com.fc.freer.nobody.NobodyUi;
import com.fc.freer.tx.TxSender;
import com.fc.freer.ui.WaitingDialog;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.DialogUtils;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ToastUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.fc.fc_ajdk.constants.IndicesNames.TOKEN;

/**
 * Tokens, held and listed, on the shared list screen:
 * <ul>
 *   <li><b>Held</b> — this FID's balances in open tokens (this phone's copy, synced with the chain);</li>
 *   <li><b>Discover</b> — everyone's open tokens, read from the chain;</li>
 *   <li><b>Mine</b> — the open tokens this FID deployed;</li>
 *   <li><b>Hidden</b> — balances and tokens hidden on this phone;</li>
 *   <li><b>Closed</b> — balances frozen in closed tokens, and the tokens this FID deployed and closed.
 *   FEIP20 rejects issue, transfer and destroy on a closed token, so these rows offer none.</li>
 * </ul>
 * A row is either a balance ({@link Row#holder} set) or a token. Batch: Hide, Close; Reveal on Hidden.
 */
public class TokensActivity extends RecordListActivity<TokensActivity.Row> {
    private static final String TAG = "TokensActivity";
    private static final int PAGE_SIZE = 20;

    private static final TabSpec HELD = new TabSpec("held", R.string.token_tab_held, false);
    private static final TabSpec DISCOVER = new TabSpec("discover", R.string.images_tab_discover, true);
    private static final TabSpec MINE = new TabSpec("mine", R.string.images_tab_mine, true);
    private static final TabSpec HIDDEN = new TabSpec("hidden", R.string.hidden, false);
    private static final TabSpec CLOSED = new TabSpec("closed", R.string.token_tab_closed, false);

    /** Fields the chain search looks in, in the order of {@link #searchFields()}. */
    private static final String[] FIELD_NAMES = {"name", "desc", "consensusId", "deployer", "id"};

    /** A balance this FID holds (with its token when known), or a token. */
    public static final class Row {
        final TokenHolder holder;
        final Token token;

        Row(TokenHolder holder, Token token) {
            this.holder = holder;
            this.token = token;
        }

        String tokenId() {
            if (token != null) return token.getId();
            return holder == null ? null : holder.getTokenId();
        }

        String name() {
            return token == null ? null : token.getName();
        }

        Long lastHeight() {
            if (holder != null) return holder.getLastHeight();
            return token == null ? null : token.getLastHeight();
        }
    }

    protected TokenManager tokenManager;
    private String fid;
    private WaitingDialog waitingDialog;
    private final Map<String, String> cids = new HashMap<>();
    /** Tokens of held balances, by id. */
    private final Map<String, Token> tokenInfo = new HashMap<>();
    /** Closed here: kept off the open tabs until the index has caught up. */
    private final Set<String> closedHere = new HashSet<>();
    private ActivityResultLauncher<Intent> changed;
    private ActivityResultLauncher<Intent> closeLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        changed = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) {
                endSelection();
                reload();
            }
        });
        closeLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() != RESULT_OK) return;
            if (r.getData() != null) {
                String[] ids = r.getData().getStringArrayExtra("closed_token_ids");
                if (ids != null) closedHere.addAll(Arrays.asList(ids));
            }
            endSelection();
            reload();
        });
        FidManager fm = FidManager.getInstance();
        fid = fm == null ? null : fm.getLiveFid();
        if (fid != null) {
            try {
                tokenManager = TokenManager.getInstance(this, fid);
            } catch (Exception e) {
                TimberLogger.e(TAG, "manager: %s", e.getMessage());
            }
        }
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        if (tokenManager == null) {
            ToastUtils.makeText(this, getString(R.string.token_not_ready_try_later));
            finish();
            return;
        }
        reload();
        syncHeld();
    }

    @Override
    protected void onDestroy() {
        if (waitingDialog != null && waitingDialog.isShowing()) waitingDialog.dismiss();
        super.onDestroy();
    }

    /** Brings this phone's balances up to the chain, then shows them again if Held is open. */
    private void syncHeld() {
        new Thread(() -> {
            try {
                tokenManager.refreshTokenHoldersFromAPI(this);
            } catch (Exception e) {
                TimberLogger.w(TAG, "holders: %s", e.getMessage());
            }
            runOnUiThread(() -> {
                if (!isFinishing() && !selecting && (tab == HELD || tab == CLOSED)) reload();
            });
        }).start();
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.tokens);
    }

    // ---- what this list is ----

    @Override
    protected List<TabSpec> tabs() {
        return Arrays.asList(HELD, DISCOVER, MINE, HIDDEN, CLOSED);
    }

    @Override
    protected TabSpec initialTab() {
        return HELD;
    }

    @Override
    protected String idOf(Row row) {
        return row.holder != null ? "h:" + row.holder.getId() : "t:" + row.token.getId();
    }

    @Override
    protected List<SortSpec<Row>> sorts(TabSpec t) {
        List<SortSpec<Row>> out = new ArrayList<>();
        if (t == HIDDEN || t == CLOSED) out.add(new SortSpec<>("default", R.string.sort_default, null, null, false));
        out.add(new SortSpec<>("updated", R.string.sort_updated, "lastHeight",
                (a, b) -> compareNumber(a.lastHeight(), b.lastHeight()), false));
        if (t == HELD) {
            out.add(new SortSpec<>("name", R.string.sort_name, null, (a, b) -> compareText(a.name(), b.name()), true));
            out.add(new SortSpec<>("balance", R.string.sort_balance, null,
                    (a, b) -> compareNumber(balance(a), balance(b)), false));
            return out;
        }
        out.add(new SortSpec<>("created", R.string.sort_created, "birthHeight",
                (a, b) -> compareNumber(a.token == null ? null : a.token.getBirthHeight(),
                        b.token == null ? null : b.token.getBirthHeight()), false));
        // The name is full text in the index, which cannot sort by it: loaded rows only.
        out.add(new SortSpec<>("name", R.string.sort_name, null, (a, b) -> compareText(a.name(), b.name()), true));
        out.add(new SortSpec<>("deployer", R.string.sort_deployer, "deployer",
                (a, b) -> compareText(label(deployer(a)), label(deployer(b))), true));
        out.add(new SortSpec<>("circulating", R.string.sort_circulating, "circulating",
                (a, b) -> compareNumber(a.token == null ? null : a.token.getCirculating(),
                        b.token == null ? null : b.token.getCirculating()), false));
        return out;
    }

    private static Double balance(Row r) {
        return r.holder == null ? null : r.holder.getBalance();
    }

    private static String deployer(Row r) {
        return r.token == null ? null : r.token.getDeployer();
    }

    @Override
    protected List<String> searchFields() {
        return Arrays.asList(getString(R.string.sort_name), getString(R.string.construct_field_desc),
                getString(R.string.token_field_consensus), getString(R.string.sort_deployer), "ID");
    }

    @Override
    protected boolean matches(Row r, String needle, int field) {
        Token t = r.token;
        String dep = deployer(r);
        boolean deployerHit = hit(dep, needle) || hit(cids.get(dep), needle);
        boolean idHit = hit(r.tokenId(), needle);
        if (t == null) return (field < 0 || field == 4) && idHit;
        switch (field) {
            case 0: return hit(t.getName(), needle);
            case 1: return hit(t.getDesc(), needle);
            case 2: return hit(t.getConsensusId(), needle);
            case 3: return deployerHit;
            case 4: return idHit;
            default: return hit(t.getName(), needle) || hit(t.getDesc(), needle) || hit(t.getConsensusId(), needle)
                    || deployerHit || idHit;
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

    private boolean isMine(Token t) {
        return t != null && fid != null && fid.equals(t.getDeployer());
    }

    @Override
    protected List<BatchAction<Row>> batchActions() {
        List<BatchAction<Row>> out = new ArrayList<>();
        if (tab == null || tab == CLOSED) return out;
        if (tab == HIDDEN) {
            out.add(new BatchAction<>(R.string.reveal, null, this::reveal));
            return out;
        }
        if (tab != HELD) {
            out.add(new BatchAction<>(R.string.close, r -> isMine(r.token) && Boolean.TRUE.equals(r.token.getClosable())
                    && !Boolean.TRUE.equals(r.token.getClosed()), rows -> {
                String[] ids = new String[rows.size()];
                for (int i = 0; i < rows.size(); i++) ids[i] = rows.get(i).token.getId();
                closeLauncher.launch(new Intent(this, CloseTokenActivity.class).putExtra(CloseTokenActivity.EXTRA_TOKEN_IDS, ids));
            }));
        }
        out.add(new BatchAction<>(R.string.hide, null, this::hide));
        return out;
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        ImageButton about = bottomButton(R.drawable.ic_info, R.string.about_token);
        about.setOnClickListener(v -> com.fc.freer.utils.AboutDialog.show(this, R.string.about_token_title, R.string.about_token_message));
        ImageButton history = bottomButton(R.drawable.ic_record, R.string.records);
        history.setOnClickListener(v -> startActivity(new Intent(this, TokenHistoryActivity.class)
                .putExtra(TokenHistoryActivity.EXTRA_FID, fid)));
        ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
        select.setOnClickListener(v -> toggleSelection());
        ImageButton create = bottomButton(R.drawable.ic_plus, R.string.create);
        create.setOnClickListener(v -> changed.launch(new Intent(this, CreateTokenActivity.class)));
    }

    @Override
    protected String emptyText() {
        if (tab == HELD) return getString(R.string.token_empty_held);
        if (tab == MINE) return getString(R.string.token_empty_mine);
        if (tab == HIDDEN) return getString(R.string.construct_empty_hidden);
        if (tab == CLOSED) return getString(R.string.token_empty_closed);
        return getString(R.string.no_tokens_found);
    }

    // ---- loading ----

    @Override
    protected void load(boolean more, int gen) {
        TabSpec requestTab = tab;
        if (!requestTab.chain) {
            new Thread(() -> {
                List<Row> out = null;
                try {
                    out = loadLocal(requestTab);
                } catch (Exception e) {
                    TimberLogger.e(TAG, "load: %s", e.getMessage());
                }
                List<Row> rows = out;
                runOnUiThread(() -> {
                    if (gen != generation) return;
                    if (rows == null) deliverFailed(gen, getString(R.string.images_load_failed));
                    else deliver(gen, rows, false, false);
                });
            }).start();
            return;
        }
        Fcdsl fcdsl = new Fcdsl();
        fcdsl.addSize(PAGE_SIZE);
        FcQuery query = null;
        if (requestTab == MINE) {
            query = fcdsl.addNewQuery();
            query.addNewTerms().addNewFields("deployer").addNewValues(fid);
        }
        if (chainQuery != null) {
            if (query == null) query = fcdsl.addNewQuery();
            String[] names = chainField >= 0 && chainField < FIELD_NAMES.length
                    ? new String[]{FIELD_NAMES[chainField]} : FIELD_NAMES;
            query.addNewMatch().addNewFields(names).addNewValue(chainQuery);
        }
        // Excluding closed=true rather than requiring false keeps tokens indexed before the field existed.
        fcdsl.addNewExcept().addNewTerms().addNewFields("closed").addNewValues("true");
        String by = chainSortField() == null ? "lastHeight" : chainSortField();
        String order = ascending ? "asc" : "desc";
        fcdsl.addSort(by, order);
        if (!"id".equals(by)) fcdsl.addSort("id", order);
        if (more && cursor != null) fcdsl.addAfter(cursor);

        new Thread(() -> {
            ChainPage<Token> page = ChainPage.search(TOKEN, fcdsl, Token.class);
            List<Row> out = new ArrayList<>();
            if (page != null) {
                List<Token> shownRows = tokenManager.filterHiddenTokens(page.rows);
                List<Token> tokens = new ArrayList<>();
                if (shownRows != null) {
                    for (Token t : shownRows) {
                        if (closedHere.contains(t.getId())) continue;
                        tokens.add(t);
                        out.add(new Row(null, t));
                    }
                }
                lookUpCids(tokens);
            }
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (page == null) {
                    deliverFailed(gen, getString(R.string.images_load_failed));
                    return;
                }
                cursor = page.last;
                deliver(gen, out, more, page.served >= PAGE_SIZE && page.last != null);
            });
        }).start();
    }

    /** Held, Hidden and Closed: read whole, then sorted and searched on the phone. */
    private List<Row> loadLocal(TabSpec t) {
        List<Row> out = new ArrayList<>();
        if (t == HIDDEN) {
            List<TokenHolder> holders = tokenManager.getLocalHiddenTokenHolders();
            knowTokens(holders);
            List<Token> tokens = new ArrayList<>(tokenManager.getHiddenTokenList());
            if (holders != null) for (TokenHolder h : holders) out.add(new Row(h, tokenInfo.get(h.getTokenId())));
            for (Token tk : tokens) out.add(new Row(null, tk));
            lookUpCids(tokensOf(out));
            return out;
        }
        List<TokenHolder> holders = tokenManager.getAllTokenHolders();
        knowTokens(holders);
        if (holders != null) {
            for (TokenHolder h : holders) {
                Token tk = tokenInfo.get(h.getTokenId());
                boolean closed = (tk != null && Boolean.TRUE.equals(tk.getClosed())) || closedHere.contains(h.getTokenId());
                if (closed == (t == CLOSED)) out.add(new Row(h, tk));
            }
        }
        if (t == CLOSED) {
            List<Token> deployed = tokenManager.fetchClosedTokensDeployedBy(fid);
            if (deployed != null) for (Token tk : deployed) out.add(new Row(null, tk));
        } else {
            out.sort((a, b) -> compareNumber(b.lastHeight(), a.lastHeight()));
        }
        lookUpCids(tokensOf(out));
        return out;
    }

    private static List<Token> tokensOf(List<Row> rows) {
        List<Token> out = new ArrayList<>();
        for (Row r : rows) if (r.token != null) out.add(r.token);
        return out;
    }

    /** Fetches the tokens of {@code holders} not yet known. */
    private void knowTokens(List<TokenHolder> holders) {
        if (holders == null || holders.isEmpty()) return;
        List<String> missing = new ArrayList<>();
        for (TokenHolder h : holders) {
            String id = h.getTokenId();
            if (id != null && !tokenInfo.containsKey(id) && !missing.contains(id)) missing.add(id);
        }
        if (missing.isEmpty()) return;
        Map<String, Token> found = tokenManager.fetchTokensByIds(missing);
        if (found == null) return;
        synchronized (tokenInfo) {
            for (Map.Entry<String, Token> e : found.entrySet()) {
                if (e.getValue() != null) tokenInfo.put(e.getKey(), e.getValue());
            }
        }
    }

    private void lookUpCids(List<Token> rows) {
        List<String> fids = new ArrayList<>();
        for (Token t : rows) {
            String f = t.getDeployer();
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

    private static String formatNumber(Double n) {
        if (n == null) return "0";
        if (n >= 1e9) return String.format(Locale.ROOT, "%.1fB", n / 1e9);
        if (n >= 1e6) return String.format(Locale.ROOT, "%.1fM", n / 1e6);
        if (n >= 1e3) return String.format(Locale.ROOT, "%.1fK", n / 1e3);
        return n == Math.floor(n) ? String.valueOf(n.longValue()) : String.valueOf(n);
    }

    /** A balance shown in full: it is money, so it is not rounded to K or M. */
    private static String formatBalance(Double n) {
        if (n == null) return "0";
        java.math.BigDecimal d = java.math.BigDecimal.valueOf(n).stripTrailingZeros();
        return d.scale() < 0 ? d.setScale(0).toPlainString() : d.toPlainString();
    }

    @Override
    protected void bindRow(RowViews v, Row r) {
        Token t = r.token;
        boolean closed = (t != null && Boolean.TRUE.equals(t.getClosed())) || closedHere.contains(r.tokenId());
        String name = r.name();
        v.title.setText(name == null || name.isEmpty() ? shortId(r.tokenId()) : name);

        StringBuilder meta = new StringBuilder();
        if (closed) meta.append(getString(R.string.construct_closed)).append(" · ");
        String dep = deployer(r);
        String depLabel = label(dep);
        if (depLabel != null) meta.append(depLabel.equals(dep) ? shortId(dep) : depLabel).append(" · ");
        if (r.holder != null) {
            v.summary.setText(getString(R.string.token_balance_line, formatBalance(r.holder.getBalance())));
            v.summary.setVisibility(View.VISIBLE);
            if (t != null && Boolean.TRUE.equals(t.getTransferable())) meta.append(getString(R.string.proof_transferable_short));
        } else {
            String desc = t.getDesc() == null ? "" : t.getDesc();
            v.summary.setText(desc);
            v.summary.setVisibility(desc.isEmpty() ? View.GONE : View.VISIBLE);
            meta.append(getString(R.string.token_circulating_short, formatNumber(t.getCirculating())));
            if (Boolean.TRUE.equals(t.getOpenIssue())) meta.append(" · ").append(getString(R.string.token_open_issue_short));
        }
        String metaText = meta.toString();
        if (metaText.endsWith(" · ")) metaText = metaText.substring(0, metaText.length() - 3);
        v.meta.setText(metaText);

        bindThumb(v, t, dep);

        if (selecting || tab == HIDDEN) return;
        // Records, Send, Burn, Issue and Holders all in the accent colour; some of these
        // drawables are black on their own.
        android.content.res.ColorStateList accent = android.content.res.ColorStateList.valueOf(
                androidx.core.content.ContextCompat.getColor(this, R.color.accent));
        v.favorite.setImageTintList(accent);
        v.rate.setImageTintList(accent);
        v.edit.setImageTintList(accent);
        v.favorite.setVisibility(View.VISIBLE);
        v.favorite.setImageResource(R.drawable.ic_record);
        v.favorite.setContentDescription(getString(R.string.records));
        v.favorite.setOnClickListener(x -> startActivity(new Intent(this, TokenHistoryActivity.class)
                .putExtra(TokenHistoryActivity.EXTRA_TOKEN_ID, r.tokenId())));
        if (closed) return;

        if (r.holder != null) {
            boolean transferable = t == null || !Boolean.FALSE.equals(t.getTransferable());
            if (transferable) {
                v.rate.setVisibility(View.VISIBLE);
                v.rate.setImageResource(R.drawable.ic_send);
                v.rate.setContentDescription(getString(R.string.send));
                v.rate.setOnClickListener(x -> changed.launch(new Intent(this, SendTokenActivity.class)
                        .putExtra(SendTokenActivity.EXTRA_TOKEN_HOLDER_JSON, r.holder.toJson())));
            }
            // Burn (destroy) needs a positive balance to be accepted by the parser
            if (r.holder.getBalance() != null && r.holder.getBalance() > 0) {
                v.edit.setVisibility(View.VISIBLE);
                v.edit.setImageResource(R.drawable.ic_delete);
                v.edit.setContentDescription(getString(R.string.burn_token));
                v.edit.setOnClickListener(x -> confirmBurn(r));
            }
            return;
        }
        boolean canIssue = Boolean.TRUE.equals(t.getOpenIssue()) || isMine(t);
        if (canIssue) {
            v.edit.setVisibility(View.VISIBLE);
            v.edit.setImageResource(R.drawable.ic_plus);
            v.edit.setContentDescription(getString(R.string.issue));
            v.edit.setOnClickListener(x -> changed.launch(new Intent(this, IssueTokenActivity.class)
                    .putExtra(IssueTokenActivity.EXTRA_TOKEN_JSON, t.toJson())));
        }
        v.rate.setVisibility(View.VISIBLE);
        v.rate.setImageResource(R.drawable.ic_people);
        v.rate.setContentDescription(getString(R.string.token_holders));
        v.rate.setOnClickListener(x -> TokenHoldersActivity.start(this, t));
    }

    /** The token's logo when it has one, else its deployer's avatar, else the token icon. */
    private void bindThumb(RowViews v, Token t, String dep) {
        String tag = t == null ? "" : String.valueOf(t.getId());
        v.thumb.setTag(tag);
        Bitmap avatar = null;
        try {
            if (dep != null) avatar = NobodyUi.avatar(this, dep, AvatarManager.getInstance(this).getAvatarBitmap(dep));
        } catch (Exception ignored) {
            // the icon stays
        }
        if (avatar != null) {
            avatarShape(v);
            v.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.thumb.setImageBitmap(avatar);
        } else {
            v.thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            v.thumb.setImageResource(R.drawable.ic_token);
        }
        if (t != null && TokenLogoManager.hasLogo(t)) {
            ImageView thumb = v.thumb;
            TokenLogoManager.getInstance(this).load(t, dp(56), logo -> {
                if (logo == null || !tag.equals(thumb.getTag())) return;
                pictureShape(v);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setImageBitmap(logo);
            });
        }
    }

    @Override
    protected void openRow(Row r) {
        Intent intent = new Intent(this, com.fc.freer.ui.DetailActivity.class);
        if (r.holder != null) {
            intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_JSON, r.holder.toJson());
            intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_CLASS, TokenHolder.class.getName());
        } else {
            intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_JSON, r.token.toJson());
            intent.putExtra(com.fc.freer.ui.DetailActivity.EXTRA_ENTITY_CLASS, Token.class.getName());
        }
        startActivity(intent);
    }

    // ---- batch ----

    private void hide(List<Row> rows) {
        List<TokenHolder> holders = new ArrayList<>();
        List<Token> tokens = new ArrayList<>();
        for (Row r : rows) {
            if (r.holder != null) holders.add(r.holder);
            else tokens.add(r.token);
        }
        if (!holders.isEmpty()) {
            tokenManager.addToLocalDeletedList(holders);
            tokenManager.removeTokenHolders(holders);
            tokenManager.commit();
        }
        if (!tokens.isEmpty()) tokenManager.addToHiddenTokenList(tokens);
        ToastUtils.makeText(this, getString(R.string.toast_hidden_tokens, rows.size()));
        endSelection();
        reload();
    }

    private void reveal(List<Row> rows) {
        List<TokenHolder> holders = new ArrayList<>();
        List<Token> tokens = new ArrayList<>();
        for (Row r : rows) {
            if (r.holder != null) holders.add(r.holder);
            else tokens.add(r.token);
        }
        if (!holders.isEmpty()) {
            tokenManager.removeFromLocalDeletedList(holders);
            for (TokenHolder h : holders) tokenManager.addTokenHolder(h);
            tokenManager.commit();
        }
        if (!tokens.isEmpty()) tokenManager.removeFromHiddenTokenList(tokens);
        endSelection();
        reload();
    }

    // ---- burn, carried over from My Tokens ----

    private void confirmBurn(Row r) {
        String tokenName = r.name() != null ? r.name() : r.tokenId();
        DialogUtils.show(new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.burn_token)
                .setMessage(getString(R.string.burn_token_confirm, tokenName))
                .setPositiveButton(R.string.confirm, (dialog, which) -> burnToken(r.holder))
                .setNegativeButton(R.string.cancel, null));
    }

    private void burnToken(TokenHolder tokenHolder) {
        KeyInfo liveKeyInfo = FidManager.getInstance().getLiveKeyInfo();
        if (liveKeyInfo == null) {
            ToastUtils.makeText(this, R.string.no_active_key_available);
            return;
        }
        // The destroy op burns the whole balance of the signer
        Feip feip = Feip.fromName(TOKEN);
        feip.setData(TokenOpData.makeDestroy(tokenHolder.getTokenId()));
        String feipJson = feip.toJson();

        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(this, R.string.failed_to_get_private_key);
            return;
        }
        if (waitingDialog == null) waitingDialog = new WaitingDialog(this, getString(R.string.sending_transaction));
        else waitingDialog.setHint(getString(R.string.sending_transaction));
        waitingDialog.show();
        Runnable dismiss = () -> {
            if (waitingDialog != null && waitingDialog.isShowing()) waitingDialog.dismiss();
        };

        new Thread(() -> {
            TxSender txSender = new TxSender();
            txSender.carveSimpleFeip(this, liveKeyInfo.getId(), feipJson, prikey, CashManager.getInstance(),
                    new TxHandler(), (FapiClient) ApiCenter.getInstance().getClient(Service.ServiceType.FAPI_No1_NrC7),
                    new TxSender.TxCallback() {
                        @Override
                        public void onSuccess(String txId) {
                            runOnUiThread(() -> {
                                dismiss.run();
                                syncHeld();
                            });
                        }

                        @Override
                        public void onError(String errorMessage) {
                            runOnUiThread(() -> {
                                dismiss.run();
                                ToastUtils.makeText(TokensActivity.this,
                                        getString(R.string.failed_to_burn_token) + ": " + errorMessage);
                            });
                        }

                        @Override
                        public void onUnsignedTx(RawTxInfo rawTxInfo) {
                            runOnUiThread(() -> {
                                dismiss.run();
                                ToastUtils.makeText(TokensActivity.this, R.string.cannot_sign_transaction);
                                txSender.showUnsignedTxAsQR(TokensActivity.this, rawTxInfo);
                            });
                        }

                        @Override
                        public void onUnbroadcasted(String signedTxHex) {
                            runOnUiThread(() -> {
                                dismiss.run();
                                txSender.showSignedTxAsQR(TokensActivity.this, signedTxHex);
                            });
                        }
                    });
        }).start();
    }
}
