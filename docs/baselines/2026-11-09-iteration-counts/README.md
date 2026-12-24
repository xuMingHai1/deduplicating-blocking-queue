# Q-MEAS-03: exact metadata exporter, first verifiable stage

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

2026-11-09. HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11. Diagnostic implementation only; no performance experiment or Control was run.

IterationCountsProfiler is opt-in via JMH `-prof io.github.xuminghai1.concurrent.benchmarks.IterationCountsProfiler:<existing absolute output directory>`. It writes unique PID/UUID TSV files, retaining exact decimal long values rather than double secondary results. Rows identify callback order, WARMUP/MEASUREMENT, Base64 UTF-8 BenchmarkParams.id (includes mode and parameters), threads and opsPerInvocation. The output directory must exist; I/O failures fail the run. Default benchmark runs do not enable it. No queue or hot-loop changes.

Verified local JMH 1.37 bytecode: BenchmarkHandler sums BenchmarkTaskResult allOps/measuredOps across worker threads before calling afterIteration. Generated throughput harness multiplies both by opsPerInvocation and divides by batchSize. Thus do not multiply exported values by 64 or thread count again. allOps includes synchronization warmup/warmdown work around the timed portion of each iteration; WARMUP rows are separate warmup iterations. Metadata exposes no actual per-thread elapsed nanos, so exporter makes no timing claim. SingleShot generated harness has different batch accounting: exporter deliberately rejects all modes other than Throughput, batchSize != 1, and versions other than 1.37. Counts are normalized operations, not independent duplicate/timeout counters. Failed iterations are not evidence of completed work.

Validation: Microsoft Java 21.0.12, Maven 3.9.16 at MAVEN_HOME/bin/mvn.cmd. With JAVA_HOME=JAVA_HOME, `mvn -B -ntp '-Dmaven.repo.local=work/m2' verify` exit 0, 70 tests, no failures/errors/skips. First invocation failed before compilation because unquoted PowerShell -D argument was split; original log preserved. No source correction was needed for Maven.

Deterministic fixture uses supplied metadata, not measured benchmark work: 3 threads x 7 batches x 64 = 1344, allOps 1728; values above 2^53 remain exact; inconsistent/null metadata and unsupported protocols are rejected. File readback checks separate warmup/measurement rows. Initial fixture expected benchmark ID without mode and failed; corrected expectation includes Throughput, matching JMH id(). Original and corrected logs preserved.

Reproduce fixture from repository root after verify:
```powershell
& JAVA_HOME/bin/javac.exe -Xlint:all -Werror -proc:none -cp benchmarks/target/benchmarks.jar -d work/iteration-counts-20261109/classes benchmarks/tests/IterationCountsFixture.java
& JAVA_HOME/bin/java.exe -cp 'work/iteration-counts-20261109/classes;benchmarks/target/benchmarks.jar' io.github.xuminghai1.concurrent.benchmarks.IterationCountsFixture work/iteration-counts-20261109
```
Check each exit code separately. Fixture is an explicit standalone check, not included in Maven's 70 tests.

Remaining Q-MEAS-03 stage: register a bounded diagnostic harness with independently known per-thread completed invocation counts; execute real fork callbacks for warmup/measurement and verify thread aggregation, file isolation and counts. Use a separate fixture, no shared counters in production benchmark loops. Freeze source/JAR/JVM and retain raw artifacts. This has not run yet; current synthetic checks do not establish actual fork lifecycle behavior. No acceptance protocol integration until that passes. H1/H2 remain unadopted; >=95% LBQ target remains unmet.
