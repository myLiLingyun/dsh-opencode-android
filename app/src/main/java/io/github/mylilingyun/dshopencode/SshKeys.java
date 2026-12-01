package io.github.mylilingyun.dshopencode;

import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** authorized_keys persistence shared by the UI and the SSH manager. */
public final class SshKeys {
    private static final Pattern KEY = Pattern.compile(
            "^(ssh-rsa|ssh-ed25519|ssh-dss|ecdsa-sha2-nistp256|ecdsa-sha2-nistp384|"
                    + "ecdsa-sha2-nistp521|sk-ssh-ed25519@openssh\\.com|"
                    + "sk-ecdsa-sha2-nistp256@openssh\\.com)\\s+[A-Za-z0-9+/=]+(\\s+.*)?$");

    private SshKeys() { }

    public static File dir(File home) {
        return new File(home, ".ssh");
    }

    public static File file(File home) {
        return new File(dir(home), "authorized_keys");
    }

    public static List<String> read(File home) {
        List<String> lines = new ArrayList<>();
        File f = file(home);
        if (!f.isFile()) return lines;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 1 << 20)];
            int n = in.read(buf);
            if (n <= 0) return lines;
            for (String line : new String(buf, 0, n, StandardCharsets.UTF_8).split("\n")) {
                String t = line.trim();
                if (!t.isEmpty()) lines.add(t);
            }
        } catch (IOException ignored) { }
        return lines;
    }

    public static boolean valid(String line) {
        return line != null && KEY.matcher(line.trim()).matches();
    }

    public static void add(File home, String line) throws IOException {
        String key = line == null ? "" : line.trim().replace("\r", "");
        if (!valid(key)) throw new IOException("invalid key");
        List<String> lines = read(home);
        if (lines.contains(key)) throw new IOException("duplicate");
        lines.add(key);
        write(home, lines);
    }

    public static void remove(File home, int index) throws IOException {
        List<String> lines = read(home);
        if (index < 0 || index >= lines.size()) return;
        lines.remove(index);
        write(home, lines);
    }

    private static void write(File home, List<String> lines) throws IOException {
        File dir = dir(home);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create .ssh");
        try {
            Os.chmod(dir.getAbsolutePath(), 0700);
        } catch (Exception ignored) { }
        File f = file(home);
        File tmp = new File(dir, "authorized_keys.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            StringBuilder sb = new StringBuilder();
            for (String line : lines) sb.append(line).append('\n');
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (f.exists() && !f.delete()) throw new IOException("cannot replace authorized_keys");
        if (!tmp.renameTo(f)) throw new IOException("cannot rename authorized_keys");
        try {
            Os.chmod(f.getAbsolutePath(), 0600);
        } catch (Exception ignored) { }
    }

    public static void ensure(File home) {
        try {
            File dir = dir(home);
            dir.mkdirs();
            Os.chmod(dir.getAbsolutePath(), 0700);
            File f = file(home);
            if (!f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.createNewFile();
            }
            Os.chmod(f.getAbsolutePath(), 0600);
        } catch (Exception ignored) { }
    }

    /** Short display form: type + comment, key body elided. */
    public static String display(String line) {
        String[] parts = line.trim().split("\\s+", 3);
        String type = parts.length > 0 ? parts[0] : "key";
        String comment = parts.length > 2 ? parts[2] : "";
        String body = parts.length > 1 ? parts[1] : "";
        if (body.length() > 18) body = body.substring(0, 10) + "…" + body.substring(body.length() - 6);
        return type + " " + body + (comment.isEmpty() ? "" : "\n" + comment);
    }
}
