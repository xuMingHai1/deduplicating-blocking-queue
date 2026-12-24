# Q-COR-07：关闭已转移的生产者

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增 CloseTest.closeRejectsSignalledProducersBeforeLockReacquisition，put/timed offer × 空位/同key已接纳代表，共4种指定交错。
源码 insertWaiting 每轮先checkOpen，再查找重复项/容量；closeForInsertions持putLock关闭并signalAll。已有closeRejectsAllConditionWaitersWithoutReleasingCapacity覆盖仍在条件队列的两入口，未覆盖出队signal转移后重新获取锁之前关闭。
新回归观察真实condition等待，在putLock下poll并确认已进入锁队列，选择插入同key规范代表，然后关闭；释放锁后不再出队/通知，要求等待者限时拒绝。检查尾部FIFO、规范对象身份、容量及关闭后拒绝。

显式Microsoft Java21.0.12/Maven3.9.16，mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0，70项零失败/错误/跳过。原1,500/900历史及drain历史保留；index、核心、原历史类哈希与before一致；完整增量见change.diff。无核心/构建修改，无性能运行。有限指定交错不是完整线性化或JMM证明；没有做变异验证，95% LBQ目标仍未完成。
