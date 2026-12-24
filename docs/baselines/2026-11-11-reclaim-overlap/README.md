# H7：固定非空回收轨迹没有批内重复扫描

本次新增核心机制结论：当前 `reclaim` / `unlinkIndex` 的 4096 个非空回收批次，共扫描 14,336 个已占用桶；同批重复桶访问、重复条目访问均为 **0**，退役项访问为 **0**，活跃项访问为 **14,336**。低于事前登记的 10% 机会门槛，关闭该轨迹上的批量合并扫描假设，不实施复杂的簇批量修复。

容量4096、8192桶、Transfer 8命名空间×64键，填512后固定poll32/offer32共4096批，完成131072项。逐项检查FIFO原身份、键复用成功、批末size/peek及最终空队列。桶集合与槽集合在每次reclaim重置；退役分类依据该次snapshot序号及当前reclaim游标。计数14,336与前轮原版相符，但本轮新增证据是访问重叠和活跃/退役构成，不是重复比较H5或H2。

这是确定性单线程机制诊断，不能代表并发批次分布、其他键分布或吞吐；没有证明一般批量算法无收益。生产算法及源码均未修改，空队列O(k)清理保留。没有运行Control/Reference，95% LBQ目标仍未完成。

## 验证与原始证据

- HEAD：`3b0e6d80e72de3fece3544536f474e31760bf698`，启动时暂存/未暂存均为空，无其他活跃同仓库写入会话。
- 原始证据仅在忽略目录 `work/h7-overlap-20261111/`：前置plan、run.ps1、OverlapProbe.java、原版和插桩源码、逐批counts.csv、summary.json、编译/运行/verify日志、隔离工程/JAR、manifest.csv及保护哈希。
- Java 21.0.12、Maven 3.9.16。`JAVA_HOME` 仅对运行进程有效。
- 实际插桩副本执行 `mvn -B -ntp -f work/h7-overlap-20261111/verify-project/pom.xml '-Dmaven.repo.local=<仓库根目录>/work/m2' clean verify`，退出码 0。既有 85 项测试均通过。
- 诊断编译与运行exit0。首次调用以Select-Object限制显示导致脚本末尾保护检查未执行，随后单独完成保护哈希比较，没有重跑诊断。源码/index哈希前后一致；git diff --check通过。计数使用javac产物，Maven JAR未用于性能测量。

## 下一步可执行项 H8：空快照入队的冗余查找

`offer` / `offerOrGet` / `insertWaiting` 在 `prepareIndex(snapshot)` 后无条件调用 `find`。snapshot占用为0且持有putLock时，reclaim已清空索引，理论上可直接使用hash的home桶；消费者不能制造新条目。下一轮先核对历史是否已研究此分支，再形成隔离候选：只省掉空快照的find，保留key/hash回调、close检查、工厂验证和非空逻辑，不改清理/通知语义。功能验证须包括退役非空索引被清空、工厂不同身份、环复用及既有并发历史；记录实际可省探测的比例，不将分支减少直接称为吞吐收益。若已有证据关闭则选择另一具体核心成本，不转入外围审计。
