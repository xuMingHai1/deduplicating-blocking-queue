# Q-MEAS-03 measuredOps boundary decision

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

2026-11-09. HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11. Source/bytecode audit, no performance run.

## Observed contract

The copied JMH 1.37 generated harness, batch_Throughput, resets the thread-local oracle before the warmup wait loop. It invokes the same batch method during warmup waiting, the timed stub, and warmdown waiting. The teardown oracle therefore observes all three regions. It cannot recover the middle region from its final total.

batch_thrpt_jmhStub starts a local long operations at zero, records startTime, executes a do/while batch-and-increment loop, records stopTime and assigns operations to RawResults.measuredOps. The caller adds measuredOps to allOps, multiplies both by opsPerInvocation, divides by batchSize and casts each to long for BenchmarkTaskResult. This supports the existing normalized metadata interpretation; no second multiplication belongs in the exporter.

InternalProfiler only receives before/after iteration callbacks, not a per-worker timed-stub entry/exit callback. Control.startMeasurement/stopMeasurement are volatile flags, set outside the stub, not a per-invocation provenance record. Reading flags in batch adds hot-path work and does not establish a general exact boundary oracle: in multithread execution one worker can set start while another still executes warmup waiting. A thread may also complete its stub and set stop while another remains in its own stub. An allOps teardown counter plus those flags is not an exact per-worker timed count.

A custom generated-stub wrapper could snapshot the fixture's private count on both sides of the timed loop, but would change the generated harness being measured. That is a possible separate instrumented diagnostic, not validation of an unchanged benchmark artifact. No claim of universal impossibility is made. Under the current unchanged-harness scope, close Q-MEAS-03 at exporting exact JMH long metadata, with measuredOps independently unverified at runtime. Do not repeat the allOps experiment or keep this item open indefinitely.

## Precision qualification discovered this run

RawResults.allOps and measuredOps are double, despite the stub's local long counter and the metadata's eventual long values. The executable PowerShell numeric counterexample records 9007199254740993 becoming 9007199254740992 after double/long conversion. Thus the previous synthetic >2^53 exporter fixture proves faithful serialization of supplied long metadata only; it does not prove arbitrary end-to-end JMH operation-count precision. Not every integer above 2^53 is inexact (multiples of 64 have a wider exact range); the issue is loss of general integer exactness, not evidence that prior fork counts were wrong. Existing fork counts matched their independent allOps oracle. This does not establish an observed production miscount.

## Verification and disposition

Java 21.0.12 and Maven 3.9.16 explicit paths verified; javap exit 0, counterexample assertion passed. Index hash matches the restoration snapshot. No production source, tests, build configuration or hot loop changed, so no Maven verify rerun was warranted. Historical baselines remain untouched. No Control, environment sampling, Git writes or process termination. 95% LBQ target remains unmet.

Next actionable unit Q-MEAS-04: review the exporter and fork validator's association of TSV files to benchmark parameters/fork identities. Specifically determine whether a mixed-output directory or an extra profiler file could pass while counts are associated with the wrong invocation. Use existing small fixture outputs and copied mutations; only change validation if a real acceptance gap is reproduced. No JMH rerun needed for this audit.
