# find 退休槽成本：精确 key 集合与适用边界

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮是核心热路径离线分析，无性能运行、无优化采用。当前 main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11；冻结 JAR SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C。生产/测试/构建均未修改。

## 结果

ProbeGeometry.java 从该 JAR 反射调用真实 Item 构造器、真实 spread 方法并读取实际 index 长度8192。按当前 ProducerState.setup 的 ((long)producer << 48) | i 枚举1/8/32生产者、各64个key，输出 geometry.csv。三组完整32位hash全部唯一；桶地址分别64/499/1805种，最大同home数量1/2/4。不同元素虽然可能落入同桶，但不会通过 find 的完整hash比较，因此这些不同key不会触发 equals。相同key可能仍有退休条目，find 先验证 distanceFromTail<count，退休条目不会调用 equals。

额外模拟按生产者顺序一次性插入所有key且不消费：均值探测1.000000/1.027344/1.187988，最大1/3/8。这只是确定性静态布局示例，不是实际并发探测均值、上界或吞吐证据；不能替代退休条目、重复key物理条目和动态删除修复的实际轨迹。

## 源码推导

- prepareIndex(snapshot) 在空队列、pending>=32或环槽需复用时全部回收snapshot所见退休项。find开始时剩余的snapshot退休项最多31；隔离64阈值候选最多63。消费者随后出队不会改变find使用的snapshot，不能把实时size混入这个界限。
- find 对非零桶先比较完整hash，再检查存活距离，最后才访问key身份/equals。退休槽增加的确定开销是桶读取/循环/可能的距离判断，不是退休key的equals回调。
- unlinkIndex 必须跨过后续非空桶，修复探测链及indexSlots。不能直接将退休桶当空洞复用或清零：会使同一探测链中的活元素不可达。空队列已有O(k)直接清理路径，必须保留。
- 原版32阈值和候选64阈值均保持索引物理条目至多capacity，表长至少2*capacity；不能把较大阈值理解成降低load factor。

## 与既有证据交叉核对及决定

reclaim-mechanism记录多生产者可受阈值影响的prepare调用约1.0%–1.3%，但没有find探测数、unlink扫描数或CPU成本计数。它不能证明延迟回收节省的链修复大于新增探测成本。JFR短诊断样本不足，亦不能补齐这个缺口。

因此否决“退休槽引起大量equals，跳过equals可获益”这一具体解释；本结论只涉及当前Transfer key集合及当前find实现，不推广到用户自定义高冲突hash负载。不否决H1整体，也不将静态探测示例作为H1收益。未形成足够依据的新候选，不重复插桩、Control或短JFR，不扫描阈值。

下一项：分析 enqueue/state.getAndIncrement、take/state.getAndAdd 与 afterDequeue 的跨锁共享状态访问，明确哪些读写是线性化/进展必需，是否存在不改变语义的冗余访问；若无具体可否证候选则保留现状，不为生成修改而重写。Reference仍需新条件下稳定Control；LBQ95%目标未完成。

## 验证与限制

Microsoft Java21.0.12运行离线程序exit0，三组hash唯一性和实际桶数断言通过。无实现/构建改变，未重复Maven verify。没有系统负载采样或性能实验；既存java进程不作为负载冲突判据。所有旧归档、模块非target文件和Git index逐项SHA256保护检查通过，git diff --check通过。无Git写操作、远端操作或进程终止。分析是自查，不是独立评审。
