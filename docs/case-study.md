# PerfOpt Case Study — Before/After Performance Optimization

## Problem
Legacy report generation API in a BPM workflow product was taking **2 hours** to process daily reports.
This was a critical business process blocking 200+ users every morning.

## Root Cause Analysis

### Profiling Results (Java Flight Recorder)

```
Hot Methods (CPU samples):
  42%  — ReportGenerator.buildRow()          [N+1 query pattern]
  28%  — JacksonSerializer.serialize()       [No streaming, full object graph]
  15%  — ConnectionPool.getConnection()      [Pool exhaustion, default size 10]
   8%  — GC (G1 Young Generation)            [Excessive object allocation]
   7%  — Other

Database:
  - 14,231 individual SELECT queries per report generation
  - Average query time: 12ms
  - Connection wait time: 340ms (pool saturated)
  - No indexes on filtered columns (status, created_date)

Memory:
  - Peak heap: 2.1GB (max 4GB)
  - GC pause max: 890ms
  - Object allocation rate: 450 MB/s
```

### Issues Identified

1. **N+1 Query Pattern**: For each of ~10,000 records, a separate query fetched related data
2. **Connection Pool Too Small**: HikariCP default (10) saturated under concurrent load
3. **Missing Indexes**: `WHERE status = ? AND created_date > ?` doing full table scans
4. **Full Object Serialization**: Loading entire entity graph into memory before streaming
5. **No Pagination**: Loading all records at once

## Optimization Steps

### Step 1: Eliminate N+1 with JOIN FETCH
```java
// BEFORE: 14,231 queries
List<WorkflowInstance> instances = repository.findByStatus(status);
for (WorkflowInstance inst : instances) {
    // Triggers lazy load — 1 query per instance
    List<Task> tasks = inst.getTasks();
    for (Task task : tasks) {
        User assignee = task.getAssignee(); // Another query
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

### Step 2: Add Composite Indexes
```sql
CREATE INDEX CONCURRENTLY idx_workflow_status_date 
    ON workflow_instances (status, created_date) 
    INCLUDE (id, name, owner_id);

CREATE INDEX CONCURRENTLY idx_task_workflow_assignee 
    ON tasks (workflow_instance_id, assignee_id) 
    INCLUDE (status, completed_date);
```

### Step 3: Tune Connection Pool
```yaml
# BEFORE
spring.datasource.hikari.maximum-pool-size: 10

# AFTER — based on: connections = ((core_count * 2) + spindle_count)
# 4 cores, 1 SSD → optimal = 10, but for burst: 20
spring.datasource.hikari:
  maximum-pool-size: 20
  minimum-idle: 5
  connection-timeout: 3000
  idle-timeout: 60000
  max-lifetime: 1800000
  leak-detection-threshold: 10000
```

### Step 4: Streaming Serialization
```java
// BEFORE: Load all → serialize all → return
List<ReportRow> rows = buildAllRows();
return objectMapper.writeValueAsString(rows); // 2GB peak

// AFTER: Stream rows directly to response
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

### Step 5: JVM GC Tuning
```bash
# BEFORE (defaults)
java -jar app.jar

# AFTER — G1 optimized for throughput + low latency
java -XX:+UseG1GC \
     -XX:MaxGCPauseMillis=100 \
     -XX:G1HeapRegionSize=16m \
     -XX:InitiatingHeapOccupancyPercent=35 \
     -Xms2g -Xmx4g \
     -jar app.jar
```

## Results

| Metric | Before | After | Improvement |
|--------|--------|-------|-------------|
| **Total execution time** | 2h 03min | 4min 47s | **96.1%** |
| **DB queries** | 14,231 | 3 | **99.98%** |
| **Avg query time** | 12ms | 45ms | (expected — JOIN) |
| **Connection wait** | 340ms | 2ms | **99.4%** |
| **Peak heap** | 2.1GB | 340MB | **83.8%** |
| **GC pause max** | 890ms | 45ms | **94.9%** |
| **Object alloc rate** | 450 MB/s | 25 MB/s | **94.4%** |
| **Concurrent users** | 12 (pool limit) | 50+ | **316%** |

## Key Takeaways

1. **Profile first, optimize second** — JFR identified the real bottleneck in 5 minutes
2. **N+1 is the #1 killer** — JOIN FETCH eliminated 99.98% of queries
3. **Connection pool sizing matters** — formula: `(cores * 2) + disk_spindles`
4. **Streaming > batching** — constant memory regardless of dataset size
5. **GC tuning is the last step** — fix allocation patterns first, then tune GC
