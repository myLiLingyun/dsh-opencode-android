package io.github.mylilingyun.dshopencode;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.json.JSONObject;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Reads the runtime archive and validates version compatibility. */
public final class RuntimeImporter {
    private static final String TAG = "DSHOC";

    /** Manifest schema understood by this App build. */
    public static final int SCHEMA = 4;

    public interface Progress {
        void onProgress(int percent);
    }

    private RuntimeImporter() { }

    /**
     * Locate and read manifest.json inside a .tar.gz runtime archive.
     *
     * The archive may start with PAX extended headers, GNU long-name/long-link
     * entries or a global PAX header, so we cannot assume the first 512-byte
     * block is manifest.json. Scan the tar entry stream instead (same rules as
     * {@link TarExtractor}) until the root manifest.json is found.
     */
    public static JSONObject readManifest(Context context, Uri uri) throws Exception {
        InputStream raw = context.getContentResolver().openInputStream(uri);
        if (raw == null) throw new IOException("无法打开运行时文件");
        try (InputStream in = new GZIPInputStream(new java.io.BufferedInputStream(raw))) {
            byte[] header = new byte[512];
            String pendingName = null;
            Map<String, String> pax = null;
            while (true) {
                if (!readFully(in, header)) throw new IOException("运行时归档缺少 manifest.json");
                if (isZero(header)) break; // end-of-archive padding blocks

                String name = string(header, 0, 100);
                String prefix = string(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                long size = number(header, 124, 12);
                int type = header[156] & 0xFF;

                if (type == 'L') {
                    pendingName = readText(in, size);
                    continue;
                }
                if (type == 'K') {
                    readText(in, size);
                    continue;
                }
                if (type == 'x' || type == 'X') {
                    pax = parsePax(readText(in, size));
                    continue;
                }
                if (type == 'g') {
                    skipFully(in, size);
                    continue;
                }
                if (pax != null) {
                    if (pax.containsKey("path")) name = pax.get("path");
                    if (pax.containsKey("size")) {
                        try {
                            size = Long.parseLong(pax.get("size"));
                        } catch (NumberFormatException ignored) { }
                    }
                    pax = null;
                }
                if (pendingName != null) {
                    name = pendingName;
                    pendingName = null;
                }

                String rel = normalize(name);
                if ("manifest.json".equals(rel)) {
                    if (size <= 0 || size > (1 << 20)) throw new IOException("manifest 大小异常");
                    byte[] data = new byte[(int) size];
                    if (!readFully(in, data)) throw new EOFException("manifest 不完整");
                    return new JSONObject(new String(data, StandardCharsets.UTF_8));
                }
                skipFully(in, size + padding(size));
            }
            throw new IOException("运行时归档缺少 manifest.json");
        }
    }

    /** Extract the archive (manifest.json + rootfs/…) into dest. */
    public static void extract(Context context, Uri uri, File dest, long rootfsBytes,
                               Progress progress) throws Exception {
        InputStream raw = context.getContentResolver().openInputStream(uri);
        if (raw == null) throw new IOException("无法打开运行时文件");
        InputStream in = new GZIPInputStream(new java.io.BufferedInputStream(raw, 1 << 16));
        try {
            TarExtractor.extract(in, dest, read -> {
                if (rootfsBytes > 0 && progress != null) {
                    int pct = (int) Math.min(99, read * 100 / rootfsBytes);
                    progress.onProgress(pct);
                }
            });
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
        File manifest = new File(dest, "manifest.json");
        if (!manifest.isFile()) throw new IOException("解压后缺少 manifest.json");
        if (!new File(dest, "rootfs/opt/node/bin/node").isFile()) {
            throw new IOException("运行时内容不完整");
        }
    }

    /**
     * Runtime major must equal the app major, and the runtime minor must not be
     * larger than the app minor. Patch versions are ignored: App 1.3.x accepts
     * runtimes 1.0.0, 1.3.0, 1.3.5 (but never 0.3.0 or 1.4.0).
     */
    public static boolean compatible(String runtimeVersion, String appVersion) {
        int[] r = parse(runtimeVersion);
        int[] a = parse(appVersion);
        if (r == null || a == null) return false;
        return r[0] == a[0] && r[1] <= a[1];
    }

    /**
     * True when candidate is a strictly newer runtime than installed, comparing
     * major/minor/patch. Used when replacing an already installed runtime.
     */
    public static boolean isNewer(String candidate, String installed) {
        int[] c = parse(candidate);
        int[] i = parse(installed);
        if (c == null || i == null) return false;
        for (int k = 0; k < 3; k++) {
            if (c[k] != i[k]) return c[k] > i[k];
        }
        return false;
    }

    /** "a.b" for a version, used in user-facing compatibility text. */
    public static String majorMinor(String version) {
        int[] v = parse(version);
        return v == null ? version : (v[0] + "." + v[1]);
    }

    public static int[] parse(String version) {
        if (version == null) return null;
        String v = version.trim();
        int cut = v.indexOf('-');
        if (cut > 0) v = v.substring(0, cut);
        String[] parts = v.split("\\.");
        if (parts.length < 2) return null;
        int[] out = new int[3];
        try {
            for (int i = 0; i < 3; i++) {
                out[i] = i < parts.length ? Integer.parseInt(parts[i]) : 0;
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String displayVersion(String version) {
        int[] v = parse(version);
        return v == null ? version : (v[0] + "." + v[1] + "." + v[2]);
    }

    private static boolean isZero(byte[] block) {
        for (byte b : block) {
            if (b != 0) return false;
        }
        return true;
    }

    private static long padding(long size) {
        long rem = size % 512;
        return rem == 0 ? 0 : 512 - rem;
    }

    private static String readText(InputStream in, long size) throws IOException {
        if (size < 0 || size > (1 << 20)) throw new IOException("tar 元数据异常");
        byte[] data = new byte[(int) size];
        if (!readFully(in, data)) throw new EOFException("tar 元数据不完整");
        skipFully(in, padding(size));
        String s = new String(data, StandardCharsets.UTF_8);
        int nul = s.indexOf('\0');
        return nul >= 0 ? s.substring(0, nul) : s;
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        if (count <= 0) return;
        byte[] buf = new byte[8192];
        long left = count;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new EOFException("tar 数据不完整");
            left -= n;
        }
    }

    private static Map<String, String> parsePax(String text) {
        Map<String, String> out = new HashMap<>();
        int i = 0;
        while (i < text.length()) {
            int sp = text.indexOf(' ', i);
            if (sp < 0) break;
            int len;
            try {
                len = Integer.parseInt(text.substring(i, sp));
            } catch (NumberFormatException e) {
                break;
            }
            if (len <= 0 || i + len > text.length()) break;
            String record = text.substring(sp + 1, i + len);
            int eq = record.indexOf('=');
            if (eq > 0) out.put(record.substring(0, eq), record.substring(eq + 1));
            i += len;
        }
        return out;
    }

    /** Strip leading "./" and reject paths escaping the target directory. */
    private static String normalize(String name) {
        if (name == null) return null;
        String n = name.replace('\\', '/');
        while (n.startsWith("./")) n = n.substring(2);
        if (n.isEmpty() || n.equals(".")) return null;
        if (n.startsWith("/")) return null;
        String[] parts = n.split("/");
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) return null;
            if (out.length() > 0) out.append('/');
            out.append(p);
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static boolean readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

    private static String string(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.ISO_8859_1);
    }

    private static long number(byte[] b, int off, int len) {
        long result = 0;
        int end = off + len;
        int i = off;
        while (i < end && (b[i] == ' ' || b[i] == 0)) i++;
        for (; i < end; i++) {
            byte c = b[i];
            if (c < '0' || c > '7') break;
            result = (result << 3) + (c - '0');
        }
        return result;
    }
}
