package io.github.mylilingyun.dshopencode;

import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Minimal streaming tar reader (ustar + GNU long name/link + pax path) that
 * preserves modes, symlinks and hard links. Implemented locally so the app has
 * no third-party runtime dependency and works on API 24 (android.system.Os
 * instead of java.nio.file).
 */
public final class TarExtractor {
    public interface Progress {
        void onProgress(long read);
    }

    private final File dest;
    private final Progress progress;

    private TarExtractor(File dest, Progress progress) {
        this.dest = dest;
        this.progress = progress;
    }

    public static void extract(InputStream in, File dest, Progress progress) throws IOException {
        TarExtractor extractor = new TarExtractor(dest, progress);
        extractor.run(new CountingInputStream(new BufferedInputStream(in, 1 << 16), progress));
    }

    private void run(CountingInputStream in) throws IOException {
        byte[] header = new byte[512];
        String pendingName = null;
        String pendingLink = null;
        Map<String, String> pax = null;
        while (true) {
            int n = readFully(in, header, 512);
            if (n == 0) break;
            if (n != 512) throw new IOException("truncated tar header");
            if (isZero(header)) continue; // end-of-archive padding blocks

            String name = string(header, 0, 100);
            String prefix = string(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            long size = number(header, 124, 12);
            int mode = (int) number(header, 100, 8);
            int type = header[156] & 0xFF;
            String linkName = string(header, 157, 100);

            if (type == 'L') {
                pendingName = readText(in, size);
                continue;
            }
            if (type == 'K') {
                pendingLink = readText(in, size);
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
                if (pax.containsKey("linkpath")) linkName = pax.get("linkpath");
                if (pax.containsKey("size")) {
                    try { size = Long.parseLong(pax.get("size")); } catch (NumberFormatException ignored) { }
                }
                pax = null;
            }
            if (pendingName != null) { name = pendingName; pendingName = null; }
            if (pendingLink != null) { linkName = pendingLink; pendingLink = null; }

            String rel = sanitize(name);
            if (rel == null) {
                skipFully(in, size);
                continue;
            }
            File target = new File(dest, rel);
            ensureParent(target);

            if (type == '5') {
                target.mkdirs();
                chmod(target, mode | 0700);
                skipFully(in, size);
            } else if (type == '2') {
                deleteIfExists(target);
                try {
                    Os.symlink(linkName, target.getAbsolutePath());
                } catch (Exception e) {
                    // Fall back to a plain file so the tree stays usable.
                    target.createNewFile();
                }
                skipFully(in, size);
            } else if (type == '1') {
                String relLink = sanitize(linkName);
                deleteIfExists(target);
                File src = relLink == null ? null : new File(dest, relLink);
                boolean linked = false;
                if (src != null && src.exists()) {
                    try {
                        Os.link(src.getAbsolutePath(), target.getAbsolutePath());
                        linked = true;
                    } catch (Exception ignored) { }
                    if (!linked) copyFile(src, target);
                } else {
                    target.createNewFile();
                }
                skipFully(in, size);
            } else if (type == '0' || type == '\0' || type == '7') {
                writeFile(in, target, size);
                chmod(target, mode);
            } else {
                skipFully(in, size);
            }
            skipFully(in, padding(size));
        }
    }

    private void writeFile(InputStream in, File target, long size) throws IOException {
        deleteIfExists(target);
        FileOutputStream out = new FileOutputStream(target);
        try {
            byte[] buf = new byte[1 << 16];
            long left = size;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new EOFException("truncated tar payload");
                out.write(buf, 0, n);
                left -= n;
            }
        } finally {
            out.close();
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        InputStream in = new java.io.FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
            out.close();
        }
    }

    private void ensureParent(File f) {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
    }

    private static void chmod(File f, int mode) {
        int perm = mode & 0777;
        if (perm == 0) perm = 0644;
        try {
            Os.chmod(f.getAbsolutePath(), perm);
        } catch (Exception ignored) { }
    }

    private static void deleteIfExists(File f) {
        if (f.exists() || f.isDirectory()) {
            if (!f.delete() && f.isDirectory()) {
                File[] kids = f.listFiles();
                if (kids != null) for (File k : kids) deleteIfExists(k);
                f.delete();
            }
        }
    }

    private static String sanitize(String name) {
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

    private static Map<String, String> parsePax(String text) {
        Map<String, String> map = new HashMap<>();
        int pos = 0;
        int len = text.length();
        while (pos < len) {
            int sp = text.indexOf(' ', pos);
            if (sp < 0) break;
            int recLen;
            try {
                recLen = Integer.parseInt(text.substring(pos, sp).trim());
            } catch (NumberFormatException e) {
                break;
            }
            if (recLen <= 0 || pos + recLen > len) break;
            String record = text.substring(sp + 1, pos + recLen).trim();
            int eq = record.indexOf('=');
            if (eq > 0) map.put(record.substring(0, eq), record.substring(eq + 1));
            pos += recLen;
        }
        return map;
    }

    private static String readText(InputStream in, long size) throws IOException {
        if (size <= 0 || size > (16 << 20)) {
            skipFully(in, size);
            return "";
        }
        byte[] data = new byte[(int) size];
        if (readFully(in, data, data.length) != data.length) throw new EOFException("truncated tar metadata");
        skipFully(in, padding(size));
        int end = data.length;
        while (end > 0 && data[end - 1] == 0) end--;
        return new String(data, 0, end, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static long padding(long size) {
        long rem = size % 512;
        return rem == 0 ? 0 : 512 - rem;
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        long left = count;
        byte[] buf = new byte[8192];
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new EOFException("truncated tar");
            left -= n;
        }
    }

    private static int readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static boolean isZero(byte[] b) {
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    private static String string(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, java.nio.charset.StandardCharsets.ISO_8859_1);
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

    private static final class CountingInputStream extends InputStream {
        private final InputStream in;
        private final Progress progress;
        private long read;
        private long lastReport;

        CountingInputStream(InputStream in, Progress progress) {
            this.in = in;
            this.progress = progress;
        }

        @Override
        public int read() throws IOException {
            int c = in.read();
            if (c >= 0) count(1);
            return c;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) {
            read += n;
            if (progress != null && read - lastReport >= (4 << 20)) {
                lastReport = read;
                progress.onProgress(read);
            }
        }
    }
}
