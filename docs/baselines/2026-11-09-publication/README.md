# Q-COR-02 P1/P2 publication and ring reuse

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：独立 DeduplicatingBlockingQueuePublicationTest；核心、构建及原历史测试均未改变。前置同步链分析位于 work/publication-audit-20261109-be65/README.md。

ordinaryFieldsSurvivePublicationAndRepeatedSlotReuse：容量1/2/3各20,000项，平台线程SPSC，offer/poll，唯一稳定key；每项对象在生产线程启动后创建，构造后写普通sequence/value/long checksum字段。消费者在自身线程立即核对字段及FIFO，主线程仅在join后核对60,000项原对象身份、队列为空与容量归还。null poll为允许结果；进展超时单独报告，不判成可见性失败。每容量20秒预算，仅一轮，无失败重跑。

没有逐项latch、结果数组交叉读取或volatile完成标记。两个结果数组由各自线程独占写入，join后读取；失败槽同样在join后读取。中断仅用于失败/结束清理本测试创建的线程。实际队列的锁和原子变量均保留，因此成功不能独归因state。key为final不影响所检验的普通payload字段，因为后者在构造完成后写入。

outcomeCheckerRejectsDefaultStaleAndInconsistentPayloads自检接受正确值，拒绝默认字段、旧序号、错误value、错误checksum。按唯一key入队避免合法去重掩盖丢项；不检验P3同key新代表重入。

验证：显式Microsoft Java21.0.12/Maven3.9.16，mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0。51核心+11示例=62测试，零失败/错误/跳过；原1,500/900历史及drain900历史仍执行。原始日志、XML、版本、源码副本及HEAD/JAR/source绑定在此目录。仅有既有shade MANIFEST重叠警告。git diff --check通过；index、核心、原历史和drain历史类与before.json哈希一致。无旧基线覆盖、Git写入、性能运行、负载采样或全局配置修改。

限制：这是有界回归探针，本次Windows amd64/JVM/调度下未观察到禁止结果，不是JMM形式化证明、弱内存硬件验证、jcstress结果或吞吐证据。H1/H2未采用，95%LBQ目标未完成。

下一项：Q-COR-02 P3，设计容量1同key不同对象的重入探针。消费者先poll旧代表，再通过同一队列返回唯一ack；生产者poll ack后才创建并写入新代表，再offerOrGet，避免外部逐项屏障预先发布新payload。先核对offerOrGet与已有membership覆盖，明确旧代表重复返回的禁止结果，再实现最小测试及verify。该协议验证复用后规范身份，不验证重叠消费的线性化点。
