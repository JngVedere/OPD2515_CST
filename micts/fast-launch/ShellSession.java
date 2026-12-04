package dev.padhelper.fastcts;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** One explicitly started command. Retained on rotation; it never holds an Activity or persists command output. */
final class ShellSession {
    static final int MAX_COMMAND = 32768, MAX_OUTPUT = 131072;
    private final StringBuilder output = new StringBuilder();
    private Process process;
    private int group;
    private boolean running, stopping, truncated;
    private String status = "", draft = "";
    private Runnable listener;

    record State(String output, String status, boolean running, boolean stopping, boolean truncated) {}
    synchronized State state() { return new State(output.toString(), status, running, stopping, truncated); }
    synchronized String draft() { return draft; }
    synchronized void draft(String value) { draft = value; }
    synchronized void listen(Runnable value) { listener = value; }

    private void changed() {
        Runnable notify;
        synchronized (this) { notify = listener; }
        if (notify != null) notify.run();
    }

    boolean start(String command) {
        synchronized (this) {
            if (running || command.trim().isEmpty() || command.length() > MAX_COMMAND || command.indexOf('\0') >= 0)
                return false;
            output.setLength(0); truncated = false; stopping = false; running = true;
            status = "실행 중"; group = 0; process = null;
        }
        changed();
        Thread worker = new Thread(() -> execute(command), "PadShell");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    private void execute(String command) {
        Process active = null;
        try {
            active = ShizukuSetup.startShell(command);
            active.getOutputStream().close(); // This screen runs scripts, not an interactive stdin/PTY session.
            // The private first line is the process-group ID, printed before any user script can run.
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(active.getInputStream(), StandardCharsets.UTF_8))) {
                String pid = reader.readLine();
                int id;
                try { id = Integer.parseInt(pid == null ? "" : pid); }
                catch (NumberFormatException invalid) { throw new java.io.IOException("Shell 실행 정보를 받지 못했습니다."); }
                if (id <= 1) throw new java.io.IOException("Shell 실행 정보를 받지 못했습니다.");
                boolean stop;
                // Publish the process and group together. A stop before this point is handled here.
                synchronized (this) {
                    process = active;
                    group = id;
                    stop = stopping;
                }
                if (stop) ShizukuSetup.stopShell(active, id);
                else {
                    char[] buffer = new char[2048];
                    for (int count; (count = reader.read(buffer)) != -1; ) {
                        boolean update;
                        synchronized (this) {
                            int keep = Math.min(count, MAX_OUTPUT - output.length());
                            update = keep > 0 || (!truncated && keep < count);
                            if (keep > 0) output.append(buffer, 0, keep);
                            if (keep < count) truncated = true;
                        }
                        if (update) changed(); // Drain excess without blocking the process or scheduling pointless redraws.
                    }
                }
            }
            int exit = active.waitFor();
            synchronized (this) { status = stopping ? "중지했습니다." : "종료 코드: " + exit; }
        } catch (Exception | LinkageError failure) {
            synchronized (this) {
                if (!stopping) status = "실행 실패: " + failure.getClass().getSimpleName();
                else if (active != null && group == 0) status = "명령 중지를 확인하지 못했습니다.";
                else status = "중지했습니다.";
                if (!stopping && failure.getMessage() != null && output.length() < MAX_OUTPUT)
                    output.append(failure.getMessage(), 0, Math.min(failure.getMessage().length(), MAX_OUTPUT - output.length()));
            }
        } finally {
            if (active != null) try { active.destroy(); } catch (RuntimeException | LinkageError unavailable) { }
            synchronized (this) { running = false; process = null; group = 0; }
            changed();
        }
    }

    void stop() {
        Process active;
        int id;
        synchronized (this) {
            if (!running || stopping) return;
            stopping = true; status = "중지 중…";
            active = process; id = group;
        }
        changed();
        if (active != null) {
            Thread stopper = new Thread(() -> ShizukuSetup.stopShell(active, id), "PadShellStop");
            stopper.setDaemon(true); stopper.start();
        }
    }
}
