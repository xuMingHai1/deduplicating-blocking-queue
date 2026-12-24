# Transfer 基准静态审查（2026-11-06）

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮仅审查，不是性能测量、故障注入或独立评审。当前固定参考矩阵未发现需修改的计数或后台异常传播缺陷；不改变核心、测试、构建或基准热路径。源码副本与 bindings.json 绑定本轮观察值；JAR 哈希一致不等于本轮重新构建或执行该 JAR。

## 已核对的路径与边界

- `ProducerState.setup`：每个生产者的64个元素使用线程索引高位和批内索引低位组成不同key。当前1/8/32线程没有键重叠。同一生产者上一批全部出队后才开始下一批，符合零重复工作量。
- `transfer`：为每批建立64计数的latch，每项先设置completion再put；消费者take后countDown。BlockingQueue发布保证消费者看到completion；countDown与成功await保证批次结束后的复用顺序。消费者在countDown前已经取出旧latch引用，下一批修改字段不会改变本次调用的接收对象。
- 三个benchmark方法均标记`OperationsPerInvocation(64)`，且只有整批成功await才正常返回。因此计数对应64次完成出队，不是put尝试、空poll或消费者循环次数。计时也包含分配、入队和批次同步成本，不能解读为纯队列指令吞吐或单项延迟。
- 固定矩阵至多32×64=2048项在途，小于队列容量4096。发生消费者异常时，只要队列遵守容量契约，put不会因为这些未消费项填满容量而无限等待；未完成的批次最多等待10秒后抛AssertionError并附已记录的failure。这不是对队列内部死锁、调度停顿或任意线程数的硬时限证明。
- 消费者捕获非预期InterruptedException和Throwable，使用AtomicReference保留首个异常。若失败消费者恰好未留下未完成批次，teardown仍检查failure，拒绝正常成功。teardown先设置停止标志再中断并join，正常停机中断不误记失败，最后检查队列为空。
- `compare.ps1`设置`-foe true`并检查子进程退出码；固定协议选择1/8/32生产者及1/8消费者，没有覆盖线程注解。异常试验不能因此成为完整有效比较。
- DEDUP与裸LinkedBlockingQueue使用相同容量、Item、生产者批大小、虚拟消费者、latch和计数路径；队列实现选择是工作路径中的唯一差异。它支持本矩阵的等价传输工作量，不证明不同版本JAR内基准源码自动相同。

## 限制与处理

不把静态审查当作运行时故障验证或并发完整证明。没有发现具体缺陷，不为覆盖实现细节添加反射测试或在每项传输上增加失败检查。手动覆盖`-t`、改容量或批大小后应重新核对最大在途量；超过容量时，put发生在有时限await之前，不能依赖await约束整个调用。外层进程预算仍是另一个保护层。

当前另有活动开发聊天，未确认无竞争重负载；未运行Control或Reference，95% LBQ目标仍未达成，历史80.73%未归因。没有停进程、修改全局配置或执行Git写入。

Java显式路径确认Microsoft OpenJDK 21.0.12+8-LTS。Maven首次探测因继承JAVA_HOME无效失败；仅将当前PowerShell进程JAVA_HOME设为JAVA_HOME后，Maven 3.9.16探测成功并报告Java 21。未改实现/构建，未重复verify；git diff --check成功。

下一项：测量条件具备时先预登记一次不超过20分钟的同JAR Control；条件未变则检查QueuePoolBenchmark的完成任务/Future计数与LBQ等价工作量，不重复本次Transfer审查。
