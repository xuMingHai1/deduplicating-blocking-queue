# Q-MEAS-10: residual teardown rejection

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Actual QueueState.teardown rejects three residual items with `unconsumed benchmark elements` for both DEDUP and LBQ, with failure=null. Normal controls each complete 64 items and teardown accepts. All owned consumers exit. Residual identities and FIFO order remain exact; latch stays at 3. Four cases, 256ms, exit 0.

Fault injection sets stopping=true and joins owned consumers before inserting residuals. It is deliberately outside the normal producer protocol: it tests the independent defensive branch, not a demonstrated reachable production bug. Existing consumer-failure fixtures took the earlier failure branch and did not cover this check.

Source audit: transfer creates a fresh 64-count latch, publishes it with each item, then waits for zero before returning. Each consumer counts down only after take; per-producer batches cannot overlap or reuse items before completion. Normal completed invocations therefore imply completed dequeue acknowledgments under the queue contract. Teardown is a residual guard, not an independent lifetime counter. This diagnostic does not validate measuredOps or elapsed-time denominators, nor prove arbitrary corrupt counts impossible.

Validation: explicit Microsoft Java 21.0.12 / Maven 3.9.16; `mvn -B -ntp -Dmaven.repo.local=work/m2 clean verify` exit 0, 82 tests with no failures/errors/skips. javac and java commands use benchmarks/target/benchmarks.jar and the fixture output folder on classpath. Source/index protection: all 30 prior hashes unchanged. Original 1500/900 histories and 900 drain histories retained. No core, benchmark, build, index or old baseline modifications; no performance experiment. LBQ 95% target remains unmet.

Q-MEAS-10 closed; do not add neighboring fault injections without new evidence. Next executable item Q-MEAS-11: resume the known measuredOps validation limitation. Read existing IterationCountsForkFixture and generated JMH loop plus its prior evidence; determine a concrete independent oracle for the timed count boundary (allOps already validated). First deliver an explicit boundary/observability analysis; only if an oracle is feasible register one bounded diagnostic, without Control or changing the reference matrix. Do not present allOps equality as measuredOps validation.
