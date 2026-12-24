# Q-MEAS-03 companion: count metadata does not supply elapsed time

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

This independent audit avoids the active exporter implementation (chat 01a1bfb8-35ee-7273-bc7d-2357e3149ce0). No production/test/build change or performance run. Q-COR-01 already completed; existing drain denominator documentation was checked and is not claimed as new coverage.

New boundary verified against local JMH 1.37 bytecode:
- IterationResultMetaData stores only allOps and measuredOps longs, with no duration field.
- BenchmarkTaskResult likewise exposes counts and Result objects, not raw per-thread nanos.
- RawResults.getTime() uses positive realTime, otherwise stopTime-startTime. The captured drain throughput stub accumulates only drain/blackhole time in realTime, excluding fill/validate. Its measuredOps is incremented after validation and normalized by OperationsPerInvocation=256 / batchSize=1.
- ThroughputResult constructs a floating-point rate from count/nanos and retains statistics. Thread aggregation SUMs rates; iteration aggregation AVGs them. The raw nanoseconds are not retained by this result class.

Consequences for exporter acceptance: measuredOps is already normalized element work, not batch calls. Do not multiply by 256 again. Metadata counts can close the count-export gap but cannot independently close exact elapsed-nanosecond provenance. Do not call profiler callback wall time the JMH timed duration. Do not label totalCount/aggregateScore as actual wall time or total worker time. A single-thread ratio is at best a floating-point reconstruction, not the original integer nanos. No proposed exporter defect is asserted before reviewing its implementation.

Counterexample (synthetic arithmetic, not benchmark measurements): two threads with 256 items each and durations 1s/1s produce total 512 items and summed rate 512/s. Durations 2/3s and 2s yield the SAME total 512 and SAME summed rate 384+128=512/s, but maximum duration 2s and sum duration 8/3s. Counts and summed rate do not identify wall/worker duration. counterexample.json records the calculation and assertions.

Validation: javap exit 0; explicit Microsoft Java 21.0.12. Shell PATH has neither java nor mvn, so no implicit runtime used. No Maven execution needed for this bytecode/document-only audit. Initial optional bindings.json read failed because actual name is source-bindings.json; no evidence was overwritten. Current generated harness is an observation of workspace output, not historical JAR provenance.

Next: review the active Q-MEAS-03 exporter fields against this boundary and its known-count validation; retain unavailable nanos as unavailable. No new Control, budget increase, or blocked waiting is required. H1/H2 remain unadopted; 95% LBQ acceptance unmet.
