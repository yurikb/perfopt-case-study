# PerfOpt Case Study

Before/after performance optimization demonstrating systematic profiling and tuning.

## Problem → Solution → Results

```
BEFORE                          AFTER
─────────────────────────────   ─────────────────────────────
2h 03min execution      →       4min 47s (96% faster)
14,231 DB queries       →       3 queries (99.98% reduction)
2.1GB peak heap         →       340MB (84% reduction)
890ms GC pause          →       45ms (95% reduction)
12 concurrent users     →       50+ users (316% more)
```

## Techniques Demonstrated

- **Java Flight Recorder (JFR)** profiling
- **N+1 query elimination** via JOIN FETCH
- **Composite index** design
- **HikariCP connection pool** tuning
- **Streaming serialization** (NDJSON)
- **G1 GC tuning** for throughput + low latency

## Run

```bash
cd perfopt-case-study
javac -d out src/main/java/com/perfopt/*.java
java -cp out com.perfopt.ReportGeneratorBenchmark
```

## Structure

```
perfopt-case-study/
├── docs/case-study.md          — Full write-up with code before/after
├── src/main/java/com/perfopt/  — Benchmark showing N+1 vs optimized
└── benchmarks/                 — JFR recording configs
```
