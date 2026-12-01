package io.github.mylilingyun.dshopencode;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Single owner of the bundled runtime: extraction, proot processes, links and
 * persisted switch state. All heavy work runs on one worker thread; UI
 * listeners are notified on the main thread.
 */
public final class RuntimeController {
    private static final String TAG = "DSHOC";
    private static final Pattern DSH_LINK = Pattern.compile("(https?://\\S+)");
    private static final Pattern SERVE_LINK = Pattern.compile("server listening on (https?://\\S+)");
    private static final Pattern PAIR_LINK = Pattern.compile("(https?://[^\\s]+/auth/connect/[A-Za-z0-9_\\-]+)");

    public enum Phase {IDLE, STARTING, RUNNING, STOPPING, ERROR}

    public interface Listener {
        void onRuntimeChanged();
    }

    private static RuntimeController instance;

    public static synchronized RuntimeController get(Context context) {
        if (instance == null) instance = new RuntimeController(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final LogRing log = new LogRing(1200);
    private final File filesDir;
    private final File prootDir;

    private volatile boolean runtimeReady;
    private volatile boolean preparing;
    private volatile int installProgress;
    private volatile String runtimeError;
    private volatile String runtimeVersion = "";
    private volatile String runtimeBuildId = "";
    private volatile List<String> runtimeComponents = Collections.emptyList();
    private volatile boolean runtimeImporting;
    private volatile int runtimeImportProgress;

    private volatile String dshLink;
    private volatile String ocServiceUrl;
    private volatile String pairLink;
    private volatile boolean pairBusy;
    private volatile Phase dshPhase = Phase.IDLE;
    private volatile Phase ocPhase = Phase.IDLE;
    private volatile boolean dshEnabled;
    private volatile boolean ocEnabled;
    private volatile boolean dshUserStopped;
    private volatile boolean ocUserStopped;
    private int dshRestarts;
    private int ocRestarts;

    private Process dshProc;
    private Process ocProc;

    private final SshManager ssh;
    private final FtpServer ftpServer;
    private volatile boolean sshEnabled;
    private volatile boolean ftpEnabled;
    private volatile int sshPort;
    private volatile String sshBind;
    private volatile String sshForwardMode;
    private volatile boolean sshX11;
    private volatile String sshForwardPolicy;
    private volatile String sshPermitOpen;
    private volatile int ftpPort;
    private volatile String ftpBind;
    private volatile String ftpUser;
    private volatile String ftpPass;
    private volatile String ftpError;
    private File rootfs;
    private File home;
    private File tmp;
    private File l2s;
    private boolean notifyScheduled;

    private RuntimeController(Context context) {
        app = context;
        prefs = context.getSharedPreferences("runtime", Context.MODE_PRIVATE);
        filesDir = context.getFilesDir();
        rootfs = new File(filesDir, "runtime/rootfs");
        prootDir = new File(rootfs, "opt/proot");
        dshEnabled = prefs.getBoolean("dsh_enabled", false);
        ocEnabled = prefs.getBoolean("oc_enabled", false);
        home = new File(filesDir, "home");
        tmp = new File(filesDir, "tmp");
        l2s = new File(filesDir, "l2s");
        sshEnabled = prefs.getBoolean("ssh_enabled", false);
        ftpEnabled = prefs.getBoolean("ftp_enabled", false);
        sshPort = prefs.getInt("ssh_port", 2222);
        sshBind = prefs.getString("ssh_bind", "127.0.0.1");
        sshForwardMode = prefs.getString("ssh_forward_mode", null);
        if (sshForwardMode == null) {
            // 1.0.0 pre-release migration: auto+forward -> auto, auto -> off.
            boolean oldAuto = prefs.getBoolean("ssh_auto", true);
            boolean oldForward = prefs.getBoolean("ssh_forward", false);
            sshForwardMode = oldAuto
                    ? (oldForward ? SshManager.MODE_AUTO : SshManager.MODE_OFF)
                    : SshManager.MODE_MANUAL;
            prefs.edit().putString("ssh_forward_mode", sshForwardMode).apply();
        }
        sshX11 = prefs.getBoolean("ssh_x11", false);
        sshForwardPolicy = prefs.getString("ssh_fwd_policy", "no");
        sshPermitOpen = prefs.getString("ssh_permit_open", "");
        ftpPort = prefs.getInt("ftp_port", 2121);
        ftpBind = prefs.getString("ftp_bind", "127.0.0.1");
        ftpUser = prefs.getString("ftp_user", "dsh");
        ftpPass = prefs.getString("ftp_pass", "");
        if (ftpPass == null || ftpPass.isEmpty()) {
            ftpPass = randomPassword();
            prefs.edit().putString("ftp_pass", ftpPass).apply();
        }
        ssh = new SshManager(prootDir, rootfs, home, tmp, l2s, new SshManager.Hooks() {
            public void log(String line) { logLine(line); }
            public void changed() { notifyChanged(); }
        });
        ftpServer = new FtpServer(new FtpServer.Hooks() {
            public void log(String line) { logLine(line); }
            public void changed() { notifyChanged(); }
        });
    }

    private static String randomPassword() {
        String alphabet = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        java.security.SecureRandom random = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return sb.toString();
    }

    // ------------------------------------------------------------- listeners
    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    private void notifyChanged() {
        if (notifyScheduled) return;
        notifyScheduled = true;
        main.post(() -> {
            notifyScheduled = false;
            for (Listener l : listeners) {
                try { l.onRuntimeChanged(); } catch (RuntimeException e) { Log.w(TAG, "listener", e); }
            }
        });
    }

    public void logLine(String line) {
        log.add(line);
        Log.i(TAG, line);
        notifyChanged();
    }

    // ---------------------------------------------------------------- getters
    public boolean isRuntimeReady() { return runtimeReady; }
    public boolean isPreparing() { return preparing; }
    public int getInstallProgress() { return installProgress; }
    public String getRuntimeError() { return runtimeError; }
    public String getRuntimeVersion() { return runtimeVersion; }
    public String getRuntimeBuildId() { return runtimeBuildId; }
    public String getDshLink() { return dshLink; }
    public String getPairLink() { return pairLink; }
    public String getOcServiceUrl() { return ocServiceUrl; }
    public boolean isPairBusy() { return pairBusy; }
    public Phase getDshPhase() { return dshPhase; }
    public Phase getOcPhase() { return ocPhase; }
    public boolean isDshEnabled() { return dshEnabled; }
    public boolean isOcEnabled() { return ocEnabled; }
    public String getLogText() { return log.text(); }
    public File getHome() { return home; }

    public boolean isSshEnabled() { return sshEnabled; }
    public Phase getSshPhase() { return mapSshPhase(ssh.phase()); }
    public int getSshListeningPort() { return ssh.listeningPort(); }
    public String getSshError() { return ssh.error(); }
    public int getSshPort() { return sshPort; }
    public String getSshBind() { return sshBind; }
    public String getSshForwardMode() { return sshForwardMode; }
    public boolean isSshX11() { return sshX11; }
    public String getSshForwardPolicy() { return sshForwardPolicy; }
    public String getSshPermitOpen() { return sshPermitOpen; }

    public boolean isFtpEnabled() { return ftpEnabled; }
    public Phase getFtpPhase() {
        if (ftpServer.isRunning()) return Phase.RUNNING;
        return ftpError == null ? Phase.IDLE : Phase.ERROR;
    }
    public String getFtpError() { return ftpError; }
    public int getFtpPort() { return ftpPort; }
    public String getFtpBind() { return ftpBind; }
    public String getFtpUser() { return ftpUser; }
    public String getFtpPass() { return ftpPass; }
    public String getFtpAddress() { return ftpServer.address(); }
    public File getFtpRoot() { return new File(home, "ftp"); }

    private static Phase mapSshPhase(SshManager.Phase p) {
        switch (p) {
            case STARTING: return Phase.STARTING;
            case RUNNING: return Phase.RUNNING;
            case ERROR: return Phase.ERROR;
            default: return Phase.IDLE;
        }
    }

    public List<String> getAuthorizedKeys() { return SshKeys.read(home); }

    public void addAuthorizedKey(String line, Callback cb) {
        worker.execute(() -> {
            try {
                SshKeys.add(home, line);
                cb.done(true, null);
            } catch (IOException e) {
                cb.done(false, e.getMessage());
            }
            notifyChanged();
        });
    }

    public void removeAuthorizedKey(int index, Callback cb) {
        worker.execute(() -> {
            try {
                SshKeys.remove(home, index);
                cb.done(true, null);
            } catch (IOException e) {
                cb.done(false, e.getMessage());
            }
            notifyChanged();
        });
    }

    public interface Callback {
        void done(boolean ok, String error);
    }

    // -------------------------------------------------------------- lifecycle
    public void ensureRuntime() {
        worker.execute(this::ensureRuntimeSync);
    }

    /** Called by the foreground service after a restart: resume persisted switches. */
    public void restore() {
        worker.execute(() -> {
            ensureRuntimeSync();
            if (runtimeReady) {
                if (dshEnabled && dshProc == null) startDshInternal();
                if (ocEnabled && ocProc == null) startOcInternal();
                if (sshEnabled && ssh.phase() != SshManager.Phase.RUNNING) startSshInternal();
                if (ftpEnabled) startFtpInternal();
            }
        });
    }

    public void setDshEnabled(boolean enabled) {
        dshEnabled = enabled;
        prefs.edit().putBoolean("dsh_enabled", enabled).apply();
        worker.execute(() -> {
            if (enabled) {
                ensureRuntimeSync();
                if (runtimeReady) startDshInternal();
            } else {
                stopDshInternal();
            }
        });
        notifyChanged();
    }

    public void setOcEnabled(boolean enabled) {
        ocEnabled = enabled;
        prefs.edit().putBoolean("oc_enabled", enabled).apply();
        worker.execute(() -> {
            if (enabled) {
                ensureRuntimeSync();
                if (runtimeReady) startOcInternal();
            } else {
                stopOcInternal();
            }
        });
        notifyChanged();
    }

    public void pairOpencode() {
        worker.execute(() -> {
            if (ocPhase != Phase.RUNNING || ocProc == null) {
                logLine("pair: opencode 服务未运行");
                return;
            }
            pairBusy = true;
            pairLink = null;
            notifyChanged();
            logLine("pair: 正在执行 opencode pair");
            Process p = null;
            try {
                p = ProotRunner.start(prootDir, rootfs, home, tmp, l2s, ProotRunner.opencodePair());
                BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()));
                String line;
                while ((line = reader.readLine()) != null) {
                    logLine("[pair] " + line);
                    Matcher m = PAIR_LINK.matcher(line);
                    if (m.find()) pairLink = m.group(1);
                }
                p.waitFor();
            } catch (Exception e) {
                logLine("pair 失败: " + e);
            } finally {
                pairBusy = false;
                if (pairLink == null) logLine("pair: 未解析到一次性链接，请查看日志");
                notifyChanged();
            }
        });
    }

