package com.fc.freer.data;

import android.content.Intent;
import android.widget.ImageButton;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.fc.fc_ajdk.constants.Constants;
import com.fc.fc_ajdk.core.fch.RawTxInfo;
import com.fc.fc_ajdk.data.fcData.KeyInfo;
import com.fc.freer.BaseCryptoActivity;
import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.initiate.SettingManager;
import com.fc.freer.manager.FidManager;
import com.fc.freer.model.Setting;
import com.fc.freer.tx.TxSender;
import com.fc.freer.utils.ApiCenter;
import com.fc.freer.utils.SecurePrikeyManager;
import com.fc.freer.utils.ServiceDetailHelper;
import com.fc.freer.utils.ServicePickerUtils;
import com.fc.freer.utils.ToastUtils;
import com.google.android.material.textfield.TextInputEditText;

import java.util.Map;

/**
 * Combined setup for the live FID's chain (BASE), messaging (DOCK) and data (DISK) servers.
 * <p>
 * Each can default to the current FAPI server, or be set to a different service.
 * A single HOME register TX writes them: {@code home.DOCK} as a plaintext SID/URL (peers must
 * read it to reach the relay), and {@code home.BASE} and {@code home.DISK} public or sealed to
 * the FID public key, as the user ticks (see {@link HomePrivacy}). The main FID's BASE is the
 * server every device of it connects to; the follow box here is this device's way out.
 * <p>
 * On success: DISK is marked locally and its client cached so Data is usable immediately;
 * DOCK enters {@link ImManager}'s pending state so the Talk tile enables once it confirms
 * on-chain (see {@link ImManager#onRegistrationTxSent(String)}).
 */
public class ServerSetupActivity extends BaseCryptoActivity {
    private static final String TAG = "ServerSetupActivity";
    /** Open straight into topping up this service (from the low-balance notification). */
    public static final String EXTRA_TOP_UP_SID = "topUpSid";
    public static final String EXTRA_TOP_UP_ROLE = "topUpRole";

    private TextInputEditText baseInput;
    private android.widget.CheckBox basePrivateCheckbox;
    private android.widget.CheckBox diskPrivateCheckbox;
    private ActivityResultLauncher<Intent> setBaseLauncher;
    private TextInputEditText dockInput;
    private TextInputEditText diskInput;
    private android.view.View chooseDockButton;
    private android.view.View chooseDiskButton;
    private android.widget.Button registerButton;
    /** What the chain holds, read by {@link #prefillDefaults}; null until then. "Save to chain" compares against it. */
    private Map<String, String> chainState;
    private ImageButton backButton;

    private ActivityResultLauncher<Intent> deviceBaseLauncher;
    private ActivityResultLauncher<Intent> setDockLauncher;
    private ActivityResultLauncher<Intent> setDiskLauncher;
    private ActivityResultLauncher<Intent> setCallLauncher;
    private android.widget.CheckBox callCheckbox;
    private TextInputEditText callInput;
    /** The live home names a BASE (known once the prefill has read it). */
    private boolean homeHasBase;
    /** The prices of the servers shown have been asked for once already. */
    private boolean pricesFetched;
    /** The home already has a CALL entry: unticking removes it, and so stops calls. */
    private boolean hadCall;
    private ActivityResultLauncher<Intent> setRoadLauncher;
    private android.widget.CheckBox roadCheckbox;
    private TextInputEditText roadInput;
    /** The home already has a ROAD entry: unticking removes it, with its MAP. */
    private boolean hadRoad;
    private android.widget.CheckBox fudpCheckbox;
    private TextInputEditText fudpInput;
    /** The home already has a FUDP entry: unticking removes it. */
    private boolean hadFudp;

    @Override
    protected int getLayoutId() {
        return R.layout.activity_server_setup;
    }

    @Override
    protected String getActivityTitle() {
        return getString(R.string.server_setup_title);
    }

