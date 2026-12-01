package io.github.mylilingyun.dshopencode;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Builds and starts one proot process for the bundled Linux rootfs. */
public final class ProotRunner {
    /** Fixed loopback ports; SSH auto-forwarding always permits exactly these. */
    public static final int DSH_PORT = 3080;
    public static final int OPENCODE_PORT = 4096;

    public static Process start(File prootDir, File rootfs, File home, File tmp, File l2s,
                                String... guestCommand) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(new File(prootDir, "bin/proot").getAbsolutePath());
        cmd.add("--kill-on-exit");
        cmd.add("--link2symlink");
        cmd.add("-0");
        cmd.add("-r");
        cmd.add(rootfs.getAbsolutePath());
        bind(cmd, "/dev");
        bind(cmd, "/dev/pts");
        bind(cmd, "/dev/shm");
        bind(cmd, "/proc");
        bind(cmd, "/sys");
        bind(cmd, "/system");
        bind(cmd, "/vendor");
        cmd.add("-b");
        cmd.add(home.getAbsolutePath() + ":/root");
        cmd.add("-b");
        cmd.add(tmp.getAbsolutePath() + ":/tmp");
        // link2symlink work dir must be visible at the same absolute path inside
        cmd.add("-b");
        cmd.add(l2s.getAbsolutePath() + ":" + l2s.getAbsolutePath());
        cmd.add("-w");
        cmd.add("/root/workspace");
        cmd.add("/usr/bin/env");
        cmd.add("-i");
        env(cmd, "HOME", "/root");
        env(cmd, "TERM", "xterm-256color");
        env(cmd, "LANG", "C.UTF-8");
        env(cmd, "LC_ALL", "C.UTF-8");
        env(cmd, "TZ", "Asia/Shanghai");
        env(cmd, "PATH", "/opt/node/bin:/opt/pnpm/bin:/opt/opencode/bin:"
                + "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        env(cmd, "LD_LIBRARY_PATH", "/usr/lib/aarch64-linux-gnu:/lib/aarch64-linux-gnu");
        env(cmd, "SSL_CERT_FILE", "/etc/ssl/certs/ca-certificates.crt");
        env(cmd, "CURL_CA_BUNDLE", "/etc/ssl/certs/ca-certificates.crt");
        env(cmd, "GIT_SSL_CAINFO", "/etc/ssl/certs/ca-certificates.crt");
        env(cmd, "DSH_PERMISSION_MODE", "danger-full-access");
        env(cmd, "NODE_NO_WARNINGS", "1");
        for (String arg : guestCommand) cmd.add(arg);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Map<String, String> e = pb.environment();
        e.put("LD_LIBRARY_PATH", new File(prootDir, "lib").getAbsolutePath());
        e.put("PROOT_LOADER", new File(prootDir, "loader").getAbsolutePath());
        e.put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        e.put("PROOT_L2S_DIR", l2s.getAbsolutePath());
        return pb.start();
    }

    private static void bind(List<String> cmd, String path) {
        File f = new File(path);
        if (!f.exists()) return;
        cmd.add("-b");
        cmd.add(path);
    }

    private static void env(List<String> cmd, String key, String value) {
        cmd.add(key + "=" + value);
    }

    /** Guest command that runs the bundled DSH web server. */
    public static String[] dshWeb() {
        return new String[]{
                "/opt/node/bin/node",
                "/opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js",
                "web", "--no-open", "--host", "127.0.0.1", "--port", String.valueOf(DSH_PORT)
        };
    }

    /** Guest command that runs the opencode shared service in the foreground. */
    public static String[] opencodeServe() {
        return new String[]{
                "/opt/opencode/bin/opencode", "serve", "--service",
                "--hostname", "127.0.0.1", "--port", String.valueOf(OPENCODE_PORT)
        };
    }

    public static String[] opencodePair() {
        return new String[]{"/opt/opencode/bin/opencode", "pair"};
    }
}