    public void stopAll() {
        worker.execute(() -> stopAllInternal(true));
    }

    // ------------------------------------------------------------- installation
    private void ensureRuntimeSync() {
        if (runtimeReady) return;
        synchronized (this) {
            if (runtimeReady || preparing) return;
            preparing = true;
        }
        installProgress = 0;
        notifyChanged();
        try {
            loadRuntimeState();
            if (runtimeReady) {
                prepareWritableDirs();
                configureDns();
                logLine("运行时已就绪: " + runtimeVersion + " (" + String.join(", ", runtimeComponents) + ")");
                if (dshEnabled && dshProc == null) startDshInternal();
                if (ocEnabled && ocProc == null) startOcInternal();
                if (sshEnabled) startSshInternal();
                if (ftpEnabled) startFtpInternal();
            }
        } catch (Exception e) {
            runtimeError = String.valueOf(e.getMessage());
            logLine("运行时检查失败: " + e);
            Log.e(TAG, "runtime state", e);
        } finally {
            preparing = false;
            notifyChanged();
        }
    }

    private void loadRuntimeState() throws Exception {
        runtimeReady = false;
        runtimeVersion = "";
        runtimeBuildId = "";
        runtimeComponents = Collections.emptyList();
        File runtimeDir = new File(filesDir, "runtime");
        File manifest = new File(runtimeDir, "manifest.json");
        File nodeBin = new File(rootfs, "opt/node/bin/node");
        File dshBin = new File(rootfs, "opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js");
        File ocBin = new File(rootfs, "opt/opencode/bin/opencode");
        if (!manifest.isFile()) {
            runtimeError = null;
            return;
        }
        String json = readText(manifest);
        JSONObject m = new JSONObject(json);
        int schema = m.optInt("schema", 0);
        if (schema != RuntimeImporter.SCHEMA) {
            runtimeError = "运行时格式 schema " + schema + " 不受支持（需要 "
                    + RuntimeImporter.SCHEMA + "），请重新生成/导入运行时";
            return;
        }
        String version = m.optString("runtimeVersion");
        String appVersion = BuildConfig.VERSION_NAME;
        if (!RuntimeImporter.compatible(version, appVersion)) {
            runtimeError = "运行时 " + version + " 与 App " + appVersion
                    + " 不兼容（需主版本相同，且运行时次版本 ≤ App 次版本）";
            return;
        }
        if (!nodeBin.isFile() || !dshBin.isFile() || !ocBin.isFile()) {
            runtimeError = "运行时内容不完整，请重新导入";
            return;
        }
        runtimeVersion = version;
        runtimeBuildId = m.optString("buildId");
        runtimeComponents = parseComponents(m.opt("components"),
                m.optString("distro"), m.optString("distroVersion"));
        runtimeError = null;
        runtimeReady = true;
    }

