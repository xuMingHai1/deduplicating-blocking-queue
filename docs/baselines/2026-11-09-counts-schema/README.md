# Q-MEAS-05: strict diagnostic TSV structure

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

This run reproduced two omissions in the prior checker: additional counts columns were ignored, and an extra oracle row for iteration 99 was silently excluded by the per-iteration filter. See before-extra-column.log and before-extra-row.log. Original baseline bytes were not edited.

New changes: Read-CountRecords in validate-counts-fork.ps1 validates exact column names/order, field counts, three counts rows and one row per oracle file, canonical decimal integer syntax and Int64 range before existing semantic checks. CSV-quoted values remain supported. validate-counts-schema.ps1 exercises the original six rows and eight malformed-output cases; existing inventory regression also passes. Scope is the fixed two-fork fixture, not a general TSV importer or provenance authentication.

Microsoft Java 21.0.12 and Maven 3.9.16, explicit JAVA_HOME JAVA_HOME and Maven MAVEN_HOME/bin/mvn.cmd. Command: mvn -B -ntp '-Dmaven.repo.local=work/m2' verify; exit 0, core 59 + examples 11 = 70 tests, no failures/errors/skips. git diff --check passed. Original 1500/900 histories and drain 900 remain. HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11; index hash unchanged. Related chats idle. No core/build/profiler changes or performance runs. >=95% LBQ remains unmet; measuredOps independent validation and actual nanos remain unavailable.

Parser-integrity work is complete for the identified defects; do not continue adding speculative malformed cases. Next executable core review: compare removeIf/removeAll/retainAll callback exception semantics and existing Collection/BulkSnapshot tests with current source. Identify a concrete state/identity/progress gap before implementing anything; if already covered, close the candidate without duplicate tests. No Control prerequisite.
