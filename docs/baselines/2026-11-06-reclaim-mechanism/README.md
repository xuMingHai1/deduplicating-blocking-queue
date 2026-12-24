# H1 实际 Transfer 协议下的回收分支诊断

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮推进：阈值路径确实发生，多生产者配置存在32→64可能改变的调用；不足以证明节省CPU或吞吐收益。H1保持隔离、未采用。

本次新增仅work隔离副本与本归档。DeduplicatingBlockingQueue.prepareIndex添加受putLock保护的计数，diagnosticCounts同锁读取；QueueTransferBenchmark.teardown在消费者全部结束后输出。主工作区实现和原候选不变。当前main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11。

实际协议：容量4096、每生产者64个循环复用key、每批等待全部take、虚拟消费者，零重复。六格各一个fork，1秒warmup+1秒measurement；计数覆盖整个trial（包括warmup），不能与单独measurement完成量直接相除。17.658秒内完整退出，exit0，未超时、未请求进程终止。预登记180秒预算；没有重复实验或参数扫描。
| producers | workers | prepare calls | threshold calls | eligible 32-63 | eligible % | threshold items/call |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 1 | 6933760 | 2030 | 2030 | 0.0293 | 32.24 |
| 1 | 8 | 6240512 | 2424 | 2424 | 0.0388 | 32.31 |
| 8 | 1 | 9855424 | 113284 | 106986 | 1.0856 | 36.77 |
| 8 | 8 | 8553984 | 126914 | 111356 | 1.3018 | 43.46 |
| 32 | 1 | 9027648 | 101352 | 92096 | 1.0202 | 38.91 |
| 32 | 8 | 8178752 | 116780 | 103663 | 1.2675 | 42.55 |

六格环复用独占触发均为0。单生产者eligible占比低于0.1%，多生产者超过1%；未满足预登记的“所有格均低于0.1%则停止H1”条件。这里只保留机制机会，不批准候选采用或新Reference。阈值路径需要修复探测链，32-63区间具备推迟批量回收的可能；但推迟后未来路径、探测开销和退休引用保留均会改变，不能按eligible次数直接计算候选节省次数。

限制：插桩改变对象布局、临界区成本和调度；短单fork没有代表性置信区间。输出的吞吐仅为诊断副产物，不与LBQ/原版/候选比较。计数只覆盖prepareIndex调用，afterDequeue也调用reclaim，因此emptyItems+thresholdItems不是总出队量或总回收量。本轮没有稳定性结论、性能接受或95%LBQ收益。未进行受控性能测量，不把进程存在当竞争负载证明。

验证：显式Microsoft Java21.0.12、Maven3.9.16（版本原文随附），隔离副本执行mvn -B -ntp -Dmaven.repo.local=<workspace>/work/m2 -f <isolated>/pom.xml clean verify成功，47核心+11示例共58项JUnit通过，15.034秒；保留历史模型和进展测试。插桩JAR SHA256 DDC523725CDD085305D0624E98FA9D6EE449999B635E26BCADB59C03CED341F0。逐文件保护核对通过，主源码、既有归档和index未变，git diff --check通过。无Git写操作、远端操作。开始时java/mvn不在PATH，改用已验证显式路径；两次辅助脚本路径猜测失败后用rg定位，未影响实际构建与诊断。

下一项：H1已有机制机会，停止重复插桩/边界测试。先以有界CPU/内存及进程CPU增量观察确认新的运行条件，预登记一次同JAR Control并全程采样；稳定性通过后才考虑无插桩候选完整Reference。仍不稳定时保留候选，不反复重跑或扫描阈值。采用前明确延迟退休引用清理的权衡；计数填充/FIFO桶链/JIT拆分仍停止。
