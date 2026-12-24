# 原版 Transfer JFR 诊断：未定位性能根因

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮将长 park 与队列热路径区分，避免把调度器/JMH等待当作队列锁耗时。没有核心修改或优化采用。

固定 producers8/workers1/tokens0，原版 DEDUP 和裸 LBQ 各一个 fork，2x1s warmup、3x1s measurement；唯一一次运行，预算180秒，实际 runner 13.455秒，2/2结果完整，exit0。使用已 clean verify 的 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C JAR，未切换/重建源码或产物。Java21.0.12、Maven3.9.16显式路径已核对。当前main HEAD06fdf99e46730b6c70000d0a0c9134b1e18a1c11；工作区原有差异及暂存区保留。

## 观察与边界

- 预检6个3秒采样CPU均值4.216%、峰值13.169%，可用内存最低31786MiB；idea64增4.906CPU秒、既有java增0.078CPU秒，没有观察到竞争重负载。完整运行采样及时间见runtime-summary.json/runtime.jsonl；CPU包含被测进程，不用于因果归因。
- JDK profile副本仅将ThreadPark阈值10ms改成1ms；执行采样仍10ms。原始JFC、JFR、完整栈及分类脚本均保留。
- DEDUP仅21个ExecutionSample，LBQ20个。DEDUP含insertWaiting的栈10个、take5个、prepareIndex1个，reclaim/find未命中；这些是包含关系，不能相加，更不能以未命中排除开销。NativeMethodSample两侧35/33个，主要来自JFR事件发射及进程/文件操作，不能补足核心执行证据。
- DEDUP的1083个ThreadPark中，1061个为ForkJoinPool.awaitWork，6个为JMH等基础设施等待，另外16个的完整栈是ThreadPoolExecutor.getTask -> LinkedBlockingQueue.take（JMH工作线程空闲）。这不是DEDUP借用了LBQ，也不是被测消费者等待。没有记录到可绑定DEDUP队列的>=1ms park；不代表没有锁竞争、短等待或虚拟线程调度开销。
- LBQ的616个park中，578个为调度器等待、9个为JMH等基础设施、16个为线程池getTask，5个为基准批次CountDownLatch.await（合计16.171ms），8个为被测put锁获取（25.535ms）。跨线程时长重叠；两侧一个fork且事件有阈值，不能用其比值比较总锁成本。
- 旧SummarizeJfr按首个队列帧分类，会将JMH自己的LBQ等待也放入队列行；本轮用完整栈和线程上下文消歧，未改通用工具。classification.tsv的other-no-workload-frame由park-stacks.txt核实为getTask；保留原始分类名称，不暗中改写输出。
- 原始吞吐仅为受JFR影响的短诊断数据，不计算验收比值，不与Control拼接。95%LBQ目标未完成，H1阈值64候选未采用；本轮既不能证实索引回收主导，也不能将波动归因于IDE或调度器。

## 决策与下一项

停止这类短JFR重复诊断，不增加采样频率/延长预算来追结果；不因当前样本调预热、阈值或锁策略。Reference仍需有新条件的稳定Control。本轮没有实现或构建修改，未重复Maven验证；源模式分析程序执行exit0，原始结果与manifest完整性、旧文件哈希、git diff --check均检查。

下一轮转向当前find方法的源码分析：退休但未回收的槽是否增加有效探测长度，以及现有reclaim-mechanism证据是否已覆盖该开销。先用现有源码/证据判断能否形成单一可否证假设；没有新机制证据则不新增插桩、不扫阈值、不重复Control。保留空队列O(k)回收和所有已停止实验。