    @Override
    protected void setupActivityResultLaunchers() {
        super.setupActivityResultLaunchers();
        setBaseLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        ServicePickerUtils.applySelectedService(this, result.getData(), baseInput);
                    }
                });
        // This device's BASE, picked from the same list as the BASE page used to offer.
        deviceBaseLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                    String json = result.getData().getStringExtra(
                            com.fc.freer.home.ChangeApiServiceActivity.EXTRA_SELECTED_SERVICE);
                    String oldId = result.getData().getStringExtra(
                            com.fc.freer.home.ChangeApiServiceActivity.EXTRA_OLD_PROVIDER_ID);
                    com.fc.fc_ajdk.fapi.client.ApiProvider picked = json == null ? null
                            : com.fc.fc_ajdk.utils.JsonUtils.fromJson(json, com.fc.fc_ajdk.fapi.client.ApiProvider.class);
                    if (picked != null) ServiceDetailHelper.switchDeviceBase(this, picked, oldId);
                });
        setDockLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        ServicePickerUtils.applySelectedService(this, result.getData(), dockInput);
                    }
                });
        setDiskLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        ServicePickerUtils.applySelectedService(this, result.getData(), diskInput);
                    }
                });
        setCallLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        ServicePickerUtils.applySelectedService(this, result.getData(), callInput);
                    }
                });
        setRoadLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        ServicePickerUtils.applySelectedService(this, result.getData(), roadInput);
                    }
                });
    }

    @Override
    protected void initializeViews() {
        baseInput = findViewById(R.id.base_input);
        basePrivateCheckbox = findViewById(R.id.base_private_checkbox);
        diskPrivateCheckbox = findViewById(R.id.disk_private_checkbox);
        dockInput = findViewById(R.id.dock_input);
        diskInput = findViewById(R.id.disk_input);
        chooseDockButton = findViewById(R.id.choose_dock_button);
        chooseDiskButton = findViewById(R.id.choose_disk_button);
        registerButton = findViewById(R.id.register_button);
        callCheckbox = findViewById(R.id.call_checkbox);
        callInput = findViewById(R.id.call_input);
        // Being callable is a choice: off unless the home already has a CALL service.
        onChecked(callCheckbox, (b, on) -> {
            findViewById(R.id.call_row).setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
            if (on) bindBalance(callInput, findViewById(R.id.call_balance));
            else findViewById(R.id.call_balance_row).setVisibility(android.view.View.GONE);
        });
        roadCheckbox = findViewById(R.id.road_checkbox);
        roadInput = findViewById(R.id.road_input);
        onChecked(roadCheckbox, (b, on) ->
                findViewById(R.id.road_row).setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE));
        fudpCheckbox = findViewById(R.id.fudp_checkbox);
        fudpInput = findViewById(R.id.fudp_input);
        onChecked(fudpCheckbox, (b, on) ->
                findViewById(R.id.fudp_row).setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE));
        backButton = findViewById(R.id.back_button);

        // An address cannot be sealed: the box is only offered for a service id (or nothing yet).
        bindPrivateBox(baseInput, basePrivateCheckbox);
        bindPrivateBox(diskInput, diskPrivateCheckbox);
        watchBalance(dockInput, findViewById(R.id.dock_balance));
        watchBalance(diskInput, findViewById(R.id.disk_balance));
        watchBalance(callInput, findViewById(R.id.call_balance));

        showDeviceBase(false);

        // A multisig FID is a script address with no key pair: it cannot encrypt or decrypt
        // messages, so neither DOCK (messaging relay) nor DISK (private storage, whose SID is
        // encrypted to the owner's pubkey) applies. It also has no prikey to sign the HOME TX.
        // It still reads the chain through some server, so this device's BASE stays.
        if (FidManager.getInstance() != null && FidManager.getInstance().isLiveFidMultisig()) {
            findViewById(R.id.onchain_section).setVisibility(android.view.View.GONE);
            registerButton.setVisibility(android.view.View.GONE);
            fetchMissingPrices();
            return;
        }

        watchForChanges();
        prefillDefaults();
    }

    /** Re-check what "Save to chain" would change whenever an on-chain field moves. */
    private void watchForChanges() {
        android.text.TextWatcher w = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) { refreshSaveRow(); }
        };
        for (TextInputEditText in : new TextInputEditText[]{baseInput, dockInput, diskInput, callInput, roadInput, fudpInput}) {
            in.addTextChangedListener(w);
        }
        for (android.widget.CompoundButton box : new android.widget.CompoundButton[]{
                basePrivateCheckbox, diskPrivateCheckbox, callCheckbox, roadCheckbox, fudpCheckbox}) {
            box.setOnCheckedChangeListener(chain(box, (b, on) -> refreshSaveRow()));
        }
    }

    /** Keeps a box's existing listener and adds another. */
    private android.widget.CompoundButton.OnCheckedChangeListener chain(android.widget.CompoundButton box,
            android.widget.CompoundButton.OnCheckedChangeListener extra) {
        android.widget.CompoundButton.OnCheckedChangeListener first = existingListeners.get(box);
        return (b, on) -> {
            if (first != null) first.onCheckedChanged(b, on);
            extra.onCheckedChanged(b, on);
        };
    }

    private final Map<android.widget.CompoundButton, android.widget.CompoundButton.OnCheckedChangeListener>
            existingListeners = new java.util.HashMap<>();

    /** Sets a box's listener and remembers it, so {@link #chain} can keep it. */
    private void onChecked(android.widget.CompoundButton box, android.widget.CompoundButton.OnCheckedChangeListener l) {
        existingListeners.put(box, l);
        box.setOnCheckedChangeListener(l);
    }

    private static String text(TextInputEditText in) {
        return in.getText() != null ? in.getText().toString().trim() : "";
    }

    /**
     * "Save to chain" names what it would change and that it costs a fee, and is off when
     * nothing on chain would change — choosing this device's BASE needs no saving. An empty
     * BASE/DOCK/DISK box keeps what the chain has, as {@link #register} does.
     */
    private void refreshSaveRow() {
        android.widget.TextView summary = findViewById(R.id.save_summary);
        if (chainState == null) {
            registerButton.setEnabled(false);
            summary.setVisibility(android.view.View.GONE);
            return;
        }
        java.util.List<String> changed = new java.util.ArrayList<>();
        String base = text(baseInput), dock = text(dockInput), disk = text(diskInput);
        boolean basePriv = basePrivateCheckbox.isChecked() && sealable(base);
        boolean diskPriv = diskPrivateCheckbox.isChecked() && sealable(disk);
        if (!base.isEmpty() && (!base.equals(chainState.get("BASE"))
                || basePriv != "1".equals(chainState.get("BASE_PRIVATE")))) {
            changed.add(getString(R.string.server_setup_base_label));
        }
        if (!dock.isEmpty() && !dock.equals(chainState.get("DOCK"))) {
            changed.add(getString(R.string.server_setup_dock_label));
        }
        if (!disk.isEmpty() && (!disk.equals(chainState.get("DISK"))
                || diskPriv != "1".equals(chainState.get("DISK_PRIVATE")))) {
            changed.add(getString(R.string.server_setup_disk_label));
        }
        if (!(callCheckbox.isChecked() ? text(callInput) : "").equals(chainState.get("CALL"))) {
            changed.add(getString(R.string.server_setup_call_label));
        }
        if (!(roadCheckbox.isChecked() ? text(roadInput) : "").equals(chainState.get("ROAD"))) {
            changed.add(getString(R.string.server_setup_road_label));
        }
        if (!(fudpCheckbox.isChecked() ? text(fudpInput) : "").equals(chainState.get("FUDP"))) {
            changed.add(getString(R.string.server_setup_fudp_label));
        }
        registerButton.setEnabled(!changed.isEmpty());
        summary.setVisibility(android.view.View.VISIBLE);
        summary.setText(changed.isEmpty() ? getString(R.string.server_setup_no_changes)
                : getString(R.string.server_setup_will_update,
                        android.text.TextUtils.join(getString(R.string.server_setup_list_sep).replace("\"", ""), changed)));
    }

    /**
     * This device's BASE: the server it reads the chain through, whether that is the on-chain
     * BASE, and the KB its last known balance buys there. Reads only what is cached (see
     * {@link #fetchMissingPrices} for the one read that fills prices in). {@code homeHasBase}: the live home names a BASE, so the way
     * back to it is offered when following is off.
     */
    private void showDeviceBase(boolean homeHasBase) {
        this.homeHasBase = this.homeHasBase || homeHasBase;
        homeHasBase = this.homeHasBase;
        ApiCenter api = ApiCenter.getInstance();
        Setting setting = SettingManager.getInstance().getCurrentSetting();
        String url = api.getBaseConnectionUrl();
        String sid = api.getBaseServiceSid();
        com.fc.fc_ajdk.data.feipData.Service provider = ServiceDetailHelper.knownService(sid);

        android.widget.TextView text = findViewById(R.id.device_base_text);
        if (url == null) {
            text.setText(R.string.server_setup_connected_none);
        } else {
            String name = provider != null ? provider.getStdName() : null;
            text.setText(name != null && !name.isEmpty() ? name + " · " + url : url);
        }

        java.util.List<String> status = new java.util.ArrayList<>();
        boolean homeKnown = homeHasBase || (setting != null && setting.getHomeBaseUrl() != null);
        if (api.isOnHomeBase()) {
            status.add(getString(R.string.server_setup_same_as_onchain));
        } else if (homeKnown) {
            status.add(getString(R.string.server_setup_not_onchain));
        }
        Object base = api.getClient(com.fc.fc_ajdk.data.feipData.Service.ServiceType.FAPI_No1_NrC7);
        String balanceLine = base instanceof com.fc.fc_ajdk.fapi.client.FapiClient fc
                ? balanceLine(fc, provider) : null;
        if (balanceLine != null) status.add(balanceLine);
        else if (ServiceTopUp.priceText(this, provider) != null) status.add(ServiceTopUp.priceText(this, provider));
        findViewById(R.id.device_base_topup).setVisibility(
                sid != null ? android.view.View.VISIBLE : android.view.View.GONE);
        android.widget.TextView statusView = findViewById(R.id.device_base_status);
        statusView.setText(android.text.TextUtils.join(" · ", status));
        statusView.setVisibility(status.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);

        android.widget.TextView problem = findViewById(R.id.base_problem_text);
        int res = api.getHomeBaseProblemRes();
        if (res != 0) {
            problem.setText(getString(res, api.getHomeBaseProblemArg()));
            problem.setVisibility(android.view.View.VISIBLE);
        }

        // Only offered once there is an on-chain BASE to follow.
        android.widget.CompoundButton follow = findViewById(R.id.follow_base_switch);
        follow.setOnCheckedChangeListener(null);
        follow.setChecked(setting == null || setting.isFollowHomeBase());
        follow.setOnCheckedChangeListener((b, on) -> setFollowHomeBase(on));
        follow.setVisibility(homeKnown && setting != null ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    /** "Balance X FCH · N KB left" for the main FID at {@code client}'s service, or null. */
    private String balanceLine(com.fc.fc_ajdk.fapi.client.FapiClient client,
                               com.fc.fc_ajdk.data.feipData.Service service) {
        Long balance = client != null ? client.getLastBalance() : null;
        if (balance == null) return null;
        if (service == null && client.getApiAccount() != null) service = client.getApiAccount().getService();
        String line = getString(R.string.server_setup_balance,
                com.fc.fc_ajdk.utils.FchUtils.formatSatoshiToCoin(balance));
        String price = ServiceTopUp.priceText(this, service);
        if (price != null) line += " · " + price;
        String kb = kbLeft(balance, service);
        return kb != null ? line + " · " + getString(R.string.server_setup_kb_left, kb) : line;
    }

    /**
     * Price and KB left need each server's record; this device often holds none for DOCK,
     * DISK or CALL. Read the missing ones once, in a single small request through BASE, then
     * redraw. Records already held cost nothing.
     */
    private void fetchMissingPrices() {
        if (pricesFetched) return;
        pricesFetched = true;
        java.util.Set<String> sids = new java.util.LinkedHashSet<>();
        sids.add(ApiCenter.getInstance().getBaseServiceSid());
        for (TextInputEditText input : new TextInputEditText[]{dockInput, diskInput, callInput}) {
            String v = textOf(input);
            sids.add(com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(v != null ? v.trim() : null));
        }
        sids.remove(null);
        sids.removeIf(sid -> ServiceDetailHelper.hasPrice(ServiceDetailHelper.knownService(sid)));
        if (sids.isEmpty()) return;
        new Thread(() -> {
            ServiceDetailHelper.fetchServices(sids);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                showDeviceBase(homeHasBase);
                if (findViewById(R.id.onchain_section).getVisibility() != android.view.View.VISIBLE) return;
                refreshBalance(dockInput, R.id.dock_balance);
                refreshBalance(diskInput, R.id.disk_balance);
                refreshBalance(callInput, R.id.call_balance);
            });
        }).start();
    }

    /** Redraw a balance line unless a check of it is running. */
    private void refreshBalance(TextInputEditText input, int viewId) {
        android.widget.TextView view = findViewById(viewId);
        if (getString(R.string.server_setup_querying).contentEquals(view.getText())) return;
        bindBalance(input, view);
    }

    private static String sidOf(TextInputEditText input) {
        String v = textOf(input);
        return com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(v != null ? v.trim() : null);
    }

    /** Top up service {@code sid}, named by its role on this page. */
    private void topUp(String sid) {
        ServiceTopUp.start(this, sid, sid != null ? roleOf(sid) : null);
    }

    /** Which server of this page {@code sid} is, for the note: BASE, DOCK, DISK or CALL. */
    private String roleOf(String sid) {
        if (sid.equals(ApiCenter.getInstance().getBaseServiceSid())) return getString(R.string.server_setup_base_label);
        if (sid.equals(sidOf(dockInput))) return getString(R.string.server_setup_dock_label);
        if (sid.equals(sidOf(diskInput))) return getString(R.string.server_setup_disk_label);
        if (sid.equals(sidOf(callInput))) return getString(R.string.server_setup_call_label);
        return null;
    }

    /** The price, when known, ahead of a tappable "Check balance"-style prompt. */
    private String withPrice(String sid, int promptRes) {
        String price = ServiceTopUp.priceText(this, ServiceDetailHelper.knownService(sid));
        return price != null ? price + " · " + getString(promptRes) : getString(promptRes);
    }

    /** The KB {@code balance} buys at the service's price, "∞" if free, or null. */
    private static String kbLeft(long balance, com.fc.fc_ajdk.data.feipData.Service service) {
        Long perKb = ServiceTopUp.perKbSatoshi(service);
        if (perKb == null) return null;
        if (perKb == 0) return "∞";
        return String.format(java.util.Locale.getDefault(), "%,d", balance / perKb);
    }

    /**
     * The balance under a DOCK/DISK/CALL field, for the SID in it. Known already (a live
     * client on that service): shown. Not known: "Check balance", which connects and asks
     * only when tapped, so opening this screen stays free. A value with no SID shows nothing,
     * and editing the field hides a balance that belonged to the old value.
     */
    private void bindBalance(TextInputEditText input, android.widget.TextView view) {
        String sid = com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(
                textOf(input) != null ? textOf(input).trim() : null);
        view.setTag(sid);
        boolean callOff = view.getId() == R.id.call_balance && !callCheckbox.isChecked();
        if (sid == null || callOff) {
            rowOf(view).setVisibility(android.view.View.GONE);
            return;
        }
        com.fc.fc_ajdk.fapi.client.FapiClient cached = ApiCenter.getInstance().cachedClientForSid(sid);
        String line = balanceLine(cached, ServiceDetailHelper.knownService(sid));
        if (line != null) {
            setBalanceText(view, line, null);
        } else {
            setBalanceText(view, withPrice(sid, R.string.server_setup_query_balance), v -> queryBalance(view, sid));
        }
    }

    private void setBalanceText(android.widget.TextView view, String text, android.view.View.OnClickListener tap) {
        view.setText(text);
        view.setOnClickListener(tap);
        view.setClickable(tap != null);
        view.setTextColor(androidx.core.content.ContextCompat.getColor(this,
                tap != null ? R.color.field_name : R.color.text_secondary));
        rowOf(view).setVisibility(android.view.View.VISIBLE);
    }

    /** The row holding a balance line and its Top up link. */
    private static android.view.View rowOf(android.widget.TextView balance) {
        return (android.view.View) balance.getParent();
    }

    private void queryBalance(android.widget.TextView view, String sid) {
        setBalanceText(view, getString(R.string.server_setup_querying), null);
        new Thread(() -> {
            com.fc.fc_ajdk.fapi.client.FapiClient client = null;
            try {
                client = ApiCenter.getInstance().balanceClientForSid(getApplicationContext(), sid);
            } catch (Exception e) {
                com.fc.fc_ajdk.utils.TimberLogger.w(TAG, "Balance at %s: %s", sid, e.getMessage());
            }
            String line = balanceLine(client, ServiceDetailHelper.knownService(sid));
            runOnUiThread(() -> {
                if (isFinishing() || !sid.equals(view.getTag())) return;
                if (line != null) setBalanceText(view, line, null);
                else setBalanceText(view, withPrice(sid, R.string.server_setup_balance_failed), v -> queryBalance(view, sid));
            });
        }).start();
    }

    /** Re-bind {@code view} whenever the field's SID changes. */
    private void watchBalance(TextInputEditText input, android.widget.TextView view) {
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                String sid = com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(e.toString().trim());
                if (sid == null ? view.getTag() != null || rowOf(view).getVisibility() == android.view.View.VISIBLE
                        : !sid.equals(view.getTag())) {
                    bindBalance(input, view);
                }
            }
        });
    }

    /**
     * On: this device moves to the on-chain BASE. Off: it leaves it for the built-in servers
     * (or the one picked with Change). Following is read at launch, so restart either way.
     */
    private void setFollowHomeBase(boolean on) {
        Setting current = SettingManager.getInstance().getCurrentSetting();
        if (current == null) return;
        current.setFollowHomeBase(on);
        SettingManager.getInstance().saveSettings(this, current);
        ToastUtils.makeText(this, on ? R.string.server_setup_follow_restarting
                : R.string.api_service_changed_restarting);
        Intent restart = new Intent(this, com.fc.freer.MainActivity.class);
        restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(restart);
        finish();
    }

    private static String textOf(TextInputEditText input) {
        return input.getText() != null ? input.getText().toString() : null;
    }

    private static boolean sealable(CharSequence value) {
        String v = value != null ? value.toString().trim() : "";
        return v.isEmpty() || com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(v) != null;
    }

    private static void bindPrivateBox(TextInputEditText input, android.widget.CheckBox box) {
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                box.setEnabled(sealable(s));
            }
        });
    }

    @Override
    protected void setupButtons() {
        registerButton.setOnClickListener(v -> register());
        findViewById(R.id.choose_base_button).setOnClickListener(v -> setBaseLauncher.launch(
                ServicePickerUtils.pickerIntent(this, Constants.BASE_NO1_NRC7,
                        getString(R.string.server_setup_base_label), textOf(baseInput))));
        backButton.setOnClickListener(v -> finish());
        findViewById(R.id.device_base_info).setOnClickListener(v ->
                ServiceDetailHelper.show(this, ApiCenter.getInstance().getBaseServiceSid()));
        // The device's own choice: free, immediate, and it restarts the app.
        findViewById(R.id.device_base_change).setOnClickListener(v -> {
            Intent intent = new Intent(this, com.fc.freer.home.ChangeApiServiceActivity.class);
            intent.putExtra(com.fc.freer.home.ChangeApiServiceActivity.EXTRA_SERVICE_TYPE,
                    com.fc.fc_ajdk.data.feipData.Service.ServiceType.FAPI_No1_NrC7.name());
            String current = ApiCenter.getInstance().getBaseServiceSid();
            if (current != null) {
                intent.putExtra(com.fc.freer.home.ChangeApiServiceActivity.EXTRA_OLD_PROVIDER_ID, current);
            }
            deviceBaseLauncher.launch(intent);
        });
        String askSid = getIntent().getStringExtra(EXTRA_TOP_UP_SID);
        if (askSid != null) {
            String askRole = getIntent().getStringExtra(EXTRA_TOP_UP_ROLE);
            getWindow().getDecorView().post(() -> ServiceTopUp.start(this, askSid, askRole));
        }
        findViewById(R.id.device_base_topup).setOnClickListener(v ->
                topUp(ApiCenter.getInstance().getBaseServiceSid()));
        findViewById(R.id.dock_topup).setOnClickListener(v -> topUp(sidOf(dockInput)));
        findViewById(R.id.disk_topup).setOnClickListener(v -> topUp(sidOf(diskInput)));
        findViewById(R.id.call_topup).setOnClickListener(v -> topUp(sidOf(callInput)));
        findViewById(R.id.info_base_button).setOnClickListener(v -> ServiceDetailHelper.show(this, textOf(baseInput)));
        findViewById(R.id.info_dock_button).setOnClickListener(v -> ServiceDetailHelper.show(this, textOf(dockInput)));
        findViewById(R.id.info_disk_button).setOnClickListener(v -> ServiceDetailHelper.show(this, textOf(diskInput)));
        findViewById(R.id.info_call_button).setOnClickListener(v -> ServiceDetailHelper.show(this, textOf(callInput)));
        findViewById(R.id.info_road_button).setOnClickListener(v -> ServiceDetailHelper.show(this, textOf(roadInput)));
        chooseDockButton.setOnClickListener(v -> setDockLauncher.launch(ServicePickerUtils.pickerIntent(
                this, Constants.DOCK_NO1_NRC7, getString(R.string.server_setup_dock_label), textOf(dockInput))));
        chooseDiskButton.setOnClickListener(v -> setDiskLauncher.launch(ServicePickerUtils.pickerIntent(
                this, Constants.DISK_NO1_NRC7, getString(R.string.server_setup_disk_label), textOf(diskInput))));
        findViewById(R.id.choose_call_button).setOnClickListener(v -> setCallLauncher.launch(
                ServicePickerUtils.pickerIntent(this, Constants.CALL_NO1_NRC7,
                        getString(R.string.server_setup_call_label), textOf(callInput))));
        // ROAD delivers only to devices in its own MAP: offer only services running both.
        findViewById(R.id.choose_road_button).setOnClickListener(v -> {
            Intent picker = ServicePickerUtils.pickerIntent(this, Constants.ROAD_NO1_NRC7,
                    getString(R.string.server_setup_road_label), textOf(roadInput));
            picker.putExtra(SetDiskActivity.EXTRA_ALSO_COMPONENT, Constants.MAP_NO1_NRC7);
            setRoadLauncher.launch(picker);
        });
    }

    /** The value of {@code home}'s entry for {@code kind}, under the bare kind or kind@anything. */
    private static String homeValue(Map<String, String> home, String kind) {
        if (home == null) return null;
        String own = home.get(kind + "@No1_NrC7");
        if (own != null && !own.trim().isEmpty()) return own.trim();
        for (Map.Entry<String, String> entry : home.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null || value.trim().isEmpty()) continue;
            if (key.equalsIgnoreCase(kind) || key.toUpperCase(java.util.Locale.ROOT).startsWith(kind + "@")) {
                return value.trim();
            }
        }
        return null;
    }

    @Override
    protected void handleQrScanResult(int requestCode, String qrContent) {}

    /**
     * Prefill DOCK and DISK with the current values (existing home entries) or, if unset,
     * the current FAPI server's SID. DISK only defaults to the FAPI server when that server
     * advertises a "disk" component; otherwise it is left blank for the user to choose one.
     */
    private void prefillDefaults() {
        new Thread(() -> {
            ApiCenter api = ApiCenter.getInstance();
            String fapiSid = api.getBaseServiceSid();
            boolean baseHasDisk = api.baseHasDiskComponent();

            KeyInfo liveKeyInfo = FidManager.getInstance() != null
                    ? FidManager.getInstance().getLiveKeyInfo() : null;
            Map<String, String> home = liveKeyInfo != null ? liveKeyInfo.getHome() : null;

            String existingDock = home != null ? home.get(Constants.DOCK_NO1_NRC7) : null;
            String existingCall = home != null ? home.get(Constants.CALL_NO1_NRC7) : null;
            String existingRoad = homeValue(home, "ROAD");
            String existingFudp = homeValue(home, "FUDP");

            String existingDiskSid = null;
            byte[] prikey = liveKeyInfo != null
                    ? SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher()) : null;
            if (liveKeyInfo != null && DiskHomeManager.isConfigured(liveKeyInfo)) {
                existingDiskSid = DiskHomeManager.resolveSid(liveKeyInfo, prikey);
            }
            String storedDisk = HomePrivacy.valueOf(home, "DISK");
            String storedBase = HomePrivacy.valueOf(home, "BASE");
            String openedBase = HomePrivacy.open(storedBase, prikey);
            String existingBase = openedBase != null
                    ? com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(openedBase) : null;
            if (existingBase == null) existingBase = openedBase;
            // The server already being read through is a BASE by definition.
            final String baseValue = existingBase != null ? existingBase : fapiSid;

            final String dockValue = (existingDock != null && !existingDock.isEmpty()) ? existingDock : fapiSid;
            final String diskValue = (existingDiskSid != null && !existingDiskSid.isEmpty())
                    ? existingDiskSid : (baseHasDisk ? fapiSid : null);

            final boolean homeHasBase = storedBase != null;
            final Map<String, String> chain = new java.util.HashMap<>();
            chain.put("BASE", existingBase != null ? existingBase : "");
            chain.put("BASE_PRIVATE", storedBase != null && HomePrivacy.isSealed(storedBase) ? "1" : "0");
            chain.put("DOCK", existingDock != null ? existingDock : "");
            chain.put("DISK", existingDiskSid != null ? existingDiskSid : "");
            chain.put("DISK_PRIVATE", storedDisk != null && HomePrivacy.isSealed(storedDisk) ? "1" : "0");
            chain.put("CALL", existingCall != null ? existingCall : "");
            chain.put("ROAD", existingRoad != null ? existingRoad : "");
            chain.put("FUDP", existingFudp != null ? existingFudp : "");
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (homeHasBase) showDeviceBase(true);
                getWindow().getDecorView().post(this::fetchMissingPrices);
                if (baseValue != null) baseInput.setText(baseValue);
                // What the chain already shows decides the box; nothing there leaves it private.
                if (storedBase != null) basePrivateCheckbox.setChecked(HomePrivacy.isSealed(storedBase));
                if (storedDisk != null) diskPrivateCheckbox.setChecked(HomePrivacy.isSealed(storedDisk));
                if (dockValue != null) dockInput.setText(dockValue);
                if (diskValue != null) diskInput.setText(diskValue);
                // CALL is never prefilled with a default: only what the user already chose.
                if (existingCall != null && !existingCall.isEmpty()) {
                    hadCall = true;
                    callInput.setText(existingCall);
                    callCheckbox.setChecked(true);
                }
                // Nor ROAD, which is paid for while it is kept; suggest one when there is none.
                if (existingRoad != null) {
                    hadRoad = true;
                    roadInput.setText(existingRoad);
                    roadCheckbox.setChecked(true);
                } else {
                    findViewById(R.id.road_suggest).setVisibility(android.view.View.VISIBLE);
                }
                // FUDP is never filled in by the app: only shown so a wrong one can be removed.
                if (existingFudp != null) {
                    hadFudp = true;
                    fudpInput.setText(existingFudp);
                    fudpCheckbox.setChecked(true);
                }
                chainState = chain;
                refreshSaveRow();
            });
        }).start();
    }

    private void register() {
        KeyInfo liveKeyInfo = FidManager.getInstance() != null
                ? FidManager.getInstance().getLiveKeyInfo() : null;
        if (liveKeyInfo == null) {
            ToastUtils.makeText(this, R.string.no_active_fid);
            return;
        }

        String baseVal = baseInput.getText() != null ? baseInput.getText().toString().trim() : "";
        String dockVal = dockInput.getText() != null ? dockInput.getText().toString().trim() : "";
        String diskSid = diskInput.getText() != null ? diskInput.getText().toString().trim() : "";
        boolean takeCalls = callCheckbox.isChecked();
        String callVal = takeCalls && callInput.getText() != null ? callInput.getText().toString().trim() : "";
        if (takeCalls && callVal.isEmpty()) {
            ToastUtils.makeText(this, R.string.server_setup_call_empty);
            return;
        }
        boolean removeCall = hadCall && !takeCalls;
        boolean useRoad = roadCheckbox.isChecked();
        String roadVal = useRoad && roadInput.getText() != null ? roadInput.getText().toString().trim() : "";
        if (useRoad && roadVal.isEmpty()) {
            ToastUtils.makeText(this, R.string.server_setup_road_empty);
            return;
        }
        boolean useFudp = fudpCheckbox.isChecked();
        String fudpVal = useFudp && fudpInput.getText() != null ? fudpInput.getText().toString().trim() : "";
        if (useFudp && !fudpVal.matches("fudp://[^\\s/:]+:\\d{1,5}/?")) {
            ToastUtils.makeText(this, R.string.server_setup_fudp_bad);
            return;
        }
        ServerSetupManager.HomeEdits edits = new ServerSetupManager.HomeEdits();
        edits.call = callVal;
        edits.removeCall = removeCall;
        edits.road = roadVal;
        edits.removeRoad = hadRoad && !useRoad;
        edits.fudp = fudpVal;
        edits.removeFudp = hadFudp && !useFudp;
        edits.base = baseVal;
        // An address is always public, whatever the box said: it cannot be sealed.
        edits.basePrivate = basePrivateCheckbox.isChecked() && sealable(baseVal);
        edits.diskPrivate = diskPrivateCheckbox.isChecked() && sealable(diskSid);
        if (dockVal.isEmpty() && diskSid.isEmpty() && !edits.touchesAny()) {
            ToastUtils.makeText(this, R.string.server_setup_need_one);
            return;
        }

        byte[] prikey = SecurePrikeyManager.fetchPrikeySilent(liveKeyInfo.getPrikeyCipher());
        if (prikey == null) {
            ToastUtils.makeText(this, R.string.failed_to_get_private_key);
            return;
        }

        ToastUtils.makeText(this, R.string.publishing);
        final TxSender txSender = new TxSender();
        // The TX build, broadcast, and all post-broadcast bookkeeping (DISK/DOCK pending flags
        // and the persisted server-setup suppression flag) live in the shared helper, so this
        // manual path and the one-tap dialog path stay identical.
        ServerSetupManager.register(this, liveKeyInfo, dockVal, diskSid, edits, prikey,
                new TxSender.TxCallback() {
                    @Override
                    public void onSuccess(String txId) {
                        runOnUiThread(() -> {
                            setResult(RESULT_OK);
                            finish();
                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        runOnUiThread(() -> ToastUtils.makeText(ServerSetupActivity.this,
                                getString(R.string.server_setup_failed) + ": " + errorMessage));
                    }

                    @Override
                    public void onUnsignedTx(RawTxInfo rawTxInfo) {
                        runOnUiThread(() -> {
                            ToastUtils.makeText(ServerSetupActivity.this, R.string.cannot_sign_transaction);
                            txSender.showUnsignedTxAsQR(ServerSetupActivity.this, rawTxInfo);
                        });
                    }

                    @Override
                    public void onUnbroadcasted(String signedTxHex) {
                        runOnUiThread(() -> txSender.showSignedTxAsQR(ServerSetupActivity.this, signedTxHex));
                    }
                });
    }
}
