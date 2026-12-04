package dev.padhelper.fastcts;

import java.util.Arrays;

/** Reused single-finger samples. A handful of timed segments preserves release speed without per-event dispatch. */
final class SwipeTrace {
    private static final int MAX_POINTS = 4096;
    private static final int MAX_SEGMENTS = 4;
    private static final int MIN_SEGMENT_MS = 24;
    private static final int RELEASE_MS = 48;
    private static final int FLING_HISTORY_MS = 96;
    private int[] x = new int[64], y = new int[64], time = new int[64];
    private int size;

    void clear() { size = 0; }
    int size() { return size; }
    int x(int index) { return x[index]; }
    int y(int index) { return y[index]; }
    int time(int index) { return time[index]; }

    boolean add(float rawX, float rawY, long elapsed) {
        if (elapsed < 0 || elapsed > 60_000 || size == MAX_POINTS) return false;
        int index = size;
        if (size != 0 && elapsed <= time[size - 1]) {
            // A batch can have multiple samples with the same millisecond timestamp.
            if (elapsed < time[size - 1] || size == 1) return true;
            index--;
        } else {
            if (size == x.length) {
                x = Arrays.copyOf(x, size * 2);
                y = Arrays.copyOf(y, size * 2);
                time = Arrays.copyOf(time, size * 2);
            }
            size++;
        }
        x[index] = Math.max(0, Math.round(rawX));
        y[index] = Math.max(0, Math.round(rawY));
        time[index] = (int) elapsed;
        return true;
    }

    /** End indices for contiguous segments. Choose a real movement before each boundary so Android can queue it. */
    int[] segmentEnds() {
        int last = size - 1, duration = time[last];
        int releaseStart = duration - Math.min(RELEASE_MS, duration / 2);
        int fastForwardEnd = duration - FLING_HISTORY_MS;
        boolean hasLeadIn = fastForwardEnd >= 2 * MIN_SEGMENT_MS;
        int splitCount = duration < 2 * MIN_SEGMENT_MS ? 0
            : hasLeadIn ? Math.min(MAX_SEGMENTS - 1, fastForwardEnd / RELEASE_MS + 1) : 1;
        int[] ends = new int[MAX_SEGMENTS];
        int count = 0, start = 0, next = 1;
        for (int part = 1; part <= splitCount; part++) {
            int desired = part == splitCount ? releaseStart : fastForwardEnd * part / (splitCount - 1);
            int end = start;
            while (next < last && time[next] <= desired) {
                if (time[next] - time[start] >= MIN_SEGMENT_MS
                        && (x[next] != x[next - 1] || y[next] != y[next - 1])
                        && (x[next] != x[start] || y[next] != y[start])) end = next;
                next++;
            }
            if (end != start) {
                ends[count++] = end;
                start = end;
            }
        }
        ends[count++] = last;
        return Arrays.copyOf(ends, count);
    }

    int playbackDuration(int start, int end) {
        int duration = time[end] - time[start];
        int originalDuration = time[size - 1];
        // Leave the release history at its original speed. Only the preceding drag catches up.
        if (originalDuration >= FLING_HISTORY_MS + 2 * MIN_SEGMENT_MS
                && time[end] <= originalDuration - FLING_HISTORY_MS) {
            return Math.max(12, (duration + 2) / 3);
        }
        return duration;
    }
}
