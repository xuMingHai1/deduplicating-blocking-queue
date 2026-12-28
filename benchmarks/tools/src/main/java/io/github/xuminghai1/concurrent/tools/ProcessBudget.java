package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** One monotonic deadline shared by the Java version probe and every fork. */
final class ProcessBudget {
    private final long start = System.nanoTime();
    private final long deadline;
    private final Map<String, String> environment;

    ProcessBudget(int seconds, Map<String, String> environment) {
        deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        this.environment = environment;
    }

    long elapsed() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start); }
    boolean expired() { return System.nanoTime() - deadline >= 0; }

    // A blocked inherited pipe must not hold the caller past its deadline.
    private static FutureTask<Long> drain(InputStream input, OutputStream output) {
        var task = new FutureTask<Long>(() -> {
            try (input; output) { return input.transferTo(output); }
        });
        Thread.ofPlatform().daemon().start(task);
        return task;
    }

    private static void terminate(Process process, Set<ProcessHandle> children) {
        process.descendants().forEach(children::add);
        children.forEach(ProcessHandle::destroyForcibly);
        if (process.isAlive()) process.destroyForcibly();
    }

    JsonObject run(ProcessBuilder builder, Path stdout, Path stderr) throws InterruptedException {
        var info = obj("ProcessId", null, "ExitCode", null, "TimedOut", false,
                "StopReason", "budget-exhausted-before-start", "OutputComplete", false,
                "CleanupSucceeded", true, "ProcessTreeTerminationRequested", false);
        if (expired()) {
            info.addProperty("TimedOut", true);
            return info;
        }
        builder.environment().putAll(environment);
        long began = elapsed();
        Process process = null;
        Set<ProcessHandle> children = new HashSet<>();
        try (var out = Files.newOutputStream(stdout, StandardOpenOption.CREATE_NEW);
             var err = Files.newOutputStream(stderr, StandardOpenOption.CREATE_NEW)) {
            process = builder.start();
            info.addProperty("ProcessId", process.pid());
            var first = drain(process.getInputStream(), out);
            var second = drain(process.getErrorStream(), err);
            process.getOutputStream().close();
            while (process.isAlive() && !expired()) {
                process.descendants().forEach(children::add);
                // Avoid repeated process-table scans during measured iterations.
                long remaining = deadline - System.nanoTime();
                if (remaining > 0) process.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
            }
            boolean timedOut = process.isAlive();
            if (!timedOut) {
                while ((!first.isDone() || !second.isDone()) && !expired()) Thread.sleep(10);
            }
            boolean unfinished = !first.isDone() || !second.isDone()
                    || children.stream().anyMatch(ProcessHandle::isAlive);
            if (timedOut || unfinished) {
                info.addProperty("ProcessTreeTerminationRequested", true);
                terminate(process, children);
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (System.nanoTime() - until < 0 && (process.isAlive() || !first.isDone()
                        || !second.isDone() || children.stream().anyMatch(ProcessHandle::isAlive))) {
                    Thread.sleep(10);
                }
            }
            boolean complete = first.state() == java.util.concurrent.Future.State.SUCCESS
                    && second.state() == java.util.concurrent.Future.State.SUCCESS;
            boolean cleaned = !process.isAlive() && children.stream().noneMatch(ProcessHandle::isAlive);
            if (!process.isAlive()) info.addProperty("ExitCode", process.exitValue());
            info.addProperty("TimedOut", timedOut || unfinished);
            info.addProperty("OutputComplete", complete && (timedOut || !unfinished));
            info.addProperty("CleanupSucceeded", cleaned && complete && (timedOut || !unfinished));
            info.addProperty("StopReason", timedOut ? "timeout" : unfinished ? "output-timeout"
                    : !complete ? "output-error" : "exited");
        } catch (IOException e) {
            info.addProperty("StopReason", process == null ? "process-start-error" : "output-error");
            info.addProperty("Error", e.toString());
            if (process != null) info.addProperty("CleanupSucceeded", false);
        } finally {
            if (process != null && (process.isAlive() || children.stream().anyMatch(ProcessHandle::isAlive))) {
                terminate(process, children);
            }
            info.addProperty("ElapsedMilliseconds", elapsed() - began);
            info.addProperty("BudgetElapsedMilliseconds", elapsed());
        }
        return info;
    }

    static boolean successful(JsonObject info) {
        return "exited".equals(text(info, "StopReason")) && integer(info, "ExitCode") == 0
                && info.get("OutputComplete").getAsBoolean() && info.get("CleanupSucceeded").getAsBoolean();
    }
}
