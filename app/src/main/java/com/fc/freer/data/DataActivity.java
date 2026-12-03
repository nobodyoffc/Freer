package com.fc.freer.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.widget.PopupMenu;

import com.fc.fc_ajdk.core.crypto.Hash;
import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.utils.Hex;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.listing.RecordListActivity;
import com.fc.freer.manager.FidManager;
import com.fc.freer.manager.HatManager;
import com.fc.freer.ui.DetailActivity;
import com.fc.freer.utils.ChooseMode;
import com.fc.freer.utils.DialogUtils;
import com.fc.freer.utils.ToastUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Files (HATs) kept by this FID, on the shared list screen. Tabs by where a file is:
 * <ul>
 *   <li><b>All</b>;</li>
 *   <li><b>Phone only</b> — not yet uploaded to DISK (Upload applies);</li>
 *   <li><b>Both</b> — on this phone and on DISK;</li>
 *   <li><b>DISK only</b> — not on this phone (Download applies).</li>
 * </ul>
 * Batch: Upload, Download, Remove phone copy, Delete record, Delete record and file, Export.
 * As a picker ({@link #EXTRA_CHOOSE_MODE}) a tap returns one file, or ticked files are returned with Choose.
 */
public class DataActivity extends RecordListActivity<Hat> {
    private static final String TAG = "DataActivity";

    /**
     * Controls how the activity behaves as a picker. The value is a {@link ChooseMode} name:
     * <ul>
     *     <li>{@link ChooseMode#WITHOUT_CHOOSE} (or absent) — normal management, returns nothing;</li>
     *     <li>{@link ChooseMode#CHOOSE_ONE} — tapping a row returns its DID immediately;</li>
     *     <li>{@link ChooseMode#CHOOSE_MULTI} — tick several rows, then Choose returns the DIDs.</li>
     * </ul>
     */
    public static final String EXTRA_CHOOSE_MODE = "extra_choose_mode";
    /** Result extra holding the single chosen DID (for {@link ChooseMode#CHOOSE_ONE}). */
    public static final String EXTRA_SELECTED_DID = "extra_selected_did";
    /** Result extra ({@code ArrayList<String>}) holding the chosen DIDs (for {@link ChooseMode#CHOOSE_MULTI}). */
    public static final String EXTRA_SELECTED_DIDS = "extra_selected_dids";

    private static final TabSpec ALL = new TabSpec("all", R.string.record_tab_all, false);
    private static final TabSpec PHONE = new TabSpec("phone", R.string.file_tab_phone, false);
    private static final TabSpec BOTH = new TabSpec("both", R.string.file_tab_both, false);
    private static final TabSpec DISK = new TabSpec("disk", R.string.file_tab_disk, false);

    private static final int MENU_IMPORT = 1;
    private static final int MENU_EXPORT_ALL = 2;
    private static final int MENU_ABOUT = 3;

    private ChooseMode chooseMode = ChooseMode.WITHOUT_CHOOSE;
    private HatManager hatManager;
    private HatFileOpener hatFileOpener;

    // Transfer progress bar
    private LinearLayout transferProgressContainer;
    private TextView transferProgressText;
    private ProgressBar transferProgressBar;
    private ImageButton transferCancelButton;
    private boolean isTransferring = false;
    private boolean isUploadTransfer = false;
    private boolean needsRefreshOnResume = false;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver transferReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null) return;
            switch (action) {
                case UploadService.ACTION_PROGRESS:
                case DownloadService.ACTION_PROGRESS:
                    int progress = intent.getIntExtra(
                            action.equals(UploadService.ACTION_PROGRESS)
                                    ? UploadService.EXTRA_PROGRESS
                                    : DownloadService.EXTRA_PROGRESS, 0);
                    onTransferProgress(progress);
                    break;
                case UploadService.ACTION_COMPLETE:
                case DownloadService.ACTION_COMPLETE:
                    onTransferComplete(intent, action.equals(UploadService.ACTION_COMPLETE));
                    break;
            }
        }
    };

    private ActivityResultLauncher<Intent> addFileLauncher;
    private ActivityResultLauncher<Intent> changed;
    private ActivityResultLauncher<Intent> textEditorLauncher;
    private ActivityResultLauncher<Intent> uploadLauncher;
    private ActivityResultLauncher<Intent> downloadLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        chooseMode = parseChooseMode(getIntent().getStringExtra(EXTRA_CHOOSE_MODE));
        addFileLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
            Intent data = result.getData();
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                android.content.ClipData clipData = data.getClipData();
                for (int i = 0; i < clipData.getItemCount(); i++) {
                    Uri uri = clipData.getItemAt(i).getUri();
                    if (uri != null) uris.add(uri);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            for (Uri uri : uris) handleFileSelected(uri);
        });
        changed = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) reload();
        });
        textEditorLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) reload();
        });
        uploadLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) {
                endSelection();
                showTransferProgress(true);
                needsRefreshOnResume = true;
            }
        });
        downloadLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK) {
                endSelection();
                showTransferProgress(false);
                needsRefreshOnResume = true;
            }
        });
        if (!initializeManagers()) {
            super.onCreate(savedInstanceState);
            finish();
            return;
        }
        super.onCreate(savedInstanceState);
        if (isSessionRedirected()) return;
        addTransferBar();
        registerTransferReceiver();
        reload();
        if (chooseMode == ChooseMode.CHOOSE_MULTI) toggleSelection();
    }

    private boolean initializeManagers() {
        try {
            FidManager fidManager = FidManager.getInstance();
            String liveFid = fidManager != null ? fidManager.getLiveFid() : null;
            String mainFid = fidManager != null ? fidManager.getMainFid() : null;
            if (liveFid == null) {
                ToastUtils.showError(this, getString(R.string.error_no_live_fid));
                return false;
            }
            // Files are encrypted with the FID's private key, which only the main FID has here.
            if (!liveFid.equals(mainFid)) {
                ToastUtils.showError(this, getString(R.string.data_requires_main_fid));
                return false;
            }
            hatManager = HatManager.getInstance(this, liveFid);
            hatFileOpener = new HatFileOpener(this, hatManager);
            hatFileOpener.setTextEditorLauncher(textEditorLauncher);
            return true;
        } catch (Exception e) {
            TimberLogger.e(TAG, "Error initializing managers: " + e.getMessage());
            ToastUtils.showError(this, getString(R.string.initialization_failed));
            return false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (needsRefreshOnResume && hatManager != null) {
            needsRefreshOnResume = false;
            reload();
        }
    }

    @Override
    protected void onDestroy() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(transferReceiver);
            } catch (Exception ignored) {
                // already gone
            }
        }
        super.onDestroy();
    }

    @Override
    protected String getActivityTitle() {
        return getString(chooseMode == ChooseMode.WITHOUT_CHOOSE ? R.string.files : R.string.file_choose_title);
    }

    private static ChooseMode parseChooseMode(String modeStr) {
        if (modeStr == null) return ChooseMode.WITHOUT_CHOOSE;
        try {
            return ChooseMode.valueOf(modeStr);
        } catch (IllegalArgumentException e) {
            return ChooseMode.WITHOUT_CHOOSE;
        }
    }

    private boolean picking() {
        return chooseMode == ChooseMode.CHOOSE_ONE || chooseMode == ChooseMode.CHOOSE_MULTI;
    }

    /** The transfer bar sits just above the bottom buttons, where the thumb is. */
    private void addTransferBar() {
        View bar = LayoutInflater.from(this).inflate(R.layout.view_transfer_progress, null);
        ViewGroup parent = (ViewGroup) bottomBar.getParent();
        parent.addView(bar, parent.indexOfChild(bottomBar), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        transferProgressContainer = bar.findViewById(R.id.transfer_progress_container);
        transferProgressText = bar.findViewById(R.id.transfer_progress_text);
        transferProgressBar = bar.findViewById(R.id.transfer_progress_bar);
        transferCancelButton = bar.findViewById(R.id.transfer_cancel_button);
    }

    // ---- what this list is ----

    @Override
    protected List<TabSpec> tabs() {
        return Arrays.asList(ALL, PHONE, BOTH, DISK);
    }

    @Override
    protected TabSpec initialTab() {
        return ALL;
    }

    @Override
    protected String idOf(Hat row) {
        return row.getId();
    }

    @Override
    protected List<SortSpec<Hat>> sorts(TabSpec t) {
        List<SortSpec<Hat>> out = new ArrayList<>();
        out.add(new SortSpec<>("recent", R.string.sort_recent, null, null, false));
        out.add(new SortSpec<>("added", R.string.sort_added, null, (a, b) -> compareNumber(a.getBorn(), b.getBorn()), false));
        out.add(new SortSpec<>("name", R.string.sort_name, null, (a, b) -> compareText(a.getName(), b.getName()), true));
        out.add(new SortSpec<>("size", R.string.sort_size, null, (a, b) -> compareNumber(a.getSize(), b.getSize()), false));
        out.add(new SortSpec<>("type", R.string.sort_type, null, (a, b) -> compareText(typeOf(a), typeOf(b)), true));
        return out;
    }

    @Override
    protected List<String> searchFields() {
        return Arrays.asList(getString(R.string.sort_name), getString(R.string.sort_type), "ID");
    }

    @Override
    protected boolean matches(Hat h, String needle, int field) {
        switch (field) {
            case 0: return hit(h.getName(), needle);
            case 1: return hit(typeOf(h), needle);
            case 2: return hit(h.getId(), needle);
            default: return hit(h.getName(), needle) || hit(typeOf(h), needle) || hit(h.getId(), needle);
        }
    }

    private static boolean hit(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String typeOf(Hat h) {
        if (h.getTypes() != null && !h.getTypes().isEmpty()) return h.getTypes().get(0);
        return h.getName() == null ? null : FileTypeHandler.getMimeType(h.getName());
    }

    // ---- where a file is ----

    private static boolean onDisk(Hat hat) {
        if (hat.getCipherIds() != null && !hat.getCipherIds().isEmpty()) return true;
        if (hat.getLocas() == null) return false;
        for (String loca : hat.getLocas()) {
            if (loca != null && (loca.startsWith("disk://") || loca.startsWith("fudp://") || loca.startsWith("(sid)"))) return true;
        }
        return false;
    }

    private boolean onPhone(Hat hat) {
        if (hat.getLocas() != null) {
            for (String loca : hat.getLocas()) if (loca != null && loca.startsWith("local://")) return true;
        }
        return hat.getId() != null && new File(new File(getFilesDir(), "data"), hat.getId()).exists();
    }

    private boolean onTab(Hat hat, TabSpec t) {
        if (t == ALL) return true;
        boolean phone = onPhone(hat);
        boolean disk = onDisk(hat);
        if (t == PHONE) return phone && !disk;
        if (t == BOTH) return phone && disk;
        return disk && !phone;
    }

    // ---- actions ----

    @Override
    protected List<BatchAction<Hat>> batchActions() {
        List<BatchAction<Hat>> out = new ArrayList<>();
        if (picking()) {
            if (chooseMode == ChooseMode.CHOOSE_MULTI) out.add(new BatchAction<>(R.string.choose, null, this::returnChosen));
            return out;
        }
        out.add(new BatchAction<>(R.string.upload, h -> onPhone(h) && !onDisk(h), this::upload));
        out.add(new BatchAction<>(R.string.download, h -> onDisk(h) && !onPhone(h), this::download));
        out.add(new BatchAction<>(R.string.export_tx, null, this::export));
        out.add(new BatchAction<>(R.string.remove_local_data, h -> onPhone(h) && onDisk(h), this::removePhoneCopy));
        out.add(new BatchAction<>(R.string.delete, null, this::deleteRecords));
        out.add(new BatchAction<>(R.string.delete_data, null, this::deleteRecordsAndFiles));
        return out;
    }

    @Override
    protected void addBottomButtons(LinearLayout bar) {
        if (!picking()) {
            ImageButton more = bottomButton(R.drawable.ic_more, R.string.more);
            more.setOnClickListener(this::showMore);
            ImageButton select = bottomButton(R.drawable.ic_select, R.string.record_select);
            select.setOnClickListener(v -> toggleSelection());
        }
        // Adding stays while picking, so a file not kept yet can be added and then chosen.
        ImageButton add = bottomButton(R.drawable.ic_plus, R.string.add);
        add.setOnClickListener(v -> addNewFile());
    }

    private void showMore(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        Menu m = menu.getMenu();
        m.add(0, MENU_IMPORT, 0, R.string.import_tx);
        m.add(0, MENU_EXPORT_ALL, 1, R.string.file_export_all);
        m.add(0, MENU_ABOUT, 2, R.string.about);
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_IMPORT) changed.launch(new Intent(this, ImportHatActivity.class));
            else if (id == MENU_EXPORT_ALL) export(new ArrayList<>(rows));
            else if (id == MENU_ABOUT) com.fc.freer.utils.AboutDialog.show(this, R.string.files, R.string.file_about_message);
            return true;
        });
        menu.show();
    }

    @Override
    protected String emptyText() {
        if (tab == PHONE) return getString(R.string.file_empty_phone);
        if (tab == BOTH) return getString(R.string.file_empty_both);
        if (tab == DISK) return getString(R.string.file_empty_disk);
        return getString(R.string.file_empty_all);
    }

    // ---- loading ----

    @Override
    protected void load(boolean more, int gen) {
        TabSpec requestTab = tab;
        new Thread(() -> {
            List<Hat> out = new ArrayList<>();
            String failed = null;
            try {
                List<Hat> all = hatManager.getHatsSortedByLastDesc(Integer.MAX_VALUE, null);
                if (all != null) for (Hat h : all) if (onTab(h, requestTab)) out.add(h);
            } catch (Exception e) {
                TimberLogger.e(TAG, "load: %s", e.getMessage());
                failed = getString(R.string.images_load_failed);
            }
            String fail = failed;
            runOnUiThread(() -> {
                if (gen != generation) return;
                if (fail != null) deliverFailed(gen, fail);
                else deliver(gen, out, false, false);
            });
        }).start();
    }

    // ---- rows ----

    private static String formatSize(Long size) {
        if (size == null) return "";
        long bytes = size;
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    @Override
    protected void bindRow(RowViews v, Hat h) {
        String name = h.getName();
        v.title.setText(name == null || name.isEmpty() ? getString(R.string.unnamed) : name);
        StringBuilder summary = new StringBuilder(formatSize(h.getSize()));
        String type = typeOf(h);
        if (type != null && !type.isEmpty()) summary.append(summary.length() > 0 ? " · " : "").append(type);
        v.summary.setText(summary);
        v.summary.setVisibility(summary.length() == 0 ? View.GONE : View.VISIBLE);
        v.meta.setText(h.getLast() == null ? shortId(h.getId())
                : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(h.getLast())));

        v.thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        v.thumb.setImageResource(R.drawable.ic_file);

        boolean phone = onPhone(h);
        boolean disk = onDisk(h);
        v.status.setVisibility(phone || disk ? View.VISIBLE : View.GONE);
        v.status.setClickable(false);
        v.status.setOnClickListener(null);
        if (phone && disk) {
            v.status.setImageResource(R.drawable.ic_disk_local);
            v.status.setContentDescription(getString(R.string.stored_on_disk_and_locally));
        } else if (disk) {
            v.status.setImageResource(R.drawable.ic_disk);
            v.status.setContentDescription(getString(R.string.stored_on_disk));
        } else if (phone) {
            v.status.setImageResource(R.drawable.ic_local);
            v.status.setContentDescription(getString(R.string.stored_locally));
        }

        if (selecting || picking()) return;
        v.edit.setVisibility(View.VISIBLE);
        v.edit.setImageResource(R.drawable.ic_play);
        v.edit.setContentDescription(getString(R.string.open));
        v.edit.setOnClickListener(x -> hatFileOpener.open(h));
    }

    @Override
    protected void openRow(Hat h) {
        if (chooseMode == ChooseMode.CHOOSE_ONE) {
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_SELECTED_DID, h.getId()));
            finish();
            return;
        }
        Intent intent = new Intent(this, DetailActivity.class);
        intent.putExtra(DetailActivity.EXTRA_ENTITY_JSON, h.toJson());
        intent.putExtra(DetailActivity.EXTRA_ENTITY_CLASS, Hat.class.getName());
        changed.launch(intent);
    }

    // ---- batch ----

    private void returnChosen(List<Hat> chosen) {
        ArrayList<String> dids = new ArrayList<>();
        for (Hat hat : chosen) if (hat.getId() != null) dids.add(hat.getId());
        setResult(RESULT_OK, new Intent().putStringArrayListExtra(EXTRA_SELECTED_DIDS, dids));
        finish();
    }

    private void upload(List<Hat> hats) {
        ArrayList<String> ids = new ArrayList<>();
        int missing = 0;
        File dataDir = new File(getFilesDir(), "data");
        for (Hat hat : hats) {
            File file = localFile(hat);
            if (file == null || !file.exists()) {
                missing++;
                continue;
            }
            // A file found only in the default folder gets its location written down, as before.
            String localPath = "local://" + file.getAbsolutePath();
            List<String> locas = hat.getLocas() == null ? new ArrayList<>() : new ArrayList<>(hat.getLocas());
            if (!locas.contains(localPath) && file.getParentFile() != null && file.getParentFile().equals(dataDir)) {
                locas.add(localPath);
                hat.setLocas(locas);
                hatManager.updateHat(hat);
                hatManager.commit();
            }
            ids.add(hat.getId());
        }
        if (missing > 0) ToastUtils.showWarning(this, getString(R.string.local_files_not_found, missing));
        if (ids.isEmpty()) return;
        uploadLauncher.launch(new Intent(this, UploadDataActivity.class)
                .putStringArrayListExtra(UploadDataActivity.EXTRA_HAT_IDS, ids));
    }

    /** This phone's copy of {@code hat}: a {@code local://} location that exists, else the default folder. */
    private File localFile(Hat hat) {
        if (hat.getLocas() != null) {
            for (String loca : hat.getLocas()) {
                if (loca != null && loca.startsWith("local://")) {
                    File f = new File(loca.substring("local://".length()));
                    if (f.exists()) return f;
                }
            }
        }
        if (hat.getId() == null) return null;
        File f = new File(new File(getFilesDir(), "data"), hat.getId());
        return f.exists() ? f : null;
    }

    private void download(List<Hat> hats) {
        ArrayList<String> ids = new ArrayList<>();
        for (Hat hat : hats) ids.add(hat.getId());
        downloadLauncher.launch(new Intent(this, DownloadDataActivity.class)
                .putStringArrayListExtra(DownloadDataActivity.EXTRA_HAT_IDS, ids));
    }

    private void export(List<Hat> hats) {
        if (hats == null || hats.isEmpty()) {
            ToastUtils.showWarning(this, getString(R.string.hat_list_is_empty));
            return;
        }
        // The list shows raw HATs only; their cipher HATs carry the encrypted key (kCipher) and the
        // DISK location, without which another device cannot download and decrypt the files.
        List<Hat> exportList = new ArrayList<>(hats);
        for (Hat hat : hats) {
            if (hat.getCipherIds() == null) continue;
            for (String cipherId : hat.getCipherIds()) {
                Hat cipherHat = hatManager.getHatById(cipherId);
                if (cipherHat != null) exportList.add(cipherHat);
            }
        }
        Intent intent = new Intent(this, ExportHatActivity.class);
        intent.putExtra("hatList", JsonUtils.toJson(exportList));
        changed.launch(intent);
    }

    private void deleteRecords(List<Hat> hats) {
        DialogUtils.show(new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.confirm_delete)
                .setMessage(getString(R.string.confirm_delete_items, hats.size()))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    for (Hat hat : hats) hatManager.removeHat(hat);
                    hatManager.commit();
                    ToastUtils.makeText(this, getString(R.string.items_deleted, hats.size()));
                    endSelection();
                    reload();
                })
                .setNegativeButton(R.string.cancel, null));
    }

    private void deleteRecordsAndFiles(List<Hat> hats) {
        DialogUtils.show(new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.delete_data)
                .setMessage(getString(R.string.confirm_delete_data, hats.size())
                        + "\n\n" + getString(R.string.confirm_delete_data_warning))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    File dataDir = new File(getFilesDir(), "data");
                    for (Hat hat : hats) {
                        if (hat.getLocas() != null) {
                            for (String loca : hat.getLocas()) {
                                if (loca != null && loca.startsWith("local://")) {
                                    File f = new File(loca.substring("local://".length()));
                                    if (f.exists()) f.delete();
                                }
                            }
                        }
                        if (hat.getId() != null) {
                            File f = new File(dataDir, hat.getId());
                            if (f.exists()) f.delete();
                        }
                        hatManager.removeHat(hat);
                    }
                    hatManager.commit();
                    ToastUtils.makeText(this, getString(R.string.data_deleted_successfully, hats.size()));
                    endSelection();
                    reload();
                })
                .setNegativeButton(R.string.cancel, null));
    }

    /** Frees phone space for files already safe on DISK. */
    private void removePhoneCopy(List<Hat> hats) {
        DialogUtils.show(new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.remove_local_data)
                .setMessage(getString(R.string.confirm_remove_local_data, hats.size())
                        + "\n\n" + getString(R.string.confirm_remove_local_data_warning))
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    File dataDir = new File(getFilesDir(), "data");
                    for (Hat hat : hats) {
                        List<String> kept = new ArrayList<>();
                        if (hat.getLocas() != null) {
                            for (String loca : hat.getLocas()) {
                                if (loca != null && loca.startsWith("local://")) {
                                    File f = new File(loca.substring("local://".length()));
                                    if (f.exists()) f.delete();
                                } else {
                                    kept.add(loca);
                                }
                            }
                        }
                        if (hat.getId() != null) {
                            File f = new File(dataDir, hat.getId());
                            if (f.exists()) f.delete();
                        }
                        hat.setLocas(kept);
                        hat.setLast(System.currentTimeMillis());
                        hatManager.updateHat(hat);
                    }
                    hatManager.commit();
                    ToastUtils.makeText(this, getString(R.string.local_data_removed_successfully, hats.size()));
                    endSelection();
                    reload();
                })
                .setNegativeButton(R.string.cancel, null));
    }

    // ---- adding a file ----

    private void addNewFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        addFileLauncher.launch(intent);
    }

    private void handleFileSelected(Uri uri) {
        File dataDir = new File(getFilesDir(), "data");
        dataDir.mkdirs();
        File tempFile = null;
        try {
            String fileName = getFileName(uri);
            String mimeType = getContentResolver().getType(uri);

            InputStream inputStream = getContentResolver().openInputStream(uri);
            if (inputStream == null) {
                ToastUtils.showError(this, getString(R.string.file_not_found));
                return;
            }

            // Stream to a temp file (avoids loading huge files into memory)
            tempFile = File.createTempFile("hat_", null, dataDir);
            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                byte[] buffer = new byte[64 * 1024]; // 64KB buffer
                int n;
                while ((n = inputStream.read(buffer)) != -1) {
                    fos.write(buffer, 0, n);
                }
            } finally {
                inputStream.close();
            }

            long fileSize = tempFile.length();
            // Compute ID by streaming the file (Hash.sha256x2Bytes streams; no full load)
            byte[] didBytes = Hash.sha256x2Bytes(tempFile);
            if (didBytes == null) {
                ToastUtils.showError(this, getString(R.string.error_adding_file));
                return;
            }
            String did = Hex.toHex(didBytes);

            File localFile = new File(dataDir, did);
            if (!tempFile.renameTo(localFile)) {
                // Fallback: copy then delete (e.g. cross-filesystem)
                try (InputStream in = new FileInputStream(tempFile);
                     FileOutputStream out = new FileOutputStream(localFile)) {
                    byte[] buf = new byte[64 * 1024];
                    int len;
                    while ((len = in.read(buf)) != -1) {
                        out.write(buf, 0, len);
                    }
                }
                tempFile.delete();
            }

            Hat hat = new Hat();
            hat.setName(fileName);
            hat.setSize(fileSize);
            hat.setBorn(System.currentTimeMillis());
            hat.setLast(System.currentTimeMillis());
            hat.setState(Hat.DataState.ACTIVE);

            if (mimeType != null) {
                List<String> types = new ArrayList<>();
                types.add(mimeType);
                hat.setTypes(types);
            }

            hat.setId(did);

            List<String> locas = new ArrayList<>();
            locas.add("local://" + localFile.getAbsolutePath());
            hat.setLocas(locas);

            hatManager.addHat(hat);
            hatManager.commit();

            ToastUtils.makeText(this, getString(R.string.file_added_successfully));
            reload();

        } catch (Exception e) {
            TimberLogger.e(TAG, "Error handling file: " + e.getMessage());
            ToastUtils.showError(this, getString(R.string.error_adding_file));
            if (tempFile != null && tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    private String getFileName(Uri uri) {
        String result = null;
        if (uri.getScheme().equals("content")) {
            try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (index >= 0) {
                        result = cursor.getString(index);
                    }
                }
            }
        }
        if (result == null) {
            result = uri.getPath();
            int cut = result.lastIndexOf('/');
            if (cut != -1) {
                result = result.substring(cut + 1);
            }
        }
        return result;
    }


    private void showTransferProgress(boolean isUpload) {
        isTransferring = true;
        isUploadTransfer = isUpload;
        transferProgressContainer.setVisibility(View.VISIBLE);
        transferProgressBar.setProgress(0);
        transferProgressText.setText(getString(R.string.transfer_starting));
        transferCancelButton.setOnClickListener(v -> cancelTransfer());
    }

    private void onTransferProgress(int progress) {
        if (!isTransferring) {
            isTransferring = true;
            transferProgressContainer.setVisibility(View.VISIBLE);
        }
        transferProgressBar.setProgress(progress);
        String text = isUploadTransfer
                ? getString(R.string.uploading_data)
                : getString(R.string.downloading_data);
        transferProgressText.setText(text + " " + progress + "%");
    }

    private void onTransferComplete(Intent intent, boolean isUpload) {
        TimberLogger.i(TAG, "DEBUG onTransferComplete, calling refreshData");
        isTransferring = false;
        transferProgressContainer.setVisibility(View.GONE);
        needsRefreshOnResume = true;

        int total = intent.getIntExtra(isUpload ? UploadService.EXTRA_TOTAL : DownloadService.EXTRA_TOTAL, 0);
        int failed = intent.getIntExtra(isUpload ? UploadService.EXTRA_FAILED : DownloadService.EXTRA_FAILED, 0);
        if (failed > 0) {
            if (isUpload) {
                int uploaded = intent.getIntExtra(UploadService.EXTRA_UPLOADED, 0);
                int skipped = intent.getIntExtra(UploadService.EXTRA_SKIPPED, 0);
                ToastUtils.showError(this, getString(R.string.transfer_complete_upload, uploaded, skipped, failed));
            } else {
                int downloaded = intent.getIntExtra(DownloadService.EXTRA_DOWNLOADED, 0);
                ToastUtils.showError(this, getString(R.string.transfer_complete_download, downloaded, failed));
            }
        } else if (total > 0) {
            if (isUpload) {
                int uploaded = intent.getIntExtra(UploadService.EXTRA_UPLOADED, 0);
                int skipped = intent.getIntExtra(UploadService.EXTRA_SKIPPED, 0);
                ToastUtils.showInfo(this, getString(R.string.transfer_complete_upload, uploaded, skipped, 0));
            } else {
                int downloaded = intent.getIntExtra(DownloadService.EXTRA_DOWNLOADED, 0);
                ToastUtils.showInfo(this, getString(R.string.transfer_complete_download, downloaded, 0));
            }
        }

        reload();
    }

    private void cancelTransfer() {
        String action = isUploadTransfer
                ? UploadService.ACTION_CANCEL
                : DownloadService.ACTION_CANCEL;
        Intent cancelIntent = new Intent(action);
        cancelIntent.setPackage(getPackageName());
        sendBroadcast(cancelIntent);
        isTransferring = false;
        transferProgressContainer.setVisibility(View.GONE);
        ToastUtils.makeText(this, getString(R.string.transfer_cancelled));
    }

    private void registerTransferReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(UploadService.ACTION_PROGRESS);
        filter.addAction(UploadService.ACTION_COMPLETE);
        filter.addAction(DownloadService.ACTION_PROGRESS);
        filter.addAction(DownloadService.ACTION_COMPLETE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(transferReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(transferReceiver, filter);
        }
        receiverRegistered = true;
    }
}
