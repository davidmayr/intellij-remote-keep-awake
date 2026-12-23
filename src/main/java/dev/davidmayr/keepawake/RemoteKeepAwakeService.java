package dev.davidmayr.keepawake;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.client.ClientAppSession;
import com.intellij.openapi.client.ClientKind;
import com.intellij.openapi.client.ClientSessionsManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service(Service.Level.APP)
public final class RemoteKeepAwakeService implements Disposable {
    private static final Logger LOG = Logger.getInstance(RemoteKeepAwakeService.class);
    private static final long POLL_INTERVAL_SECONDS = 2;
    private static final long STARTUP_VERIFY_MS = 300;
    private static final long FAILURE_BACKOFF_MS = 30_000;

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final Object lock = new Object();
    private ScheduledExecutorService executor;
    private Process inhibitorProcess;
    private OutputStream inhibitorStdin;
    private String activeCommandDescription;
    private long nextRetryAtMs = 0;
    private volatile boolean disposed = false;

    public static RemoteKeepAwakeService getInstance() {
        return ApplicationManager.getApplication().getService(RemoteKeepAwakeService.class);
    }

    public void ensureStarted() {
        if (disposed || !started.compareAndSet(false, true)) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "remote-keep-awake-monitor");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::updateInhibitorState, 0, POLL_INTERVAL_SECONDS, TimeUnit.SECONDS);
        LOG.info("Remote Dev Keep Awake monitor started (poll interval: " + POLL_INTERVAL_SECONDS + "s)");
    }

    private void updateInhibitorState() {
        if (disposed) {
            return;
        }
        try {
            int remoteCount = countActiveRemoteSessions();
            synchronized (lock) {
                if (disposed) {
                    releaseInhibitorLocked("IDE shutting down");
                    return;
                }
                if (remoteCount > 0) {
                    if (isInhibitorAliveLocked()) {
                        return;
                    }
                    if (inhibitorProcess != null) {
                        logUnexpectedExitLocked();
                        cleanupInhibitorLocked();
                    }
                    if (System.currentTimeMillis() >= nextRetryAtMs) {
                        acquireInhibitorLocked(remoteCount);
                    }
                } else {
                    nextRetryAtMs = 0;
                    if (inhibitorProcess != null) {
                        releaseInhibitorLocked("no active remote sessions");
                    }
                }
            }
        } catch (Throwable t) {
            LOG.warn("Error while updating remote sleep inhibitor state", t);
        }
    }

    private static int countActiveRemoteSessions() {
        List<ClientAppSession> sessions = ClientSessionsManager.getAppSessions(ClientKind.REMOTE);
        int count = 0;
        for (ClientAppSession session : sessions) {
            if (!session.isDisposed()) {
                count++;
            }
        }
        return count;
    }

    private boolean isInhibitorAliveLocked() {
        return inhibitorProcess != null && inhibitorProcess.isAlive();
    }

    private void acquireInhibitorLocked(int remoteCount) {
        List<List<String>> candidates = buildInhibitorCandidates();
        if (candidates.isEmpty()) {
            LOG.warn("No supported sleep inhibitor command found for OS: " + System.getProperty("os.name"));
            nextRetryAtMs = System.currentTimeMillis() + FAILURE_BACKOFF_MS;
            return;
        }

        for (List<String> command : candidates) {
            String description = String.join(" ", command);
            Process process = null;
            try {
                ProcessBuilder pb = new ProcessBuilder(command)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.PIPE);
                process = pb.start();
                boolean exitedEarly = process.waitFor(STARTUP_VERIFY_MS, TimeUnit.MILLISECONDS);
                if (!exitedEarly) {
                    this.inhibitorProcess = process;
                    this.inhibitorStdin = process.getOutputStream();
                    this.activeCommandDescription = description;
                    this.nextRetryAtMs = 0;
                    LOG.info("Acquired sleep inhibitor (active remote sessions: " + remoteCount + ", cmd: " + description + ")");
                    return;
                }

                String stderr = readAll(process.getErrorStream()).trim();
                LOG.warn("Sleep inhibitor exited immediately (exit=" + process.exitValue()
                        + ", cmd=" + description
                        + (stderr.isEmpty() ? "" : ", stderr=" + stderr)
                        + ")");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (process != null) {
                    process.destroyForcibly();
                }
                return;
            } catch (IOException e) {
                LOG.warn("Failed to start sleep inhibitor command: " + description, e);
            }
        }

        nextRetryAtMs = System.currentTimeMillis() + FAILURE_BACKOFF_MS;
        LOG.warn("All sleep inhibitor candidates failed; retrying in " + (FAILURE_BACKOFF_MS / 1000) + "s");
    }

    private void logUnexpectedExitLocked() {
        Process process = this.inhibitorProcess;
        if (process == null) {
            return;
        }
        String stderr = readAll(process.getErrorStream()).trim();
        LOG.warn("Sleep inhibitor exited unexpectedly (exit=" + process.exitValue()
                + ", cmd=" + activeCommandDescription
                + (stderr.isEmpty() ? "" : ", stderr=" + stderr)
                + ")");
    }

    private void releaseInhibitorLocked(String reason) {
        if (inhibitorProcess == null) {
            return;
        }
        cleanupInhibitorLocked();
        LOG.info("Released sleep inhibitor (" + reason + ")");
    }

    private void cleanupInhibitorLocked() {
        OutputStream stdin = this.inhibitorStdin;
        Process process = this.inhibitorProcess;
        this.inhibitorStdin = null;
        this.inhibitorProcess = null;
        this.activeCommandDescription = null;

        if (stdin != null) {
            try {
                stdin.close();
            } catch (IOException ignored) {
            }
        }
        if (process != null) {
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroy();
                    if (!process.waitFor(2, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }

    private static String readAll(InputStream stream) {
        if (stream == null) {
            return "";
        }
        try {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static List<List<String>> buildInhibitorCandidates() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("linux")) {
            return List.of(
                    List.of(
                            "systemd-inhibit",
                            "--what=sleep:idle",
                            "--who=IntelliJ Remote Dev",
                            "--why=Active remote development connection",
                            "--mode=block",
                            "cat"
                    ),
                    List.of(
                            "systemd-run",
                            "--user",
                            "--scope",
                            "--quiet",
                            "systemd-inhibit",
                            "--what=sleep:idle",
                            "--who=IntelliJ Remote Dev",
                            "--why=Active remote development connection",
                            "--mode=block",
                            "cat"
                    ),
                    List.of(
                            "systemd-inhibit",
                            "--what=idle",
                            "--who=IntelliJ Remote Dev",
                            "--why=Active remote development connection",
                            "--mode=block",
                            "cat"
                    )
            );
        }
        if (os.contains("mac")) {
            return List.of(
                    List.of("caffeinate", "-i", "-s", "-w", String.valueOf(ProcessHandle.current().pid()))
            );
        }
        return List.of();
    }

    @Override
    public void dispose() {
        disposed = true;
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        synchronized (lock) {
            releaseInhibitorLocked("IDE shutting down");
        }
    }
}
