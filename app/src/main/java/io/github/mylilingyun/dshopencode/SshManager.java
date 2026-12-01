package io.github.mylilingyun.dshopencode;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Owns the proot sshd process, its config and lifecycle. */
final class SshManager {
    enum Phase {IDLE, STARTING, RUNNING, ERROR}

    interface Hooks {
        void log(String line);
        void changed();
    }

    static final String MODE_OFF = "off";
    static final String MODE_AUTO = "auto";
    static final String MODE_MANUAL = "manual";

    static final class Settings {
        int port = 2222;
        String bind = "127.0.0.1";
        String forwardMode = MODE_OFF;
        String forwardPolicy = "no";
        boolean x11;
        String permitOpen = "";
    }

    private static final Pattern LISTEN = Pattern.compile("Server listening on .* port (\\d+)");

    private final File prootDir;
    private final File rootfs;
    private final File home;
    private final File tmp;
    private final File l2s;
    private final Hooks hooks;

    private volatile Phase phase = Phase.IDLE;
    private volatile String error;
    private volatile int listeningPort;
    private Process proc;
    private final AtomicBoolean stopping = new AtomicBoolean();

    SshManager(File prootDir, File rootfs, File home, File tmp, File l2s, Hooks hooks) {
        this.prootDir = prootDir;
        this.rootfs = rootfs;
        this.home = home;
        this.tmp = tmp;
        this.l2s = l2s;
        this.hooks = hooks;
    }

    Phase phase() { return phase; }
    String error() { return error; }
    int listeningPort() { return listeningPort; }

    void start(Settings s) {
        synchronized (this) {
            if (proc != null) return;
            phase = Phase.STARTING;
            error = null;
            listeningPort = 0;
            stopping.set(false);
        }
        hooks.changed();
        hooks.log("SSH: 启动中");
        try {
            ensureHostKey();
            writeConfig(s);
            String shell = "mkdir -p /run/sshd && chmod 0755 /run/sshd && exec /usr/sbin/sshd -D -e -f /root/.ssh/dshoc_sshd_config";
            Process p = ProotRunner.start(prootDir, rootfs, home, tmp, l2s,
                    "/bin/bash", "-lc", shell);
            synchronized (this) {
                proc = p;
            }
            pump(p);
        } catch (Exception e) {
            error = String.valueOf(e.getMessage());
            hooks.log("SSH: 启动失败 " + e);
            phase = Phase.ERROR;
            synchronized (this) { proc = null; }
            hooks.changed();
        }
    }

    void stop() {
        Process p;
        stopping.set(true);
        synchronized (this) {
            p = proc;
            proc = null;
            phase = Phase.IDLE;
            listeningPort = 0;
        }
        if (p != null) {
            p.destroy();
            try {
                if (!p.waitFor(4, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
        hooks.log("SSH: 已停止");
        hooks.changed();
    }

    void restart(Settings s) {
        stop();
        start(s);
    }

    private void pump(final Process p) {
        Thread t = new Thread(() -> {
            try {
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                String line;
                while ((line = r.readLine()) != null) {
                    hooks.log("[ssh] " + line);
                    Matcher m = LISTEN.matcher(line);
                    if (m.find()) {
                        try {
                            listeningPort = Integer.parseInt(m.group(1));
                        } catch (NumberFormatException ignored) { }
                        phase = Phase.RUNNING;
                        hooks.changed();
                    }
                }
            } catch (IOException ignored) { }
            try { p.waitFor(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            synchronized (this) {
                if (proc != p) return;
                proc = null;
            }
            if (stopping.get()) {
                phase = Phase.IDLE;
            } else {
                phase = Phase.ERROR;
                error = "sshd 已退出，请查看日志";
                hooks.log("SSH: sshd 退出");
            }
            hooks.changed();
        }, "ssh-pump");
        t.setDaemon(true);
        t.start();
    }

    private void ensureHostKey() throws Exception {
        SshKeys.ensure(home);
        File key = new File(home, ".ssh/ssh_host_ed25519_key");
        if (key.isFile()) return;
        hooks.log("SSH: 生成 host key");
        Process p = ProotRunner.start(prootDir, rootfs, home, tmp, l2s,
                "/usr/bin/ssh-keygen", "-q", "-t", "ed25519", "-N", "",
                "-f", "/root/.ssh/ssh_host_ed25519_key");
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IOException("ssh-keygen 超时");
        }
        if (p.exitValue() != 0) throw new IOException("ssh-keygen 失败: " + p.exitValue());
        try {
            android.system.Os.chmod(key.getAbsolutePath(), 0600);
        } catch (Exception ignored) { }
    }

    private void writeConfig(Settings s) throws IOException {
        SshKeys.ensure(home);
        boolean auto = MODE_AUTO.equals(s.forwardMode);
        boolean manual = MODE_MANUAL.equals(s.forwardMode);
        String forwarding = "no";
        StringBuilder permit = new StringBuilder();
        if (auto) {
            // Fixed targets, independent of whether DSH/opencode are running.
            permit.append("127.0.0.1:").append(ProotRunner.DSH_PORT).append(' ');
            permit.append("127.0.0.1:").append(ProotRunner.OPENCODE_PORT);
            forwarding = "local";
        } else if (manual) {
            forwarding = s.forwardPolicy;
            String[] lines = s.permitOpen == null ? new String[0] : s.permitOpen.split("\\r?\\n");
            for (String line : lines) {
                String t = line.trim();
                if (!t.isEmpty()) permit.append(t).append(' ');
            }
        }
        StringBuilder c = new StringBuilder();
        c.append("Port ").append(s.port).append('\n');
        c.append("ListenAddress ").append(s.bind).append('\n');
        c.append("HostKey /root/.ssh/ssh_host_ed25519_key\n");
        c.append("PidFile /root/.ssh/sshd.pid\n");
        c.append("AuthorizedKeysFile /root/.ssh/authorized_keys\n");
        c.append("PermitRootLogin prohibit-password\n");
        c.append("PubkeyAuthentication yes\n");
        c.append("PasswordAuthentication no\n");
        c.append("KbdInteractiveAuthentication no\n");
        c.append("UsePAM no\n");
        c.append("AllowTcpForwarding ").append(forwarding).append('\n');
        if (permit.length() > 0) c.append("PermitOpen ").append(permit.toString().trim()).append('\n');
        c.append("X11Forwarding ").append(manual && s.x11 ? "yes" : "no").append('\n');
        c.append("AllowAgentForwarding no\n");
        c.append("GatewayPorts no\n");
        c.append("PrintMotd no\n");
        c.append("Subsystem sftp /usr/lib/openssh/sftp-server\n");
        File cfg = new File(home, ".ssh/dshoc_sshd_config");
        try (FileOutputStream out = new FileOutputStream(cfg)) {
            out.write(c.toString().getBytes(StandardCharsets.UTF_8));
        }
        try {
            android.system.Os.chmod(cfg.getAbsolutePath(), 0600);
        } catch (Exception ignored) { }
    }
}