    /** Version of the currently extracted runtime, or null when none/corrupt. */
    private String installedRuntimeVersion() {
        try {
            File manifest = new File(new File(filesDir, "runtime"), "manifest.json");
            if (!manifest.isFile()) return null;
            String v = new JSONObject(readText(manifest)).optString("runtimeVersion");
            return (v == null || v.isEmpty()) ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    public interface ImportCallback {
        void onProgress(int percent);
        void onResult(boolean ok, String error);
    }

    public boolean isRuntimeImporting() { return runtimeImporting; }
    public int getRuntimeImportProgress() { return runtimeImportProgress; }
    public List<String> getRuntimeComponents() { return runtimeComponents; }

    /** Manifest schema 4 stores components as a {name: version} object. */
    private static List<String> parseComponents(Object raw, String distro, String distroVersion) {
        List<String> out = new ArrayList<>();
        String distroName = distro == null ? "" : distro.trim();
        String distroVer = distroVersion == null ? "" : distroVersion.trim();
        if (!distroName.isEmpty()) {
            out.add(distroVer.isEmpty() ? distroName : distroName + "-" + distroVer);
        }
        if (!(raw instanceof JSONObject)) return out;
        JSONObject components = (JSONObject) raw;
        // Stable display order; unknown keys are appended alphabetically.
        String[] order = {"node", "dsh", "opencode", "ssh", "pnpm"};
        List<String> keys = new ArrayList<>();
        for (String key : order) {
            if (components.has(key)) keys.add(key);
        }
        List<String> extra = new ArrayList<>();
        java.util.Iterator<String> it = components.keys();
        while (it.hasNext()) {
            String key = it.next();
            if (!keys.contains(key)) extra.add(key);
        }
        Collections.sort(extra);
        keys.addAll(extra);
        for (String key : keys) {
            String value = components.optString(key, "").trim();
            if (!value.isEmpty()) out.add(key + "-" + value);
        }
        return out;
    }

    /** Import a standalone runtime .tar.gz selected through SAF. */
    public void importRuntime(final Uri uri, final ImportCallback callback) {
        worker.execute(() -> {
            runtimeImporting = true;
            runtimeImportProgress = 0;
            notifyChanged();
            String failure = null;
            try {
                JSONObject m = RuntimeImporter.readManifest(app, uri);
                int schema = m.optInt("schema", 0);
                if (schema != RuntimeImporter.SCHEMA) {
                    throw new IOException("运行时 manifest schema " + schema + " 不受支持（需要 "
                            + RuntimeImporter.SCHEMA + "），请重新生成运行时");
                }
                String version = m.optString("runtimeVersion");
                if (!RuntimeImporter.compatible(version, BuildConfig.VERSION_NAME)) {
                    throw new IOException("运行时 " + version + " 与 App " + BuildConfig.VERSION_NAME
                            + " 不兼容（需主版本相同，且运行时次版本 ≤ App 次版本）");
                }
                String installedVersion = installedRuntimeVersion();
                if (installedVersion != null && !RuntimeImporter.isNewer(version, installedVersion)) {
                    throw new IOException("已安装运行时 " + installedVersion
                            + "，请导入更新版本（需大于 " + installedVersion + "）");
                }
                long rootfsBytes = m.optLong("rootfsBytes", 0);
                long need = Math.max(rootfsBytes, 900L << 20) + (300L << 20);
                long available = new StatFs(filesDir.getAbsolutePath()).getAvailableBytes();
                if (available < need) {
                    throw new IOException("存储空间不足：可用 " + (available >> 20) + "MB，需要约 "
                            + (need >> 20) + "MB");
                }

                // Validation passed: now stop everything and clear the switches.
                // Services are intentionally left stopped after import, so a
                // checked switch would be lying about their state.
                stopAllInternal(true);

                File runtimeDir = new File(filesDir, "runtime");
                File tmpDir = new File(filesDir, "runtime.tmp");
                // Remove the old tree first so extraction
                // needs only one copy worth of free space; a failed import can
                // simply be retried.
                deleteRecursive(runtimeDir);
                runtimeReady = false;
                deleteRecursive(tmpDir);
                if (!tmpDir.mkdirs() && !tmpDir.isDirectory()) throw new IOException("无法创建临时目录");
                logLine("开始导入运行时 " + version);
                final long total = rootfsBytes;
                RuntimeImporter.extract(app, uri, tmpDir, total, pct -> {
                    if (pct > runtimeImportProgress) {
                        runtimeImportProgress = pct;
                        callback.onProgress(pct);
                        notifyChanged();
                    }
                });
                if (!tmpDir.renameTo(runtimeDir)) throw new IOException("无法启用新运行时");
                runtimeImportProgress = 100;
                loadRuntimeState();
                if (!runtimeReady) throw new IOException(runtimeError == null ? "运行时校验失败" : runtimeError);
                prepareWritableDirs();
                configureDns();
                runLdconfig();
                logLine("运行时导入完成: " + runtimeVersion);
            } catch (Exception e) {
                failure = String.valueOf(e.getMessage());
                logLine("运行时导入失败: " + e);
                Log.e(TAG, "import runtime", e);
            } finally {
                runtimeImporting = false;
                notifyChanged();
                callback.onResult(failure == null, failure);
            }
        });
    }

    /** Remove the extracted runtime; service toggles are cleared. */
    public void deleteRuntime() {
        worker.execute(() -> {
            stopAllInternal(true);
            deleteRecursive(new File(filesDir, "runtime"));
            runtimeReady = false;
            runtimeError = null;
            runtimeVersion = "";
            runtimeBuildId = "";
            runtimeComponents = Collections.emptyList();
            logLine("运行时已删除");
            notifyChanged();
        });
    }

    private void stopAllInternal(boolean clearPrefs) {
        dshEnabled = false;
        ocEnabled = false;
        sshEnabled = false;
        ftpEnabled = false;
        if (clearPrefs) {
            prefs.edit().putBoolean("dsh_enabled", false).putBoolean("oc_enabled", false)
                    .putBoolean("ssh_enabled", false).putBoolean("ftp_enabled", false).apply();
        }
        stopDshInternal();
        stopOcInternal();
        ssh.stop();
        ftpServer.stop();
    }

    private void runLdconfig() {
        Process p = null;
        try {
            p = ProotRunner.start(prootDir, rootfs, home, tmp, l2s, "/sbin/ldconfig");
            if (!p.waitFor(120, TimeUnit.SECONDS)) p.destroyForcibly();
            logLine("ldconfig 完成");
        } catch (Exception e) {
            logLine("ldconfig 跳过: " + e);
            if (p != null) p.destroyForcibly();
        }
    }

    private void prepareWritableDirs() {
        home.mkdirs();
        tmp.mkdirs();
        l2s.mkdirs();
        new File(home, "workspace").mkdirs();
        // link2symlink writes into PROOT_L2S_DIR; the same absolute path must
        // exist inside the guest for the bind to resolve.
        new File(rootfs.getAbsolutePath() + l2s.getAbsolutePath()).mkdirs();
    }

    private void configureDns() {
        StringBuilder sb = new StringBuilder();
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network network = cm.getActiveNetwork();
                if (network != null) {
                    LinkProperties lp = cm.getLinkProperties(network);
                    if (lp != null) {
                        for (java.net.InetAddress dns : lp.getDnsServers()) {
                            if (dns != null && dns.getHostAddress() != null) {
                                sb.append("nameserver ").append(dns.getHostAddress()).append('\n');
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "dns", e);
        }
        if (sb.length() == 0) {
            sb.append("nameserver 223.5.5.5\nnameserver 1.1.1.1\n");
        }
        File resolv = new File(rootfs, "etc/resolv.conf");
        try (FileOutputStream out = new FileOutputStream(resolv)) {
            out.write(sb.toString().getBytes("UTF-8"));
        } catch (IOException e) {
            Log.w(TAG, "resolv", e);
        }
    }

    // ----------------------------------------------------------------- DSH
    private void startDshInternal() {
        synchronized (this) {
            if (dshProc != null) return;
            dshUserStopped = false;
            dshPhase = Phase.STARTING;
            dshLink = null;
        }
        notifyChanged();
        logLine("DSH: 启动中");
        try {
            final Process p = ProotRunner.start(prootDir, rootfs, home, tmp, l2s, ProotRunner.dshWeb());
            synchronized (this) { dshProc = p; }
            pump(p, "dsh", line -> {
                Matcher m = DSH_LINK.matcher(line);
                if (line.contains("dsh web:") && m.find()) {
                    dshLink = m.group(1);
                    dshPhase = Phase.RUNNING;
                    logLine("DSH: 已就绪 " + dshLink);
                    notifyChanged();
                }
            }, () -> onDshExit(p));
        } catch (Exception e) {
            logLine("DSH: 启动失败 " + e);
            dshPhase = Phase.ERROR;
            notifyChanged();
        }
    }

    private void onDshExit(Process p) {
        synchronized (this) {
            if (dshProc != p) return;
            dshProc = null;
            dshLink = null;
        }
        if (!dshEnabled || dshUserStopped) {
            dshPhase = Phase.IDLE;
            notifyChanged();
            return;
        }
        if (dshRestarts < 2) {
            dshRestarts++;
            logLine("DSH: 进程退出，3 秒后重启（" + dshRestarts + "/2）");
            dshPhase = Phase.STARTING;
            notifyChanged();
            main.postDelayed(() -> worker.execute(this::startDshInternal), 3000);
        } else {
            logLine("DSH: 多次退出，停止重试");
            dshPhase = Phase.ERROR;
            notifyChanged();
        }
    }

    private void stopDshInternal() {
        Process p;
        synchronized (this) {
            dshUserStopped = true;
            p = dshProc;
            dshPhase = Phase.STOPPING;
        }
        notifyChanged();
        kill(p);
        synchronized (this) {
            dshProc = null;
            dshLink = null;
            dshPhase = Phase.IDLE;
            dshRestarts = 0;
        }
        logLine("DSH: 已停止");
        notifyChanged();
    }

    // ------------------------------------------------------------- opencode
    private void startOcInternal() {
        synchronized (this) {
            if (ocProc != null) return;
            ocUserStopped = false;
            ocPhase = Phase.STARTING;
            ocServiceUrl = null;
            pairLink = null;
        }
        notifyChanged();
        logLine("opencode: 启动中");
        try {
            final Process p = ProotRunner.start(prootDir, rootfs, home, tmp, l2s,
                    ProotRunner.opencodeServe());
            synchronized (this) { ocProc = p; }
            pump(p, "opencode", line -> {
                Matcher m = SERVE_LINK.matcher(line);
                if (m.find()) {
                    ocServiceUrl = m.group(1);
                    ocPhase = Phase.RUNNING;
                    logLine("opencode: 服务已就绪 " + ocServiceUrl);
                    notifyChanged();
                }
            }, () -> onOcExit(p));
        } catch (Exception e) {
            logLine("opencode: 启动失败 " + e);
            ocPhase = Phase.ERROR;
            notifyChanged();
        }
    }

    private void onOcExit(Process p) {
        synchronized (this) {
            if (ocProc != p) return;
            ocProc = null;
            ocServiceUrl = null;
            pairLink = null;
        }
        if (!ocEnabled || ocUserStopped) {
            ocPhase = Phase.IDLE;
            notifyChanged();
            return;
        }
        if (ocRestarts < 2) {
            ocRestarts++;
            logLine("opencode: 进程退出，3 秒后重启（" + ocRestarts + "/2）");
            ocPhase = Phase.STARTING;
            notifyChanged();
            main.postDelayed(() -> worker.execute(this::startOcInternal), 3000);
        } else {
            logLine("opencode: 多次退出，停止重试");
            ocPhase = Phase.ERROR;
            notifyChanged();
        }
    }

    private void stopOcInternal() {
        Process p;
        synchronized (this) {
            ocUserStopped = true;
            p = ocProc;
            ocPhase = Phase.STOPPING;
        }
        notifyChanged();
        kill(p);
        synchronized (this) {
            ocProc = null;
            ocServiceUrl = null;
            pairLink = null;
            ocPhase = Phase.IDLE;
            ocRestarts = 0;
        }
        logLine("opencode: 已停止");
        notifyChanged();
    }

    // ------------------------------------------------------------------ ssh
    public void setSshEnabled(boolean enabled) {
        sshEnabled = enabled;
        prefs.edit().putBoolean("ssh_enabled", enabled).apply();
        worker.execute(() -> {
            if (enabled) {
                ensureRuntimeSync();
                if (runtimeReady) startSshInternal();
            } else {
                ssh.stop();
            }
        });
        notifyChanged();
    }

    public void applySshConnection(int port, String bind) {
        sshPort = port;
        sshBind = bind;
        prefs.edit().putInt("ssh_port", port).putString("ssh_bind", bind).apply();
        worker.execute(this::restartSshIfRunning);
        notifyChanged();
    }

    public void applySshForward(String mode, String policy, boolean x11, String permitOpen) {
        sshForwardMode = mode;
        sshForwardPolicy = policy;
        sshX11 = x11;
        sshPermitOpen = permitOpen == null ? "" : permitOpen;
        prefs.edit().putString("ssh_forward_mode", mode)
                .putString("ssh_fwd_policy", policy)
                .putBoolean("ssh_x11", x11)
                .putString("ssh_permit_open", sshPermitOpen)
                .apply();
        worker.execute(this::restartSshIfRunning);
        notifyChanged();
    }

    private SshManager.Settings sshSettings() {
        SshManager.Settings s = new SshManager.Settings();
        s.port = sshPort;
        s.bind = sshBind;
        s.forwardMode = sshForwardMode;
        s.forwardPolicy = sshForwardPolicy;
        s.x11 = sshX11;
        s.permitOpen = sshPermitOpen;
        return s;
    }

    private void startSshInternal() {
        if (ssh.phase() == SshManager.Phase.STARTING || ssh.phase() == SshManager.Phase.RUNNING) return;
        ssh.start(sshSettings());
    }

    private void restartSshIfRunning() {
        if (ssh.phase() == SshManager.Phase.RUNNING || ssh.phase() == SshManager.Phase.STARTING) {
            ssh.restart(sshSettings());
        }
    }

    // ------------------------------------------------------------------ ftp
    public void setFtpEnabled(boolean enabled) {
        ftpEnabled = enabled;
        prefs.edit().putBoolean("ftp_enabled", enabled).apply();
        worker.execute(() -> {
            if (enabled) startFtpInternal();
            else ftpServer.stop();
        });
        notifyChanged();
    }

    public void applyFtpSettings(int port, String bind, String user, String pass) {
        ftpPort = port;
        ftpBind = bind;
        ftpUser = user;
        ftpPass = pass;
        prefs.edit().putInt("ftp_port", port).putString("ftp_bind", bind)
                .putString("ftp_user", user).putString("ftp_pass", pass).apply();
        worker.execute(() -> {
            if (ftpEnabled) {
                ftpServer.stop();
                startFtpInternal();
            }
        });
        notifyChanged();
    }

    public String regenerateFtpPassword() {
        String pass = randomPassword();
        ftpPass = pass;
        prefs.edit().putString("ftp_pass", pass).apply();
        notifyChanged();
        return pass;
    }

    private void startFtpInternal() {
        try {
            ftpError = null;
            ftpServer.start(ftpPort, ftpBind, ftpUser, ftpPass, getFtpRoot());
            logLine("FTP: 已启动 " + ftpServer.address());
        } catch (Exception e) {
            ftpError = String.valueOf(e.getMessage());
            logLine("FTP: 启动失败 " + e);
        }
        notifyChanged();
    }

    // ---------------------------------------------------------------- helpers
    private interface LineHandler {
        void onLine(String line);
    }

    private void pump(final Process process, final String tag, final LineHandler handler, final Runnable onExit) {
        Thread t = new Thread(() -> {
            try {
                BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
                String line;
                while ((line = reader.readLine()) != null) {
                    logLine("[" + tag + "] " + line);
                    try { handler.onLine(line); } catch (RuntimeException e) { Log.w(TAG, "handler", e); }
                }
            } catch (IOException e) {
                logLine("[" + tag + "] 读取输出失败: " + e);
            }
            try { process.waitFor(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            onExit.run();
        }, "pump-" + tag);
        t.setDaemon(true);
        t.start();
    }

    private static void kill(Process p) {
        if (p == null) return;
        p.destroy();
        try {
            if (!p.waitFor(4, TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    private String readAsset(String name) throws IOException {
        InputStream in = app.getAssets().open(name);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static String readText(File f) {
        if (!f.isFile()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 8192)];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, "UTF-8").trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void deleteRecursive(File f) {
        boolean isDir;
        try {
            StructStat st = Os.lstat(f.getAbsolutePath());
            isDir = OsConstants.S_ISDIR(st.st_mode);
        } catch (Exception e) {
            // lstat failed (missing file): fall back, but never follow symlinks
            isDir = f.isDirectory() && !isSymlink(f);
        }
        if (isDir) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** True when the path itself (not its target) is a symbolic link. */
    private static boolean isSymlink(File f) {
        try {
            File canon = f.getCanonicalFile();
            return !canon.getAbsolutePath().equals(f.getAbsoluteFile().getPath());
        } catch (Exception e) {
            return false;
        }
    }
}
