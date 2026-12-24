# Q-COR-01: finite drain histories, 2026-11-09

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：仅新增 DeduplicatingBlockingQueueDrainHistoryTest，未修改核心、构建或原历史类。mixedDrainHistories 执行900组固定种子操作序列，每组3线程各3次调用；容量1/2/3，初始空/部分/满，环复用，碰撞与等值不同身份，受限/无限/非正批量；混合 offerOrGet、poll、clear、closeForInsertions、trimRetired。目标为私有ArrayList，仅在返回后观察。

模型依据当前 docs/API.md 的既有两阶段契约，而非要求整个drain调用原子化：选择当时的FIFO前缀，前缀直到发布时才整体移除、释放容量和去重。两事件之间允许入队、关闭、trim；其他消费/clear和正批量drain不能穿越该区间。模型不读取锁、数组或私有state。普通操作一个事件；所有事件在调用开始/返回的逻辑时钟区间内，搜索时间单调不减，未完成操作不得越过其返回时间。最终队列按身份而非equals比较，同时核对closed、size、remainingCapacity。

为何不能强制单点drain：初始[a]，drain(max=3)期间offer(b)完成，随后offer(equal(a))返回a，drain最后只返回[a]、队列留[b]。drain若置于两次offer之前，重复返回不成立；若置于它们之后，批量应含b。两阶段模型接受此已有契约允许的历史，不将它报告为新缺陷。

checkerAcceptsLegalAndRejectsForbiddenOutcomes 的人工正反例包括合法追加/去重、错误返回数、等值但非原对象、丢失追加项、无账替换、违反真实先后、释放后key复用及错误旧代表、FIFO倒序、关闭后drain、丢失关闭状态、超过批量上限、超过容量、clear/trim后空drain及复活旧项。原1,500/900组历史源文件哈希未变，仍由完整verify执行。

验证：Microsoft Java21.0.12.1，IDEA自带Maven3.9.16，显式路径见版本输出；mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0，总60项，零失败/错误/跳过。完整日志、XML、测试源码副本、HEAD/核心/JAR绑定见本目录。构建只有shade重复MANIFEST警告。index、核心和原历史类与before.json逐项一致；git diff --check通过。所有旧基线保持原状；本轮无Git写操作、性能实验或负载采样。

限制：固定种子仅固定操作序列，不固定线程调度；有限通过不是所有交错/JMM/硬件的证明。模型不包含目标异常、目标外部观察或重入、阻塞入队和通知进展；既有定向回归保留。这不是性能验收，H1/H2未采用，95% LBQ仍未完成。

下一项：Q-COR-02，先列出数组元素/键发布、state获取、消费及槽复用的happens-before链，并对照现有测试找具体未覆盖的允许/禁止结果，再选择最小实验。无需等待Control。
