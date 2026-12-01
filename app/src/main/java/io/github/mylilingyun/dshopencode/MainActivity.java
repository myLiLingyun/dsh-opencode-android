package io.github.mylilingyun.dshopencode;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.Slider;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends AppCompatActivity implements RuntimeController.Listener {
    private static final int PAGE_RUNTIME = 0;
    private static final int PAGE_AGENT = 1;
    private static final int PAGE_SSH = 2;
    private static final int PAGE_FTP = 3;
    private static final int PAGE_APPEARANCE = 4;
    private static final String STATE_PAGE = "selected_page";
    private static final int REQ_IMPORT_RUNTIME = 100;

    private RuntimeController controller;

    private LinearLayout batteryCard;
    private LinearLayout progressWrap;
    private LinearProgressIndicator progressBar;
    private TextView progressText;
    private TabLayout tabs;
    private View[] pages;

    private SwitchMaterial dshSwitch;
    private TextView dshStatus;
    private TextView dshLink;
    private MaterialButton dshOpen;
    private MaterialButton dshCopy;

    private SwitchMaterial ocSwitch;
    private TextView ocStatus;
    private TextView ocLink;
    private MaterialButton ocOpen;
    private MaterialButton ocCopy;
    private MaterialButton ocPair;

    private SwitchMaterial sshSwitch;
    private TextView sshStatus;
    private TextInputLayout sshPortLayout;
    private TextInputEditText sshPortInput;
    private RadioGroup sshBindGroup;
    private MaterialButton sshApply;
    private RadioGroup sshModeGroup;
    private LinearLayout sshAutoGroup;
    private LinearLayout sshManualGroup;
    private RadioGroup sshForwardPolicy;
    private SwitchMaterial sshX11;
    private TextInputEditText sshPermitOpen;
    private MaterialButton sshApplyForward;
    private MaterialButton sshManageKeys;

    private SwitchMaterial ftpSwitch;
    private TextView ftpStatus;
    private TextView ftpAddress;
    private MaterialButton ftpCopyAddress;
    private TextInputEditText ftpPortInput;
    private RadioGroup ftpBindGroup;
    private TextInputEditText ftpUserInput;
    private TextInputEditText ftpPassInput;
    private MaterialButton ftpRegenerate;
    private MaterialButton ftpApply;
    private TextView ftpRootText;

    private MaterialButtonToggleGroup themeModeGroup;
    private RadioGroup mdGroup;
    private MaterialButtonToggleGroup paletteGroup;
    private TextView paletteLabel;
    private TextView uiScaleLabel;
    private Slider uiScaleSlider;

    private final List<Integer> visiblePages = new ArrayList<>();
    private int currentPage = PAGE_RUNTIME;
    private boolean lastRuntimeReady;
    private boolean userSelectedTab;
    private boolean rebuildingTabs;

    private TextView runtimeStatus;
    private TextView runtimeDetail;
    private TextView runtimeAppVersion;
    private TextView runtimeCompat;
    private LinearLayout runtimeProgressWrap;
    private LinearProgressIndicator runtimeProgress;
    private TextView runtimeProgressText;
    private MaterialButton runtimeImport;
    private MaterialButton runtimeDelete;

    private boolean updating;
    private boolean batteryDismissed;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(ThemeManager.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        controller = RuntimeController.get(this);

        batteryCard = findViewById(R.id.batteryCard);
        progressWrap = findViewById(R.id.progressWrap);
        progressBar = findViewById(R.id.progressBar);
        progressText = findViewById(R.id.progressText);
        tabs = findViewById(R.id.tabs);
        pages = new View[]{
                findViewById(R.id.page_runtime),
                findViewById(R.id.page_agent),
                findViewById(R.id.page_ssh),
                findViewById(R.id.page_ftp),
                findViewById(R.id.page_appearance)
        };

        dshSwitch = findViewById(R.id.dshSwitch);
        dshStatus = findViewById(R.id.dshStatus);
        dshLink = findViewById(R.id.dshLink);
        dshOpen = findViewById(R.id.dshOpen);
        dshCopy = findViewById(R.id.dshCopy);

        ocSwitch = findViewById(R.id.ocSwitch);
        ocStatus = findViewById(R.id.ocStatus);
        ocLink = findViewById(R.id.ocLink);
        ocOpen = findViewById(R.id.ocOpen);
        ocCopy = findViewById(R.id.ocCopy);
        ocPair = findViewById(R.id.ocPair);

        sshSwitch = findViewById(R.id.sshSwitch);
        sshStatus = findViewById(R.id.sshStatus);
        sshPortLayout = findViewById(R.id.sshPortLayout);
        sshPortInput = findViewById(R.id.sshPortInput);
        sshBindGroup = findViewById(R.id.sshBindGroup);
        sshApply = findViewById(R.id.sshApply);
        sshModeGroup = findViewById(R.id.sshModeGroup);
        sshAutoGroup = findViewById(R.id.sshAutoGroup);
        sshManualGroup = findViewById(R.id.sshManualGroup);
        sshForwardPolicy = findViewById(R.id.sshForwardPolicy);
        sshX11 = findViewById(R.id.sshX11);
        sshPermitOpen = findViewById(R.id.sshPermitOpen);
        sshApplyForward = findViewById(R.id.sshApplyForward);
        sshManageKeys = findViewById(R.id.sshManageKeys);

        ftpSwitch = findViewById(R.id.ftpSwitch);
        ftpStatus = findViewById(R.id.ftpStatus);
        ftpAddress = findViewById(R.id.ftpAddress);
        ftpCopyAddress = findViewById(R.id.ftpCopyAddress);
        ftpPortInput = findViewById(R.id.ftpPortInput);
        ftpBindGroup = findViewById(R.id.ftpBindGroup);
        ftpUserInput = findViewById(R.id.ftpUserInput);
        ftpPassInput = findViewById(R.id.ftpPassInput);
        ftpRegenerate = findViewById(R.id.ftpRegenerate);
        ftpApply = findViewById(R.id.ftpApply);
        ftpRootText = findViewById(R.id.ftpRootText);

        themeModeGroup = findViewById(R.id.themeModeGroup);
        mdGroup = findViewById(R.id.mdGroup);
        paletteGroup = findViewById(R.id.paletteGroup);
        paletteLabel = findViewById(R.id.paletteLabel);

        runtimeStatus = findViewById(R.id.runtimeStatus);
        runtimeDetail = findViewById(R.id.runtimeDetail);
        runtimeAppVersion = findViewById(R.id.runtimeAppVersion);
        runtimeCompat = findViewById(R.id.runtimeCompat);
        runtimeProgressWrap = findViewById(R.id.runtimeProgressWrap);
        runtimeProgress = findViewById(R.id.runtimeProgress);
        runtimeProgressText = findViewById(R.id.runtimeProgressText);
        runtimeImport = findViewById(R.id.runtimeImport);
        runtimeDelete = findViewById(R.id.runtimeDelete);
        uiScaleLabel = findViewById(R.id.uiScaleLabel);
        uiScaleSlider = findViewById(R.id.uiScaleSlider);

        setupTabs(savedInstanceState);
        setupListeners();
        buildAppearance();
        buildPalette();
        setupUiScale();
        ThemeManager.applyControlTints(findViewById(android.R.id.content));
        ThemeManager.applyBars(this);

        startRuntimeService();
        requestNotificationPermission();
        controller.addListener(this);
        controller.ensureRuntime();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateBatteryCard();
        render();
    }

    @Override
    protected void onDestroy() {
        controller.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onRuntimeChanged() {
        runOnUiThread(this::render);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_PAGE, currentPage);
    }

    private void setupTabs(Bundle state) {
        int start = state == null ? PAGE_RUNTIME : state.getInt(STATE_PAGE, PAGE_RUNTIME);
        rebuildTabs(start);
    }

    private int pageTitle(int page) {
        switch (page) {
            case PAGE_AGENT: return R.string.tab_agent;
            case PAGE_SSH: return R.string.tab_ssh;
            case PAGE_FTP: return R.string.tab_ftp;
            case PAGE_APPEARANCE: return R.string.tab_appearance;
            default: return R.string.tab_runtime;
        }
    }

    private void rebuildTabs(int preferred) {
        boolean ready = controller != null && controller.isRuntimeReady();
        lastRuntimeReady = ready;
        visiblePages.clear();
        visiblePages.add(PAGE_RUNTIME);
        if (ready) {
            visiblePages.add(PAGE_AGENT);
            visiblePages.add(PAGE_SSH);
            visiblePages.add(PAGE_FTP);
        }
        visiblePages.add(PAGE_APPEARANCE);

        rebuildingTabs = true;
        tabs.clearOnTabSelectedListeners();
        tabs.removeAllTabs();
        for (int page : visiblePages) {
            tabs.addTab(tabs.newTab().setText(pageTitle(page)));
        }
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                int pos = tab.getPosition();
                if (pos >= 0 && pos < visiblePages.size()) {
                    currentPage = visiblePages.get(pos);
                    showPage(currentPage);
                    if (!rebuildingTabs) userSelectedTab = true;
                }
            }
            @Override public void onTabUnselected(TabLayout.Tab tab) { }
            @Override public void onTabReselected(TabLayout.Tab tab) { }
        });
        int pos = visiblePages.indexOf(preferred);
        if (pos < 0) pos = 0;
        tabs.selectTab(tabs.getTabAt(pos));
        currentPage = visiblePages.get(pos);
        showPage(currentPage);
        rebuildingTabs = false;
    }

    private void showPage(int page) {
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
        }
    }

    private void buildAppearance() {
        List<Integer> supported = ThemeManager.supported(this);
        mdGroup.removeAllViews();
        for (int md : supported) {
            MaterialRadioButton rb = new MaterialRadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(md);
            rb.setText(ThemeManager.label(md));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mdGroup.addView(rb, lp);
        }
        mdGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (updating) return;
            View v = group.findViewById(checkedId);
            if (v == null) return;
            int md = (int) v.getTag();
            if (md != ThemeManager.selected(this)) {
                ThemeManager.setSelected(this, md);
                recreate();
            }
        });
    }

    private void buildPalette() {
        paletteGroup.removeAllViews();
        for (String palette : ThemeManager.palettes()) {
            MaterialButton swatch = new MaterialButton(this);
            swatch.setId(View.generateViewId());
            swatch.setTag(palette);
            swatch.setCheckable(true);
            swatch.setSingleLine(true);
            swatch.setGravity(Gravity.CENTER);
            swatch.setMinWidth(0);
            swatch.setMinimumWidth(0);
            swatch.setMinHeight(0);
            swatch.setMinimumHeight(0);
            swatch.setInsetTop(dp(2));
            swatch.setInsetBottom(dp(2));
            swatch.setInsetLeft(dp(3));
            swatch.setInsetRight(dp(3));
            swatch.setPadding(0, 0, 0, 0);
            swatch.setCornerRadius(dp(22));
            swatch.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, ThemeManager.paletteColorRes(palette))));
            swatch.setTextColor(ContextCompat.getColor(this,
                    ThemeManager.paletteOnColorRes(palette)));
            swatch.setTextSize(18f);
            swatch.setContentDescription(getString(ThemeManager.paletteLabelRes(palette)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
            lp.setMargins(dp(4), dp(2), dp(4), dp(2));
            paletteGroup.addView(swatch, lp);
        }
        paletteGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (updating || !isChecked) return;
            View v = group.findViewById(checkedId);
            if (v == null) return;
            String palette = (String) v.getTag();
            if (!palette.equals(ThemeManager.palette(this))) {
                ThemeManager.setPalette(this, palette);
                recreate();
            }
        });
    }

    private void renderPalette() {
        String selected = ThemeManager.palette(this);
        int selectedId = View.NO_ID;
        for (int i = 0; i < paletteGroup.getChildCount(); i++) {
            View child = paletteGroup.getChildAt(i);
            if (!(child instanceof MaterialButton)) continue;
            MaterialButton swatch = (MaterialButton) child;
            boolean checked = selected.equals(swatch.getTag());
            swatch.setText(checked ? "✓" : "");
            if (checked) selectedId = swatch.getId();
        }
        if (selectedId != View.NO_ID) paletteGroup.check(selectedId);
        paletteLabel.setText(getString(R.string.palette_current,
                getString(ThemeManager.paletteLabelRes(selected))));
    }

    private void setupUiScale() {
        int percent = Math.round(ThemeManager.uiScale(this) * 100f);
        uiScaleLabel.setText(getString(R.string.ui_scale_value, percent));
        uiScaleSlider.setValue(percent);
        uiScaleSlider.addOnChangeListener((slider, value, fromUser) ->
                uiScaleLabel.setText(getString(R.string.ui_scale_value, Math.round(value))));
        uiScaleSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@androidx.annotation.NonNull Slider slider) { }

            @Override
            public void onStopTrackingTouch(@androidx.annotation.NonNull Slider slider) {
                int pct = Math.round(slider.getValue());
                if (Math.abs(ThemeManager.uiScale(MainActivity.this) * 100f - pct) >= 1f) {
                    ThemeManager.setUiScale(MainActivity.this, pct / 100f);
                    recreate();
                }
            }
        });
    }

    private void setupListeners() {
        findViewById(R.id.logButton).setOnClickListener(v -> showLogDialog());
        runtimeImport.setOnClickListener(v -> pickRuntimeArchive());
        runtimeDelete.setOnClickListener(v -> confirmDeleteRuntime());
        batteryCard.setOnClickListener(v -> requestIgnoreBattery());
        findViewById(R.id.batteryAction).setOnClickListener(v -> requestIgnoreBattery());
        findViewById(R.id.batteryLater).setOnClickListener(v -> {
            batteryDismissed = true;
            batteryCard.setVisibility(View.GONE);
        });

        dshSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (updating) return;
            if (checked && !ready()) toast(getString(R.string.toast_need_ready));
            controller.setDshEnabled(checked);
        });
        ocSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (updating) return;
            if (checked && !ready()) toast(getString(R.string.toast_need_ready));
            controller.setOcEnabled(checked);
        });
        sshSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (updating) return;
            if (checked && !ready()) toast(getString(R.string.toast_need_ready));
            controller.setSshEnabled(checked);
        });
        ftpSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (updating) return;
            controller.setFtpEnabled(checked);
        });

        dshOpen.setOnClickListener(v -> open(controller.getDshLink()));
        dshCopy.setOnClickListener(v -> copy(controller.getDshLink(), "DSH"));
        ocOpen.setOnClickListener(v -> open(controller.getPairLink()));
        ocCopy.setOnClickListener(v -> copy(controller.getPairLink(), "opencode Pair"));
        ocPair.setOnClickListener(v -> confirmPair());

        sshApply.setOnClickListener(v -> applySshConnection());
        sshApplyForward.setOnClickListener(v -> applySshForward());
        sshManageKeys.setOnClickListener(v -> startActivity(new Intent(this, SshKeysActivity.class)));
        sshModeGroup.setOnCheckedChangeListener((g, id) -> {
            if (updating) return;
            updateForwardVisibility();
            // Off/auto take effect immediately; manual waits for its apply button.
            if (id != R.id.sshModeManual) applyForwardMode();
        });

        ftpApply.setOnClickListener(v -> applyFtpSettings());
        ftpRegenerate.setOnClickListener(v -> {
            controller.regenerateFtpPassword();
            ftpPassInput.setText(controller.getFtpPass());
        });
        ftpCopyAddress.setOnClickListener(v -> copy(controller.getFtpAddress(), "FTP"));

        themeModeGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (updating || !isChecked) return;
            String mode;
            if (checkedId == R.id.modeLight) mode = ThemeManager.MODE_LIGHT;
            else if (checkedId == R.id.modeDark) mode = ThemeManager.MODE_DARK;
            else mode = ThemeManager.MODE_SYSTEM;
            if (!mode.equals(ThemeManager.mode(this))) {
                ThemeManager.setMode(this, mode);
                AppCompatDelegate.setDefaultNightMode(ThemeManager.nightMode(this));
                recreate();
            }
        });
    }

    private boolean ready() {
        return controller.isRuntimeReady();
    }

    // ------------------------------------------------------------------ render
    private void render() {
        updating = true;
        try {
            boolean readyNow = controller.isRuntimeReady();
            if (readyNow != lastRuntimeReady) {
                int preferred = currentPage;
                if (readyNow && !userSelectedTab && currentPage == PAGE_RUNTIME) {
                    preferred = PAGE_AGENT;
                }
                rebuildTabs(preferred);
            }
            renderRuntime();

            boolean preparing = controller.isPreparing();
            progressWrap.setVisibility(preparing ? View.VISIBLE : View.GONE);
            if (preparing) {
                progressBar.setProgress(controller.getInstallProgress());
                progressText.setText(getString(R.string.preparing, controller.getInstallProgress()));
            }

            dshSwitch.setChecked(controller.isDshEnabled());
            ocSwitch.setChecked(controller.isOcEnabled());
            sshSwitch.setChecked(controller.isSshEnabled());
            ftpSwitch.setChecked(controller.isFtpEnabled());
            dshSwitch.setEnabled(!preparing);
            ocSwitch.setEnabled(!preparing);
            sshSwitch.setEnabled(!preparing);
            ftpSwitch.setEnabled(true);

            dshStatus.setText(phaseText(controller.getDshPhase(), null));
            String ocExtra = controller.getOcServiceUrl();
            ocStatus.setText(phaseText(controller.getOcPhase(), ocExtra));

            String link = controller.getDshLink();
            boolean hasDsh = link != null && !link.isEmpty();
            dshLink.setVisibility(hasDsh ? View.VISIBLE : View.GONE);
            if (hasDsh) dshLink.setText(link);
            dshOpen.setEnabled(hasDsh);
            dshCopy.setEnabled(hasDsh);

            String pair = controller.getPairLink();
            boolean hasPair = pair != null && !pair.isEmpty();
            ocLink.setVisibility(hasPair ? View.VISIBLE : View.GONE);
            if (hasPair) ocLink.setText(pair);
            ocOpen.setEnabled(hasPair);
            ocCopy.setEnabled(hasPair);
            ocPair.setEnabled(controller.getOcPhase() == RuntimeController.Phase.RUNNING && !controller.isPairBusy());
            ocPair.setText(controller.isPairBusy() ? "Pair 中…" : getString(R.string.pair_action));

            // SSH
            String sshExtra = controller.getSshPhase() == RuntimeController.Phase.RUNNING
                    ? controller.getSshBind() + ":" + controller.getSshListeningPort() : null;
            sshStatus.setText(phaseText(controller.getSshPhase(), sshExtra)
                    + (controller.getSshError() == null ? "" : " · " + controller.getSshError()));
            if (!sshPortInput.hasFocus()) {
                String p = String.valueOf(controller.getSshPort());
                if (!p.equals(text(sshPortInput))) sshPortInput.setText(p);
            }
            sshBindGroup.check("0.0.0.0".equals(controller.getSshBind())
                    ? R.id.sshBindAny : R.id.sshBindLoopback);
            String mode = controller.getSshForwardMode();
            sshModeGroup.check(SshManager.MODE_AUTO.equals(mode) ? R.id.sshModeAuto
                    : SshManager.MODE_MANUAL.equals(mode) ? R.id.sshModeManual
                    : R.id.sshModeOff);
            sshX11.setChecked(controller.isSshX11());
            String policy = controller.getSshForwardPolicy();
            int policyId = "local".equals(policy) ? R.id.rbFwdLocal
                    : "yes".equals(policy) ? R.id.rbFwdYes
                    : "remote".equals(policy) ? R.id.rbFwdRemote : R.id.rbFwdNo;
            sshForwardPolicy.check(policyId);
            if (!sshPermitOpen.hasFocus()) {
                String permit = controller.getSshPermitOpen();
                if (!permit.equals(text(sshPermitOpen))) sshPermitOpen.setText(permit);
            }
            updateForwardVisibility();

            // FTP
            String ftpUrl = controller.getFtpAddress();
            boolean ftpRunning = controller.getFtpPhase() == RuntimeController.Phase.RUNNING;
            ftpAddress.setVisibility(ftpRunning ? View.VISIBLE : View.GONE);
            if (ftpRunning) ftpAddress.setText(ftpUrl);
            ftpCopyAddress.setEnabled(ftpRunning);
            ftpStatus.setText(phaseText(controller.getFtpPhase(), null)
                    + (controller.getFtpError() == null ? "" : " · " + controller.getFtpError()));
            if (!ftpPortInput.hasFocus()) {
                String p = String.valueOf(controller.getFtpPort());
                if (!p.equals(text(ftpPortInput))) ftpPortInput.setText(p);
            }
            ftpBindGroup.check("0.0.0.0".equals(controller.getFtpBind())
                    ? R.id.ftpBindAny : R.id.ftpBindLoopback);
            if (!ftpUserInput.hasFocus()) {
                if (!controller.getFtpUser().equals(text(ftpUserInput))) ftpUserInput.setText(controller.getFtpUser());
            }
            if (!ftpPassInput.hasFocus()) {
                if (!controller.getFtpPass().equals(text(ftpPassInput))) ftpPassInput.setText(controller.getFtpPass());
            }
            ftpRootText.setText(getString(R.string.ftp_root_path));

            // Appearance
            if (ThemeManager.MODE_LIGHT.equals(ThemeManager.mode(this))) themeModeGroup.check(R.id.modeLight);
            else if (ThemeManager.MODE_DARK.equals(ThemeManager.mode(this))) themeModeGroup.check(R.id.modeDark);
            else themeModeGroup.check(R.id.modeSystem);
            int selectedMd = ThemeManager.selected(this);
            for (int i = 0; i < mdGroup.getChildCount(); i++) {
                View v = mdGroup.getChildAt(i);
                if (v instanceof MaterialRadioButton && ((int) v.getTag()) == selectedMd) {
                    ((MaterialRadioButton) v).setChecked(true);
                }
            }
            renderPalette();
        } finally {
            updating = false;
        }
        updateBatteryCard();
    }

    private void updateForwardVisibility() {
        int id = sshModeGroup.getCheckedRadioButtonId();
        boolean auto = id == R.id.sshModeAuto;
        boolean manual = id == R.id.sshModeManual;
        sshAutoGroup.setVisibility(auto ? View.VISIBLE : View.GONE);
        sshManualGroup.setVisibility(manual ? View.VISIBLE : View.GONE);
        sshApplyForward.setVisibility(manual ? View.VISIBLE : View.GONE);
    }

    private String phaseText(RuntimeController.Phase phase, String extra) {
        String base;
        switch (phase) {
            case STARTING: base = getString(R.string.status_starting); break;
            case RUNNING: base = getString(R.string.status_running); break;
            case STOPPING: base = getString(R.string.status_stopping); break;
            case ERROR: base = getString(R.string.status_error); break;
            default: base = getString(R.string.status_idle);
        }
        return extra == null || extra.isEmpty() ? base : base + " · " + extra;
    }

    private static String text(EditText e) {
        return e.getText() == null ? "" : e.getText().toString();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void updateBatteryCard() {
        if (batteryDismissed) {
            batteryCard.setVisibility(View.GONE);
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryCard.setVisibility(ignoring ? View.GONE : View.VISIBLE);
    }

    // -------------------------------------------------------------- actions
    private void applySshConnection() {
        Integer port = parsePort(text(sshPortInput));
        if (port == null) {
            sshPortLayout.setError("端口需在 1024–65535");
            return;
        }
        sshPortLayout.setError(null);
        String bind = sshBindGroup.getCheckedRadioButtonId() == R.id.sshBindAny ? "0.0.0.0" : "127.0.0.1";
        controller.applySshConnection(port, bind);
        toast(getString(R.string.apply_restart));
    }

    private void applySshForward() {
        applyForwardMode();
    }

    private void applyForwardMode() {
        int id = sshModeGroup.getCheckedRadioButtonId();
        String mode = id == R.id.sshModeAuto ? SshManager.MODE_AUTO
                : id == R.id.sshModeManual ? SshManager.MODE_MANUAL
                : SshManager.MODE_OFF;
        int policyId = sshForwardPolicy.getCheckedRadioButtonId();
        String policy = policyId == R.id.rbFwdLocal ? "local"
                : policyId == R.id.rbFwdYes ? "yes"
                : policyId == R.id.rbFwdRemote ? "remote" : "no";
        controller.applySshForward(mode, policy, sshX11.isChecked(), text(sshPermitOpen));
        toast(getString(R.string.forward_restart_notice));
    }

    private void applyFtpSettings() {
        Integer port = parsePort(text(ftpPortInput));
        if (port == null) {
            toast("端口需在 1024–65535");
            return;
        }
        String bind = ftpBindGroup.getCheckedRadioButtonId() == R.id.ftpBindAny ? "0.0.0.0" : "127.0.0.1";
        String user = text(ftpUserInput).trim();
        String pass = text(ftpPassInput);
        if (user.isEmpty()) {
            toast("用户名不能为空");
            return;
        }
        if (pass.isEmpty()) {
            toast("密码不能为空");
            return;
        }
        controller.applyFtpSettings(port, bind, user, pass);
        toast(getString(R.string.apply_restart));
    }

    private static Integer parsePort(String s) {
        try {
            int p = Integer.parseInt(s.trim());
            return p >= 1024 && p <= 65535 ? p : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void confirmPair() {
        if (controller.getOcPhase() != RuntimeController.Phase.RUNNING) {
            toast(getString(R.string.pair_hint));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.pair_confirm_title)
                .setMessage(R.string.pair_confirm_body)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.continue_action, (d, w) -> {
                    toast(getString(R.string.toast_pair_running));
                    controller.pairOpencode();
                })
                .show();
    }

    private void renderRuntime() {
        String appVersion = BuildConfig.VERSION_NAME;
        runtimeCompat.setText(getString(R.string.runtime_compat, RuntimeImporter.majorMinor(appVersion)));
        boolean ready = controller.isRuntimeReady();
        boolean importing = controller.isRuntimeImporting();
        String error = controller.getRuntimeError();
        String version = controller.getRuntimeVersion();
        runtimeAppVersion.setText(getString(R.string.runtime_app_version, BuildConfig.VERSION_NAME));
        runtimeProgressWrap.setVisibility(importing ? View.VISIBLE : View.GONE);
        if (importing) {
            int pct = controller.getRuntimeImportProgress();
            runtimeProgress.setProgress(pct);
            runtimeProgressText.setText(getString(R.string.runtime_importing) + " " + pct + "%");
            runtimeStatus.setText(R.string.runtime_importing);
            runtimeDetail.setText("");
        } else if (ready) {
            runtimeStatus.setText(getString(R.string.runtime_installed,
                    RuntimeImporter.displayVersion(version)));
            List<String> components = controller.getRuntimeComponents();
            String build = controller.getRuntimeBuildId();
            runtimeDetail.setText((components.isEmpty() ? ""
                    : getString(R.string.runtime_components, String.join("\n", components)) + "\n")
                    + "build " + (build == null ? "" : build));
        } else if (error != null) {
            runtimeStatus.setText(getString(R.string.runtime_incompatible, error));
            runtimeDetail.setText("");
        } else {
            runtimeStatus.setText(R.string.runtime_not_installed);
            runtimeDetail.setText("");
        }
        runtimeImport.setEnabled(!importing);
        runtimeDelete.setEnabled(!importing && (ready || error != null));
    }

    private void pickRuntimeArchive() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/gzip", "application/x-gzip", "application/octet-stream"
        });
        try {
            startActivityForResult(intent, REQ_IMPORT_RUNTIME);
        } catch (Exception e) {
            toast(getString(R.string.open_failed, String.valueOf(e.getMessage())));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT_RUNTIME || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        controller.importRuntime(uri, new RuntimeController.ImportCallback() {
            @Override
            public void onProgress(int percent) {
                runOnUiThread(MainActivity.this::render);
            }

            @Override
            public void onResult(boolean ok, String error) {
                runOnUiThread(() -> {
                    if (ok) toast(getString(R.string.runtime_import_done));
                    else toast(getString(R.string.runtime_import_failed, String.valueOf(error)));
                    render();
                });
            }
        });
    }

    private void confirmDeleteRuntime() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.runtime_delete_title)
                .setMessage(R.string.runtime_delete_body)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (d, w) -> controller.deleteRuntime())
                .show();
    }

    private void showLogDialog() {
        String log = controller.getLogText();
        TextView tv = new TextView(this);
        tv.setText(log.isEmpty() ? "（暂无日志）" : log);
        tv.setTextSize(11f);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(tv);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.log_title)
                .setView(scroll)
                .setNegativeButton(R.string.close, null)
                .setNeutralButton(R.string.copy_log, (d, w) -> copy(log, "log"))
                .show();
    }

    private void open(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast(getString(R.string.open_failed, String.valueOf(e.getMessage())));
        }
    }

    private void copy(String text, String label) {
        if (text == null || text.isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        toast(getString(R.string.toast_copied));
    }

    private void requestIgnoreBattery() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                toast(getString(R.string.open_failed, String.valueOf(e2.getMessage())));
            }
        }
    }

    private void startRuntimeService() {
        Intent intent = new Intent(this, RuntimeService.class);
        intent.setAction(RuntimeService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
        else startService(intent);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
