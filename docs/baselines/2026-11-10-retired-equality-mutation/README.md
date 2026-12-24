# Q-COR-17 guard-order sensitivity complete

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

One isolated original full clean verify passed (80 tests, no failures/errors); one isolated mutant targeted clean verify exited 1 with IllegalStateException: forbidden equality argument in lookupSkipsRetainedRetiredKeyButComparesLiveCollision. The single diff evaluates equality before the live-distance guard, preserving the final boolean predicate. This specifically demonstrates retired-argument callback sensitivity, not a production defect or a concurrency proof.

Java 21.0.12 and Maven 3.9.16 absolute paths appear in run.ps1 and version logs. HEAD is recorded in head.txt; original snapshot, original JAR hashes, raw logs/XML, test source and mutant diff retained. 33 source/build/index protection hashes unchanged. Original 1500/900 and drain900 histories retained. No main implementation edits, Git writes, performance runs, or earlier baseline changes. 95% LBQ remains unmet.

Execution note: first preparation stopped after the successful original run because the mutation matcher expected CRLF while source uses LF. No mutant Maven invocation occurred then. Corrected the matcher and resumed the already copied mutant; did not rerun original or overwrite its logs. run.ps1 contains corrected replay procedure. verification.json is the final result; results.json records the initial original-only stage.

Next Q-COR-18: current timed offer/poll use TimeUnit.toNanos then awaitNanos. No Long.MAX_VALUE/MIN_VALUE timeout coverage found in current queue tests. First inspect existing zero/negative timeout coverage, then cover only the independent saturation boundary: Long.MAX_VALUE DAYS must remain waiting until a controlled enqueue/dequeue, with bounded test orchestration, FIFO/original identity and no wall-clock timing acceptance. Include negative extreme immediate-state behavior only if absent. This is a correctness boundary test, not a new performance experiment; preserve all existing histories and run verify after test changes. Do not extend Q-COR-17 with adjacent mutations.
