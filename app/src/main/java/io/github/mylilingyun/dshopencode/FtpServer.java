package io.github.mylilingyun.dshopencode;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Small passive-mode-only FTP server rooted at files/home/ftp. */
public final class FtpServer {
    public interface Hooks {
        void log(String line);
        void changed();
    }

    private final Hooks hooks;
    private final Set<Session> sessions = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket server;
    private volatile Thread acceptThread;
    private volatile ExecutorService pool;
    private volatile boolean running;
    private volatile String error;
    private volatile File root;
    private volatile String user = "dsh";
    private volatile String pass = "";
    private volatile String bind = "127.0.0.1";
    private volatile int port;

    public FtpServer(Hooks hooks) {
        this.hooks = hooks;
    }

    public boolean isRunning() { return running; }
    public String error() { return error; }
    public int port() { return port; }
    public String address() {
        return "ftp://" + user + "@" + displayHost() + ":" + port + "/";
    }

    private String displayHost() {
        if (!"0.0.0.0".equals(bind)) return bind;
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifaces = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                java.net.NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr instanceof java.net.Inet4Address && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "127.0.0.1";
    }

    public synchronized void start(int port, String bind, String user, String pass, File root) throws IOException {
        stop();
        if (!root.exists() && !root.mkdirs()) throw new IOException("无法创建 FTP 根目录");
        this.root = new File(root.getCanonicalPath());
        this.user = user;
        this.pass = pass;
        this.bind = bind;
        this.port = port;
        ServerSocket ss;
        if ("0.0.0.0".equals(bind)) {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(port));
        } else {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName(bind), port));
        }
        server = ss;
        running = true;
        error = null;
        pool = Executors.newFixedThreadPool(4);
        final ServerSocket listen = ss;
        acceptThread = new Thread(() -> {
            while (running) {
                try {
                    Socket s = listen.accept();
                    s.setSoTimeout(300_000);
                    ExecutorService p = pool;
                    if (p == null) {
                        try { s.close(); } catch (IOException ignored) { }
                        continue;
                    }
                    Session session = new Session(s);
                    sessions.add(session);
                    try {
                        p.execute(session);
                    } catch (java.util.concurrent.RejectedExecutionException e) {
                        sessions.remove(session);
                        try { s.close(); } catch (IOException ignored) { }
                    }
                } catch (IOException e) {
                    if (running) {
                        error = String.valueOf(e.getMessage());
                        hooks.log("FTP: accept 失败 " + e);
                        hooks.changed();
                    }
                    break;
                }
            }
        }, "ftp-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        hooks.log("FTP: 监听 " + bind + ":" + port);
        hooks.changed();
    }

    public synchronized void stop() {
        running = false;
        ServerSocket ss = server;
        server = null;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) { }
        }
        for (Session s : sessions) s.close();
        sessions.clear();
        ExecutorService p = pool;
        pool = null;
        if (p != null) {
            p.shutdownNow();
            try { p.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        }
        if (acceptThread != null) {
            try { acceptThread.join(1000); } catch (InterruptedException ignored) { }
            acceptThread = null;
        }
        hooks.changed();
    }

    private final class Session implements Runnable {
        private final Socket control;
        private BufferedReader in;
        private PrintWriter out;
        private volatile boolean closed;
        private String cwd = "/";
        private boolean loggedIn;
        private String pendingUser;
        private ServerSocket passive;
        private File renameFrom;
        private long restartOffset;

        Session(Socket s) {
            control = s;
        }

        @Override
        public void run() {
            try {
                control.setSoTimeout(300_000);
                in = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
                out = new PrintWriter(new java.io.OutputStreamWriter(control.getOutputStream(), StandardCharsets.UTF_8), true);
                reply(220, "DSH + OpenCode FTP ready");
                String line;
                while (!closed && (line = in.readLine()) != null) {
                    if (line.isEmpty()) continue;
                    int sp = line.indexOf(' ');
                    String cmd = (sp < 0 ? line : line.substring(0, sp)).toUpperCase(Locale.US);
                    String arg = sp < 0 ? "" : line.substring(sp + 1);
                    try {
                        if (!handle(cmd, arg)) break;
                    } catch (IOException e) {
                        reply(550, "Path or operation rejected");
                    }
                }
            } catch (IOException ignored) {
            } finally {
                close();
            }
        }

        private boolean handle(String cmd, String arg) throws IOException {
            if (!loggedIn && !(cmd.equals("USER") || cmd.equals("PASS") || cmd.equals("QUIT")
                    || cmd.equals("FEAT") || cmd.equals("SYST") || cmd.equals("NOOP"))) {
                reply(530, "Please login with USER and PASS");
                return true;
            }
            switch (cmd) {
                case "USER":
                    pendingUser = arg;
                    reply(331, "Password required");
                    return true;
                case "PASS":
                    if (pendingUser != null && pendingUser.equals(user) && arg.equals(pass)) {
                        loggedIn = true;
                        reply(230, "Login successful");
                    } else {
                        reply(530, "Login incorrect");
                    }
                    return true;
                case "SYST":
                    reply(215, "UNIX Type: L8");
                    return true;
                case "FEAT":
                    replyLines(211, new String[]{
                            " UTF8", " SIZE", " MDTM", " MLST type*;size*;modify*;",
                            " MLSD", " EPSV", " PASV", " REST STREAM",
                            "End"
                    });
                    return true;
                case "OPTS":
                    reply(200, "UTF8 enabled");
                    return true;
                case "PWD":
                case "XPWD":
                    reply(257, "\"" + cwd + "\" is current directory");
                    return true;
                case "CWD":
                case "XCWD":
                    File d = resolve(arg);
                    if (d.isDirectory()) {
                        cwd = virtualPath(d);
                        reply(250, "Directory changed");
                    } else {
                        reply(550, "Not a directory");
                    }
                    return true;
                case "CDUP":
                case "XCUP":
                    cwd = parent(cwd);
                    reply(250, "Directory changed");
                    return true;
                case "TYPE":
                    reply(200, "Type set to " + (arg == null || arg.isEmpty() ? "I" : arg));
                    return true;
                case "MODE":
                    reply("S".equalsIgnoreCase(arg) ? 200 : 504, "Mode " + arg);
                    return true;
                case "STRU":
                    reply("F".equalsIgnoreCase(arg) ? 200 : 504, "Structure " + arg);
                    return true;
                case "PASV":
                    return enterPassive(false);
                case "EPSV":
                    return enterPassive(true);
                case "PORT":
                case "EPRT":
                    reply(502, "Only passive mode is supported");
                    return true;
                case "LIST":
                case "NLST":
                    return list(arg, cmd.equals("NLST"), false);
                case "MLSD":
                    return list(arg, false, true);
                case "MLST":
                    File st = resolve(arg);
                    if (!st.exists()) {
                        reply(550, "Not found");
                    } else {
                        replyLines(250, new String[]{" " + facts(st) + " " + virtualPath(st), "End"});
                    }
                    return true;
                case "RETR":
                    return download(arg);
                case "STOR":
                    return upload(arg, false);
                case "APPE":
                    return upload(arg, true);
                case "DELE":
                    File del = resolve(arg);
                    reply(del.isFile() && del.delete() ? 250 : 550, "Delete");
                    return true;
                case "MKD":
                case "XMKD":
                    File mk = resolve(arg);
                    reply(mk.mkdirs() ? 257 : 550, "\"" + virtualPath(mk) + "\" created");
                    return true;
                case "RMD":
                case "XRMD":
                    File rm = resolve(arg);
                    reply(rm.isDirectory() && rm.delete() ? 250 : 550, "Remove directory");
                    return true;
                case "RNFR":
                    renameFrom = resolve(arg);
                    reply(renameFrom.exists() ? 350 : 550, "Ready for RNTO");
                    return true;
                case "RNTO":
                    if (renameFrom == null) {
                        reply(503, "RNFR required");
                    } else {
                        File to = resolve(arg);
                        reply(renameFrom.renameTo(to) ? 250 : 550, "Rename");
                        renameFrom = null;
                    }
                    return true;
                case "SIZE":
                    File sz = resolve(arg);
                    reply(sz.isFile() ? 213 : 550, String.valueOf(sz.length()));
                    return true;
                case "MDTM":
                    File md = resolve(arg);
                    if (!md.isFile()) {
                        reply(550, "Not a file");
                    } else {
                        SimpleDateFormat mdf = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
                        mdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                        reply(213, mdf.format(new Date(md.lastModified())));
                    }
                    return true;
                case "REST":
                    try {
                        restartOffset = Long.parseLong(arg.trim());
                        reply(350, "Restarting at " + restartOffset);
                    } catch (NumberFormatException e) {
                        reply(501, "Bad offset");
                    }
                    return true;
                case "ABOR":
                    closePassive();
                    reply(226, "Aborted");
                    return true;
                case "NOOP":
                    reply(200, "OK");
                    return true;
                case "QUIT":
                    reply(221, "Bye");
                    return false;
                default:
                    reply(502, "Command not implemented");
                    return true;
            }
        }

        private boolean enterPassive(boolean extended) throws IOException {
            closePassive();
            ServerSocket ps = new ServerSocket(0, 1, control.getLocalAddress());
            passive = ps;
            int p = ps.getLocalPort();
            if (extended) {
                reply(229, "Entering Extended Passive Mode (|||" + p + "|)");
            } else {
                String ip = control.getLocalAddress().getHostAddress();
                String[] octets = ip.split("\\.");
                if (octets.length != 4) {
                    // Fall back to the wildcard bind address for clients that accept it.
                    octets = new String[]{"127", "0", "0", "1"};
                }
                reply(227, "Entering Passive Mode (" + octets[0] + "," + octets[1] + ","
                        + octets[2] + "," + octets[3] + "," + (p / 256) + "," + (p % 256) + ")");
            }
            return true;
        }

        private Socket acceptData() throws IOException {
            ServerSocket ps = passive;
            if (ps == null) throw new IOException("PASV required");
            ps.setSoTimeout(30_000);
            try {
                Socket s = ps.accept();
                s.setSoTimeout(60_000);
                return s;
            } finally {
                closePassive();
            }
        }

        private void closePassive() {
            ServerSocket ps = passive;
            passive = null;
            if (ps != null) {
                try { ps.close(); } catch (IOException ignored) { }
            }
        }

        private boolean list(String arg, boolean namesOnly, boolean machine) throws IOException {
            String target = arg == null ? "" : arg.trim();
            if (target.startsWith("-")) target = "";
            File dir = resolve(target.isEmpty() ? cwd : target);
            if (!dir.isDirectory()) {
                reply(550, "Not a directory");
                return true;
            }
            File[] children = dir.listFiles();
            List<String> lines = new ArrayList<>();
            if (children != null) {
                java.util.Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                SimpleDateFormat df = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
                df.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                SimpleDateFormat ml = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
                ml.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                for (File f : children) {
                    if (namesOnly) {
                        lines.add(f.getName());
                    } else if (machine) {
                        lines.add(facts(f, ml) + " " + f.getName());
                    } else {
                        String perms = (f.isDirectory() ? "drwxr-xr-x" : "-rw-r--r--");
                        lines.add(perms + " 1 ftp ftp " + f.length() + " " + df.format(new Date(f.lastModified()))
                                + " " + f.getName());
                    }
                }
            }
            Socket data = acceptData();
            reply(150, "Opening data connection");
            try (OutputStream os = data.getOutputStream()) {
                StringBuilder sb = new StringBuilder();
                for (String l : lines) sb.append(l).append("\r\n");
                os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                os.flush();
            } finally {
                try { data.close(); } catch (IOException ignored) { }
            }
            reply(226, "Transfer complete");
            return true;
        }

        private String facts(File f) {
            SimpleDateFormat ml = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
            ml.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return facts(f, ml);
        }

        private String facts(File f, SimpleDateFormat ml) {
            String type = f.isDirectory() ? "dir" : "file";
            return "type=" + type + ";size=" + f.length() + ";modify=" + ml.format(new Date(f.lastModified())) + ";";
        }

        private boolean download(String arg) throws IOException {
            File f = resolve(arg);
            if (!f.isFile()) {
                reply(550, "Not a file");
                return true;
            }
            long offset = restartOffset;
            restartOffset = 0;
            Socket data = acceptData();
            reply(150, "Opening data connection");
            try (RandomAccessFile raf = new RandomAccessFile(f, "r"); OutputStream os = data.getOutputStream()) {
                if (offset > 0) raf.seek(Math.min(offset, raf.length()));
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = raf.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } finally {
                try { data.close(); } catch (IOException ignored) { }
            }
            reply(226, "Transfer complete");
            return true;
        }

        private boolean upload(String arg, boolean append) throws IOException {
            File f = resolve(arg);
            if (f.isDirectory()) {
                reply(550, "Is a directory");
                return true;
            }
            Socket data = acceptData();
            reply(150, "Opening data connection");
            long offset = restartOffset;
            restartOffset = 0;
            try (RandomAccessFile raf = new RandomAccessFile(f, "rw");
                 java.io.InputStream is = data.getInputStream()) {
                if (append) raf.seek(raf.length());
                else if (offset > 0) raf.seek(Math.min(offset, raf.length()));
                else raf.setLength(0);
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = is.read(buf)) > 0) raf.write(buf, 0, n);
            } finally {
                try { data.close(); } catch (IOException ignored) { }
            }
            reply(226, "Transfer complete");
            return true;
        }

        private File resolve(String arg) throws IOException {
            String p = arg == null ? "" : arg.trim();
            if (p.isEmpty()) p = cwd;
            else if (!p.startsWith("/")) p = cwd + "/" + p;
            String rel = p.replaceAll("/+", "/");
            File f = new File(root, rel.substring(1));
            String can = f.getCanonicalPath();
            String rootCan = root.getCanonicalPath();
            if (!can.equals(rootCan) && !can.startsWith(rootCan + File.separator)) {
                throw new IOException("path escapes FTP root");
            }
            return f;
        }

        private String virtualPath(File f) throws IOException {
            String can = f.getCanonicalPath();
            String rootCan = root.getCanonicalPath();
            if (can.equals(rootCan)) return "/";
            return can.substring(rootCan.length()).replace(File.separatorChar, '/');
        }

        private String parent(String path) {
            if (path == null || path.equals("/") || path.isEmpty()) return "/";
            int i = path.lastIndexOf('/');
            return i <= 0 ? "/" : path.substring(0, i);
        }

        private void reply(int code, String text) {
            out.print(code + " " + text + "\r\n");
            out.flush();
        }

        private void replyLines(int code, String[] lines) {
            out.print(code + "-\r\n");
            for (String l : lines) out.print(l + "\r\n");
            out.print(code + " End\r\n");
            out.flush();
        }

        void close() {
            closed = true;
            closePassive();
            try { control.close(); } catch (IOException ignored) { }
            sessions.remove(this);
        }
    }
}
