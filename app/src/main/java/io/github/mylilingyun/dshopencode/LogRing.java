package io.github.mylilingyun.dshopencode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Small thread-safe ring buffer for runtime log lines. */
public final class LogRing {
    private final int capacity;
    private final ArrayDeque<String> lines = new ArrayDeque<>();

    public LogRing(int capacity) {
        this.capacity = capacity;
    }

    public synchronized void add(String line) {
        String clean = line == null ? "" : line.replace('\r', ' ');
        if (clean.length() > 4000) clean = clean.substring(0, 4000);
        lines.addLast(clean);
        while (lines.size() > capacity) lines.removeFirst();
    }

    public synchronized List<String> snapshot() {
        return new ArrayList<>(lines);
    }

    public synchronized void clear() {
        lines.clear();
    }

    public synchronized String text() {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        return sb.toString();
    }
}
