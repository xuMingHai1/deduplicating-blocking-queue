# 2026-11-05：消费者通知与中断进展

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增三个消费者进展测试方法（六条定向历史），未修改队列核心或线程池。当前核心没有发现可确认的消费者通知缺陷。本报告是正确性证据，不是性能验收。

## 行为和验证

- `oneEmptyTransitionReleasesBothConsumers`：两个消费者真实进入 notEmpty；持锁连续插入两项，仅第一次空转非空通知首个。此后没有插入或移除操作辅助唤醒，两消费者必须完成，并按安排取得原对象。
- `interruptBeforeSignalLeavesElementForHealthyConsumer`：中断首个后，观察其已从条件队列转入锁队列，再插入一项；首个抛 InterruptedException 并清除中断标记，健康消费者取得该项。
- `interruptAfterSignalDoesNotStrandRemainingElement`：首个已被通知但尚未重获锁时中断；允许异常退出或正常消费并保留标记，验证剩余项不会滞留。本次 take 与 timed poll 均实际观察到后者；不能声称两种分支都已覆盖。

每组交换 take 与 timed poll。测试按 putLock → takeLock 顺序安排交错，轮询受锁保护的条件等待数，不以固定睡眠推断就绪。操作超时为一天，Future 完成期限为五秒；正常超时 null 不能算通过。finally 中中断并有界等待所有测试线程。

`mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 退出 0：25 项 JUnit 测试（队列原 11、生产者进展 2、消费者进展 3、示例 9），零失败/错误/跳过。Java 21.0.12+8-LTS、Maven 3.9.16；路径和 XML 原始报告在 verification.json / evidence.zip。只执行一次完整 verify，无生产源码恢复或产物切换。

隔离 javac/Java 故障验证预登记预算 90 秒，实际 25.615 秒：当前核心三个场景通过；两个副本分别仅删除 take 或 timed poll 的 notEmpty.signal，chain/after 均以第二个 Future 的 TimeoutException 检出，共 7 项符合预期。全部子进程正常退出、输出完整、清理成功，没有触发外层预算终止。故障副本从未替换主源码或 target。脚本和所有原始日志保存在 evidence.zip；脚本原始表格因 OrderedDictionary 显示为空，判断依据为 validation.json 和逐次原始日志。验证汇总首次同样遇到字典属性统计问题，修正记录类型后核对原始 XML，无测试重跑。

独立只读子代理复核最终测试、故障脚本和日志，无阻塞项；绑定见 review.json。本次额外修改 README 的测试数及 docs/CONCURRENCY.md 的覆盖说明，以保持文档与测试一致。

## 来源与保护

- 验证时 HEAD：f821ec7f8ea5f5ea1abc602581e2a3a760e9c451，加本地改动；HEAD 不能单独代表被测源码。
- 新测试 SHA256：F1CC2BF612303C69940A3A228BC901B6EEF76FBF308978EA6B9F80D4A3F4AB14。
- 核心 SHA256：FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0。
- 基准 JAR SHA256：AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C，verify 后不变。
- source.zip 保留当前源码/测试/构建文件及相关文档，source-files.json 逐项绑定。evidence.zip 保留预登记、验证日志、原始 XML、故障源码/日志、运行前状态。SHA256SUMS.json 覆盖本目录其他文件。
- 运行前暂存区已有 52 个新增文件；另一个同仓库聊天正在按其单独授权提交既有改动，并将 README 测试数从 20 改为 22。本轮仅本地开发，不执行 Git 写操作。README 再由本轮改为 25；既有暂存内容保留。122 个既有归档文件字节未变，见 protection.json。

## 限制和后续

本轮第二次遇到 CIM Win32_Process 查询拒绝访问，无法核实完整负载来源，并有其他活跃聊天。它只阻塞可控性能测量与归因，不是过载证据，不阻塞本地正确性开发；未运行 JMH。解除条件是能够记录并确认测量期间没有竞争重负载，随后预登记一次同 JAR Control，沿用固定参数与 20 分钟预算，不提高权限或更改全局配置。

测试依赖私有锁/条件结构，只覆盖六条定向历史，不承诺一般消费者公平性，不证明所有调度；完整 API 历史和跨硬件验证仍未完成。LBQ 95% 目标仍未达成，历史同 JAR 80.73% 差异仍未归因。已否决的计数填充/FIFO 桶链/JIT 拆分不重跑。

下轮性能条件无变化时，审查 Collection 批量操作与可选 key 的元素相等语义，优先寻找可复现契约缺口；不重复本轮通知回归。run.ps1 接入运行预算仍为后续工具工作。
