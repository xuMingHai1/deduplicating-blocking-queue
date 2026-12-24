# 2026-11-05：部分排空异常与中断后的生产者进展回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮新增两个定向并发测试，各交换 put 与 timed offer 角色执行两次；没有发现可确认的核心缺陷，没有修改队列或线程池实现，也没有新的性能结论。

## 本次新增修改

- `DeduplicatingBlockingQueueProgressTest.partialDrainFailureReleasesCapacityAndCompletesDuplicateWaiters`：容量 2、两个不同 key 已入队，两个同 key 生产者阻塞。drain 目标接收首项后抛异常；不再消费，两个生产者仍须完成，剩余原队尾与新代表对象保持 FIFO 和对象身份。
- `interruptAfterSignalDoesNotStrandDuplicateWaiter`：容量 1；确认首个生产者已从 Condition 转移到锁队列、尚未重获 putLock 后中断它。两个生产者必须在第二次消费前完成，仅留下一个规范化对象。允许中断异常（标记清除）或保留中断标记的正常返回。
- `docs/CONCURRENCY.md` 只新增上述覆盖及限制说明。未修改已有测试、构建、核心实现或此前未提交的基准工具。

测试用反射取得当前实现的 putLock/notFull，通过 Condition 等待数及锁排队状态确认交错；Future 等待和 finally 中的线程清理均有 5 秒上限。超时 offer 使用 1 天操作超时，避免普通超时返回被误记为进展。测试依赖这些私有字段，结构重构时需要同步调整；这不是新的公开 API。

## 验证结果

- Microsoft OpenJDK 21.0.12+8-LTS、Maven 3.9.16、PowerShell 7.6.5。使用本机已安装工具的绝对路径和本进程 JAVA_HOME，未改全局配置。
- `mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 成功，22 项 JUnit：新进展测试 2、原队列测试 11、线程池测试 9，零失败/错误/跳过。现有 1,500 组并发顺序历史与进展回归保留。
- 独立子代理只读复核未发现修复项，绑定见 `review.json`；它没有再次运行测试。
- `git diff --check` 通过；114 个已有归档文件、8 个先前改动/辅助脚本文件通过前后哈希检查，暂存区仍为空。

另在 work 中编译独立故障副本，没有替换主源码或 Maven target：

| 源码副本 | 场景 | 实际结果 |
|---|---|---|
| 当前核心 | 部分 drain 失败 | 退出 0，两种接口角色均通过 |
| 当前核心 | signal 后中断 | 退出 0，两种接口角色均通过 |
| 删除 afterDequeue 容量通知 | 部分 drain 失败 | 退出 1，FutureTask.get 抛 TimeoutException，测试检出停滞 |
| 删除 enqueue 的 key 存在通知 | signal 后中断 | 退出 1，健康等待者 FutureTask.get 抛 TimeoutException，测试检出停滞 |

故障验证共享 120 秒墙钟预算（末尾预留 5 秒），实际约 15 秒；每个故障等待约 5 秒，测试 finally 清理其线程。`evidence.zip/fault-injection/validation.json` 保留实际耗时、PID、退出码、停止状态和源码哈希；各副本源码、class、编译及运行日志一并保留。此验证说明这些回归能发现指定通知丢失，不是完整 mutation testing，也不是性能实验。

## 性能运行条件及限制

当前会话的 java/mvn 不在 PATH，通过已有绝对路径验证后可正常构建。Win32_Process、Win32_Processor、Win32_OperatingSystem 的 CIM 查询返回“拒绝访问”。可读取进程 CPU 时间；约 113 秒的两次快照仅提供可访问进程的差值，遗漏退出或不可访问的进程，无法确认 Java 命令行或完整机器负载。同时存在其他项目的活跃聊天。因此本轮没有运行 Control 或 Reference，也不声称机器已被证实过载。

95% LBQ 参考矩阵目标仍未达成，历史 80.73% 同 JAR 差异原因仍未确定。新测试没有证明吞吐收益。仅允许两种中断结果不意味着本次实际执行覆盖了两条结果分支；有限定向历史也不能证明所有 API 或调度正确。

下一轮先检查测量条件是否有实质变化；能确认空闲及工作负载来源时，预登记一次同 JAR Control，仍遵守 20 分钟预算。若条件仍不可确认，继续消费者 take/timed poll 的信号与中断交错审查，避免重复本轮已验证的生产者场景。`run.ps1` 独立入口尚未接预算，仍为后续工具工作。

## 绑定与归档

HEAD：`f821ec7f8ea5f5ea1abc602581e2a3a760e9c451`，分支 main，本轮修改未暂存/提交。HEAD 不能代表整个工作区；`source-files.json` 和 `source.zip` 记录当前 27 个相关源码/配置/文档文件。

| 文件 | SHA256 |
|---|---|
| 核心源码（本轮未改） | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| benchmark JAR（前后不变，未测量） | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |
| 新进展测试 | `D6A0A9A5B81CA6ADAA1CF828D2E59270CED8154CDC9F2FF40F832CE5548AEF60` |

`evidence.zip` 包含验证预登记、工具/源码绑定、环境快照、完整 verify 日志和 JUnit XML、故障验证脚本及输出、改动前哈希/差异记录。故障脚本原入口为 `work/maintenance-20261105-api/validate-faults.ps1`，要求仓库相对布局及本机 JDK 路径；复现需新输出目录。没有使用基准 JAR 测量，因此不另存重复 JAR。SHA256SUMS.json 覆盖本目录除自身以外的全部文件。
