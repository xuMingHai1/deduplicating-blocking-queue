# 2026-11-06 同 JAR Control：仍不足以判断 5% 差异

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮没有核心、工具、测试或构建配置修改。实际执行一次完整 Control（非 Smoke），8/8 JVM 成功，128.656 秒，未重跑或执行 Reference。先以显式 Java 21.0.12 / Maven 3.9.16 执行 clean verify：58 项 JUnit 通过，14.639 秒；重建 JAR 与保留版本字节相同。

## 预登记与环境

plan.md 位于 validation.zip，执行前记录假设、阈值、停止条件及 1200 秒预算。31 秒预检 CPU 均值 3.20%、峰值 8.85%，最低可用内存 32069 MiB，满足操作性筛查。仅 Java 进程存在、活动聊天或 CIM 不可用不是重负载证据。

Control 时间 08:43:23.761–08:45:32.318 UTC。后续负载采样实际在 08:44:18–08:46:37 UTC，因此漏掉前约55秒，并包含结束后一段时间；不能声称全程监测。70个CPU样本总体均值17.57%、峰值58.57%含基准自身负载，不能直接当成竞争负载；同期存活可见进程中idea64累计62.859 CPU秒。进程差值不捕获已经退出/新出现的全部进程，不证明负载完全受控，也不能把吞吐差异归因于IDE或调度。

## 结果（完成元素/秒）

|标签|两个独立 JVM 均值|
|---|---|
|baselineA|4927841.631；4579714.629|
|baselineB|4640215.810；5396836.983|
|candidate（同一JAR）|5145546.580；4680894.699|
|裸LBQ|5308535.881；5350305.005|

A/B均值比94.7246%；六个同JAR去重队列fork的(max/min-1)为17.8422%。预登记筛查要求spread<=10%且A/B在95%–105%，本轮均未通过。candidate/合并baseline为100.5540%，candidate/LBQ为92.1905%，仅为单格点估计，没有优化候选收益。每fork区间、iteration原值和GC指标在raw-control.zip中保留；不合并历史轮次，不据此计算通用噪声边界，不认定95%LBQ验收。

固定参数：Transfer-8-1，零重复，有界容量4096，每生产者64个元素；5x1s预热、5x2s测量、单fork、512MiB初始/最大堆、GC profiler。顺序A→candidate→B→LBQ→LBQ→B→candidate→A，前三标签使用完全相同JAR。

## 来源与边界

main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11 加既有未提交工作。JAR SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C；核心 FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0。

输入采用历史成功的empty-reclaim-runner-smoke/manifest.json，并验证其JAR哈希与本轮clean构建完全相等。该历史清单不是本轮构建记录；本轮clean日志、源码快照和哈希另存。历史清单内的run.ps1已与当前不同（工具后续修复），Java生产源码及POM条目一致；source-comparison.json保留完整核对。汇总器校验成功不代表统计验收或来源签名。

raw-control.zip包含固定JAR、源清单、comparison、各run manifest/日志/原始JSON和summary。source.zip包含本轮生产/测试源码、POM和基准脚本；source-hashes.json及SHA256SUMS.json绑定归档。validation.zip保留预登记、负载、clean构建日志和差异/保护检查。

下一步直接用本轮逐fork/iteration/GC数据与核心热路径建立一个可否证开销假设，优先分析低吞吐fork与分配/GC是否一致；无法区分时明确证据不足。无新条件不重复Control，不恢复已否决的计数填充/FIFO桶链/JIT拆分实验。完整参考矩阵95%LBQ目标仍未达成。
