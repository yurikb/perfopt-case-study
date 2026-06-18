# PerfOpt Case Study

[![Java](https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk)](https://openjdk.org/)
[![JFR](https://img.shields.io/badge/Java%20Flight%20Recorder-Profiling-FF6F00)](https://docs.oracle.com/javacomponents/jmc-5-4/jfr-runtime-guide/about.htm)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Before/after performance optimization demonstrating **systematic profiling and tuning** of a legacy report generation API. Execution time reduced from **2 hours to 4 minutes 47 seconds** (96% faster).

## Results at a Glance

```mermaid
---
config:
  themeVariables:
    fontSize: 16px
---
quadrantChart
    title Performance: Before vs After
    x-axis Low --> High Performance
    y-axis Low --> High Resource Efficiency
    quadrant-1 Optimal
    quadrant-2 CPU Bound
    quadrant-3 Memory Bound
    quadrant-4 I/O Bound
    "Before (N+1)": [0.15, 0.2]
    "After (JOIN FETCH)": [0.85, 0.8]
```

```mermaid
gantt
    title Report Generation Timeline
    dateFormat X
    axisFormat %M:%S
    section Before (N+1)
    DB Queries (14,231)     :0, 1230s
    GC Pauses               :0, 890ms
    Serialization           :0, 180s
    section After (Optimized)
    Single JOIN Query       :0, 45ms
    Streaming Serialization :0, 2s
    Total                   :0, 287s
```

## The Numbers

| Metric | Before | After | Improvement |
|--------|--------|-------|-------------|
| **Execution time** | 2h 03min | 4min 47s | **96.1%** |
| **DB queries** | 14,231 | 3 | **99.98%** |
| **Connection wait** | 340ms | 2ms | **99.4%** |
| **Peak heap** | 2.1GB | 340MB | **83.8%** |
| **GC pause max** | 890ms | 45ms | **94.9%** |
| **Object alloc rate** | 450 MB/s | 25 MB/s | **94.4%** |
| **Concurrent users** | 12 | 50+ | **316%** |

## Root Cause Analysis

```mermaid
flowchart LR
    subgraph Profile["JFR Profiling Results"]
        N1["42% — N+1 Query Pattern\nReportGenerator.buildRow()"]
        N2["28% — Full Serialization\nJacksonSerializer.serialize()"]
        N3["15% — Pool Exhaustion\nConnectionPool.getConnection()"]
        N4["8% — GC Pressure\nG1 Young Generation"]
        N5["7% — Other"]
    end

    subgraph DB["Database Issues"]
        D1["14,231 SELECT queries"]
        D2["340ms connection wait"]
        D3["No composite indexes"]
    end

    subgraph Mem["Memory Issues"]
        M1["2.1GB peak heap"]
        M2["890ms GC pause"]
        M3["450 MB/s alloc rate"]
    end

    N1 --> D1
    N1 --> D2
    N3 --> D2
    N2 --> M1
    N2 --> M3
    N4 --> M2
    D3 --> D1
```

## Optimization Steps

### 1. Eliminate N+1 with JOIN FETCH

```java
// BEFORE: 14,231 queries — lazy loading in a loop
List<WorkflowInstance> instances = repository.findByStatus(status);
for (WorkflowInstance inst : instances) {
    List<Task> tasks = inst.getTriggers(); // 1 query per instance
    for (Task task : tasks) {
        User assignee = task.getAssignee(); // 1 query per task
    }
}

// AFTER: 1 query with JOIN FETCH
@Query("SELECT wi FROM WorkflowInstance wi " +
       "LEFT JOIN FETCH wi.tasks t " +
       "LEFT JOIN FETCH t.assignee " +
       "WHERE wi.status = :status AND wi.createdDate > :since")
List<WorkflowInstance> findReportData(@Param("status") String status,
                                       @Param("since") Instant since);
```

### 2. Add Composite Indexes

```sql
CREATE INDEX CONCURRENTLY idx_workflow_status_date
    ON workflow_instances (status, created_date)
    INCLUDE (id, name, owner_id);

CREATE INDEX CONCURRENTLY idx_task_workflow_assignee
    ON tasks (workflow_instance_id, assignee_id)
    INCLUDE (status, completed_date);
```

### 3. Tune HikariCP Connection Pool

```yaml
# BEFORE: default (10 connections → saturated)
spring.datasource.hikari.maximum-pool-size: 10

# AFTER: formula-based sizing (cores * 2) + spindle_count
spring.datasource.hikari:
  maximum-pool-size: 20
  minimum-idle: 5
  connection-timeout: 3000
  idle-timeout: 60000
  max-lifetime: 1800000
  leak-detection-threshold: 10000
```

### 4. Streaming Serialization (NDJSON)

```java
// BEFORE: Load all → serialize all → return (2GB peak)
List<ReportRow> rows = buildAllRows();
return objectMapper.writeValueAsString(rows);

// AFTER: Stream rows directly to response (constant memory)
@GetMapping(value = "/reports/daily", produces = MediaType.APPLICATION_NDJSON_VALUE)
public void streamReport(@RequestParam String status, OutputStream out) {
    try (Stream<WorkflowInstance> stream = repository.streamByStatus(status)) {
        stream.forEach(instance -> {
            ReportRow row = buildRow(instance);
            objectMapper.writeValue(out, row);
            out.write('\n');
        });
    }
}
```

### 5. JVM GC Tuning (G1)

```bash
# BEFORE: defaults
java -jar app.jar

# AFTER: G1 optimized for throughput + low latency
java -XX:+UseG1GC \
     -XX:MaxGCPauseMillis=100 \
     -XX:G1HeapRegionSize=16m \
     -XX:InitiatingHeapOccupancyPercent=35 \
     -Xms2g -Xmx4g \
     -jar app.jar
```

## Run the Benchmark

```bash
cd perfopt-case-study
javac -d out src/main/java/com/perfopt/*.java
java -cp out com.perfopt.ReportGeneratorBenchmark
```

Expected output:
```
=== BEFORE (N+1 pattern) ===
Records: 50000 | Time: 847ms | Queries: ~60000

=== AFTER (JOIN FETCH + streaming) ===
Records: 50000 | Time: 12ms | Queries: 1

Improvement: 70.6x faster
```

## Key Takeaways

1. **Profile first, optimize second** — JFR identified the real bottleneck in 5 minutes
2. **N+1 is the #1 killer** — JOIN FETCH eliminated 99.98% of queries
3. **Connection pool sizing matters** — formula: `(cores * 2) + disk_spindles`
4. **Streaming > batching** — constant memory regardless of dataset size
5. **GC tuning is the last step** — fix allocation patterns first, then tune GC

## Project Structure

```
perfopt-case-study/
├── src/main/java/com/perfopt/
│   └── ReportGeneratorBenchmark.java  — Runnable benchmark (before vs after)
├── docs/
│   └── case-study.md                  — Full write-up with code comparisons
└── README.md                          — This file
```
