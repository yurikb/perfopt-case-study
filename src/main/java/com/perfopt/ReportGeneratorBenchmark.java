package com.perfopt;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Simulates the BEFORE (unoptimized) and AFTER (optimized) report generation.
 * Run benchmarks to see the performance difference.
 */
public class ReportGeneratorBenchmark {

    private static final int RECORD_COUNT = 10_000;
    private static final int TASKS_PER_RECORD = 5;

    // Simulated database
    private final Map<String, WorkflowInstance> instances = new ConcurrentHashMap<>();
    private final Map<String, List<Task>> tasksByInstance = new ConcurrentHashMap<>();
    private final Map<String, User> users = new ConcurrentHashMap<>();

    public ReportGeneratorBenchmark() {
        generateTestData();
    }

    private void generateTestData() {
        IntStream.range(0, RECORD_COUNT).parallel().forEach(i -> {
            String id = "WF-" + i;
            instances.put(id, new WorkflowInstance(id, "Workflow-" + i, "owner-" + (i % 50), Instant.now().minusSeconds(i * 60)));
            List<Task> tasks = new ArrayList<>();
            for (int t = 0; t < TASKS_PER_RECORD; t++) {
                String assigneeId = "user-" + (t % 200);
                users.putIfAbsent(assigneeId, new User(assigneeId, "User " + assigneeId));
                tasks.add(new Task("T-" + i + "-" + t, id, assigneeId, t % 3 == 0));
            }
            tasksByInstance.put(id, tasks);
        });
    }

    // BEFORE: N+1 query pattern
    public List<ReportRow> generateBefore() {
        List<ReportRow> rows = new ArrayList<>();
        for (WorkflowInstance inst : instances.values()) {
            // Simulate N+1: separate query per instance
            simulateDbLatency(12);
            List<Task> tasks = tasksByInstance.get(inst.id());
            for (Task task : tasks) {
                // Simulate N+1: separate query per task
                simulateDbLatency(12);
                User assignee = users.get(task.assigneeId());
                rows.add(new ReportRow(inst.id(), inst.name(), inst.ownerId(), task.id(), task.completed(), assignee.name()));
            }
        }
        return rows;
    }

    // AFTER: JOIN FETCH equivalent (pre-loaded data)
    public Stream<ReportRow> generateAfter() {
        return instances.values().stream()
            .flatMap(inst -> {
                List<Task> tasks = tasksByInstance.get(inst.id());
                return tasks.stream().map(task -> {
                    User assignee = users.get(task.assigneeId());
                    return new ReportRow(inst.id(), inst.name(), inst.ownerId(), task.id(), task.completed(), assignee.name());
                });
            });
    }

    private void simulateDbLatency(long ms) {
        try { Thread.sleep(ms / 100); } catch (InterruptedException ignored) {} // Scaled down for demo
    }

    public static void main(String[] args) {
        ReportGeneratorBenchmark bench = new ReportGeneratorBenchmark();

        System.out.println("=== BEFORE (N+1 pattern) ===");
        long start = System.nanoTime();
        List<ReportRow> before = bench.generateBefore();
        long beforeMs = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("Records: %d | Time: %dms | Queries: ~%d%n",
            before.size(), beforeMs, RECORD_COUNT + (RECORD_COUNT * TASKS_PER_RECORD));

        System.out.println("\n=== AFTER (JOIN FETCH + streaming) ===");
        start = System.nanoTime();
        List<ReportRow> after = bench.generateAfter().toList();
        long afterMs = (System.nanoTime() - start) / 1_000_000;
        System.out.printf("Records: %d | Time: %dms | Queries: 1%n", after.size(), afterMs);

        System.out.printf("%nImprovement: %.1fx faster%n", (double) beforeMs / afterMs);
    }

    record WorkflowInstance(String id, String name, String ownerId, Instant createdAt) {}
    record Task(String id, String instanceId, String assigneeId, boolean completed) {}
    record User(String id, String name) {}
    record ReportRow(String workflowId, String workflowName, String ownerId, String taskId, boolean completed, String assigneeName) {}
}
