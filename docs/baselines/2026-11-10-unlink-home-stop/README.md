# H6: reject home-bucket early termination in unlinkIndex

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

New core mechanism result: a live entry at its home bucket does NOT terminate a linear-probing cluster. The following displaced entry can still depend on the hole being repaired. Candidate changes only unlinkIndex with `if (home == scan) break`. This is distinct from H2 reverse reclamation: it changes chain traversal termination rather than retirement ordering.

Real API trace, capacity8: offer A(hash0), B(hash14), C(hash0); poll A; trimRetired; offerOrGet(equal C). Current spread maps these to homes 0,1,0 in the 16-bucket index. Original returns original C and size2; candidate admits another C and size3, exit1 with explicit assertion. Original preserves survivor FIFO identities, exit0. No reflection mutation or synthetic modification of queue state; reflection only reads spread/index for geometry.

Original Transfer key distribution, producer-major static insertion, capacity4096/index8192:

| producers | completed dequeues | deletions reaching home barrier | deletions with necessary moves after barrier |
|---|---:|---:|---:|
| 1 | 64 | 0 | 0 |
| 8 | 512 | 27 | 1 |
| 32 | 2048 | 519 | 67 |

Geometry independently simulates each possible initial deletion hole; it is NOT a runtime frequency estimate. Real-API counterexample establishes the defect independently of that simulation. All geometry runs finish FIFO, but FIFO alone cannot detect invisible live keys. Historical Transfer8/1 82.24% from 2026-11-04-empty-reclaim selects the underperforming case only: current core differs and no current throughput ratio is asserted. Bare LBQ has no dedup index or this deletion repair cost.

## Validation and limitations

Java JAVA_HOME/bin/java.exe, Microsoft21.0.12; Maven MAVEN_HOME/bin/mvn.cmd, 3.9.16. javac directly compiles saved original/candidate plus HomeStopProbe; original exit0, candidate exit1 in 2.8 seconds including compilation. These are correctness/mechanism diagnostics, not timings for performance.

Isolated candidate reactor: mvn -f work/h6-home-stop/verify-candidate/pom.xml -B -ntp -Dmaven.repo.local=work/m2 clean verify: exit0, 85 tests pass. The existing suite misses this exact chain layout; passing it does not override the explicit failing diagnostic. No production implementation or test modification; rejected candidate stays isolated. No performance experiment, Control, Reference, or environment sampling. 95% LBQ gate remains unmet.

Production core and Git index hashes match before/after, git diff --check passes. Existing baselines remain untouched. Raw result logs, class/source/JAR hashes, XML and candidate source archive retained. H5 was concurrently owned by another active chat; no writes made to its paths.

## Decision and next action

Close H6 as unsafe; do not adopt early stop without a different insertion/index invariant (e.g. Robin Hood), which would be a separate design with insertion displacement and slot-backreference costs. No broad redesign is selected. Return to H5's existing nonempty cyclic-trace paired diagnostic in 2026-11-10-single-multiply/README.md; do not repeat H6 or turn it into an adjacent mutation/test series. H5 is not adopted and needs its own mechanism and performance gates.
