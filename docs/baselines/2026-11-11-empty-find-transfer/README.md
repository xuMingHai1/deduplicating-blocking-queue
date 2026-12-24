# H8真实Transfer适用比例：低于停止门槛

本次新增证据：当前原版 find 的空快照捷径在一次真实 Transfer8/1 轨迹中最多省445/51644=0.861668%的索引读取，低于预登记1%门槛。关闭H8在此主场景的优先优化，不采用前轮候选；不推广为所有负载无收益，也不是吞吐反证。

8个平台生产者、1虚拟消费者，每生产者100批×64键，capacity4096。实际调用当前 QueueTransferBenchmark.setup/producers8/teardown；DEDUP与裸LBQ各完成51200项，均正常清空/停止。DEDUP find调用51200、空快照445、索引读取51644。普通long计数均在putLock内更新，生产者join后读取；插桩影响调度，本次比例不表示稳定运行频率。驱动完成计数/latch/teardown校验不单独提供FIFO历史oracle，FIFO与规范身份由保留的完整功能套件检查。

## 验证和证据

- HEAD 3b0e6d80e72de3fece3544536f474e31760bf698；生产核心及Git index前后哈希不变。未修改生产实现、基准或暂存状态。
- 本次修改只有隔离工程find计数和复用H3的驱动输出/断言；新脚本和原始源码、差异、日志、JAR哈希位于 work/h8-transfer-20261111。旧H3附件由校验过的归档恢复到work/restored-evidence，未改旧证据。
- Java 21.0.12、Maven 3.9.16。隔离插桩工程执行 `mvn -B -ntp '-Dmaven.repo.local=<仓库根目录>/work/m2' clean verify`，退出码 0，85 项测试均通过。诊断在 120 秒内结束，退出码 0。完整命令见归档中的 `run.ps1`。
- 单次机制诊断，无Control/Reference，无当前吞吐或95% LBQ验收结论。旧82.24%仅选场景，核心版本不同。

## 下一项H9：尚无迭代器时的逐项ticket写入

当前enqueue每次写tickets[slot]并递增nextTicket，即使从未创建iterator。Transfer不创建iterator；裸LBQ没有该数组写。下一轮先核对已有ticket证据和当前iterator/removeMatching/重建路径，再评估在首次iterator持双锁时启用ticket的隔离候选：首次快照之前无删除票据持有者，启用后必须永久维护同一插入身份，保留重建幸存者票据、同对象重入隔离及引用释放。

这与已关闭的快照分配优化不同，针对每次enqueue的元数据写；不删除票据检查、不改变iterator语义。完成条件：可评审隔离候选及完整clean verify、首次启用前后重入/压缩/旧票据回归，或给出具体语义反例关闭。先检查空/非空首次快照的可行性；不得仅凭少一次写宣称性能提升，也不为它盲目重跑Control。
