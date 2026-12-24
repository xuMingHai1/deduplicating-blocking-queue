# Q-MEAS-08 actual transfer timeout diagnostic

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

TransferTimeout.run invokes current producers1 -> private transfer. One normal DEDUP batch completes all 64 items. A malformed diagnostic-only Item kills the real consumer with NPE before transfer in each DEDUP/LBQ fault case. transfer waits its unchanged 10 seconds and throws AssertionError("transfer timed out") with the identical captured cause. teardown also rejects with the identical cause. Fault queues retain 64 unconsumed items and a latch count of 64; no completed transfers are claimed. Owned consumers have exited. All three cases pass (fault elapsed: 10007/10007 ms); total below 40 seconds. No production bug found.

Only new standalone diagnostic/evidence added; production source and tests unchanged. Fixture reflects into private fields to inject malformed data; normal ProducerState cannot produce that malformed item. This is not a JMH fork, throughput run, performance acceptance, or proof of every failure schedule. 95% LBQ remains unmet.

Runtime: JAVA_HOME/bin/{java,javac}.exe (Microsoft 21.0.12+8-LTS). Maven: MAVEN_HOME/bin/mvn.cmd (3.9.16). Process-only JAVA_HOME. Current queue and benchmark sources compiled into classes with benchmarks/target/benchmarks.jar on classpath; run classes first. Exact Java invocation: java -cp "docs/baselines/2026-11-10-transfer-timeout/classes;benchmarks/target/benchmarks.jar" TransferTimeout.

mvn -B -ntp -Dmaven.repo.local=work/m2 verify: exit0, 79 tests, no failures/errors. Full output in verify.log. Sources and index match before manifests; diff --check passes. Original 1500/900 and drain900 histories retained. HEAD and JAR hash included; isolated source copies bind the executed implementation.

Next Q-MEAS-09: inspect existing JMH failure-fork evidence and launcher exit/result handling. If absent, use an isolated benchmark fixture whose invocation throws, one fork/one short iteration and <=30-second budget, through the actual launcher; require explicit rejection of the failed run even if JMH emits partial/empty JSON. No production benchmark fault injection, Control, or acceptance matrix change. First determine supported launcher options and existing equivalent coverage; do not repeat teardown/transfer diagnostics.
