# Q-COR-13 rewait mutation sensitivity

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

Run: 2026-11-09T22:32:15.1004175+08:00. Java 21.0.12; Maven 3.9.16; HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11.

Original isolated full clean verify: exit 0, 76 tests, no failures/errors. Two separately isolated mutants each change exactly one while to if in take()/poll(timeout, unit). Each target test exits 1 with one assertion failure at ConsumerProgressTest:74 (second condition wait), via helper line 248. Poll mutant first passes the unchanged take scenario. No compilation failure or test timeout substitutes for the expected assertion.

See run.ps1 for exact commands and plan.txt for fixed budget. Original full source remains in work/consumer-rewait-mutation-20261109/original; source.zip includes source and POMs without build output. Raw Maven logs, XML, mutation diffs, source hashes, JAR hashes and before/after protection records are retained. Main source/test files and Git index are unchanged. Q-COR-01 current 1500/900 original and 900 drain histories retained and executed in original verification.

Limits: two injected fault models only; no production defect, exhaustive concurrency proof or performance acceptance claimed. LBQ 95% target remains unmet. No JMH/Control or environment sampling.
