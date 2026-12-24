# 2026-11-06：拒绝 JVM 设置不同的比较数据

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次修复 `summarize-comparison.ps1` 的环境一致性校验缺口。之前只核对 Java 路径和堆参数是否存在；混合 JDK/VM 版本、GC 选项或追加堆覆盖仍能生成比较汇总。没有运行新 JMH 测量，也没有解释历史 80.73% 差异或完成 LBQ 95% 性能目标。

## 本次新增修改

- `Get-NormalizedJvmArguments` 要求 `-Xms512m`、`-Xmx512m` 各一次，拒绝额外堆大小及 `InitialHeapSize` / `MinHeapSize` / `MaxHeapSize` 别名；只归一化每次运行唯一的非空临时目录值。其余参数保留原顺序和大小写，全 study 一致才可汇总。
- 要求 JMH 的 `jdkVersion`、`vmName`、`vmVersion` 为非空字符串、Java 21 且跨运行相同；共同身份与归一化参数写入 `runtime`。数值汇总方法未改。
- `tests/validate-comparison.ps1` 补真实 JMH 字段形状，新增 18 项设置校验回归，保留原 35 项；`-ReproduceJvmGap` 可对归档旧汇总器重现 6 项误接纳。
- `docs/PERFORMANCE.md` 记录协议和边界。队列、线程池、Java 测试及基准运行入口均未改动，既有未提交修改完整保留。

## 验证

Java `JAVA_HOME/bin/java.exe`（21.0.12+8-LTS），Maven `MAVEN_HOME/bin/mvn.cmd`（3.9.16）。仅当前进程设置 JAVA_HOME。

1. 修改前的汇总器在 6 项隔离合成案例中均错误接受：不同 JDK patch、VM build、VM name、GC 参数，以及所有运行统一追加 1 GiB 堆或使用 Java 27。结果哈希均同步更新，独立验证设置缺口。
2. 修复后 `benchmarks/tests/validate-comparison.ps1 -ResultDirectory work/maintenance-20261106-jvm-comparison/validation` 成功，53 项全部通过；新增错误案例命中 runtime / JVM arguments / heap 校验，未靠摘要不匹配拒绝。
3. `mvn -B -ntp -Dmaven.repo.local=work/m2 verify` 原生退出码 0，6.896 秒，41 项测试（队列 30、示例 11）零失败/错误/跳过。
4. 复算已有 `comparison-{control,reference,drain}-smoke` 的 8/6/6 次历史运行全部通过，逐字段比例、fork 均值/区间及原始采样与旧 summary-final 完全一致；迁移 Control 目录后也通过。只写新汇总，旧文件哈希不变。这是历史 Smoke 工具兼容验证，非新增性能证据。
5. 首次兼容检查用整对象 JSON 字符串比较，被 Hashtable 属性次序差异中止；修正工作脚本为字段与有序 fork 数组比较，复用已生成 Control 汇总，没有覆盖输出。不是测量或汇总数值变化。
6. 独立子代理只读复核最终三个文件及验证记录，无阻塞；未重复构建或测量。`git diff --check` 通过。
7. 169 个旧归档文件、154 个 index 条目不变；起始 40 个源文件仅上述三个文件改变。核心、适配器及 benchmarks.jar 哈希与起始一致。

## 来源和归档

Git main，HEAD `06fdf99e46730b6c70000d0a0c9134b1e18a1c11` 加未提交改动；HEAD 不能单独表示本次工具源码。`source.zip` 保存当前源码/脚本/文档，`source-manifest.json` 逐项绑定。

`evidence.zip` 保存修改前汇总器/协议、6 项重现、53 项合成回归、构建日志和 Surefire 结果、历史兼容复算、差异和保留检查、审查记录。合成 fixture 的 .jar 是文本占位符，绝不是被执行的性能产物。历史 Smoke 输入也按原字节归档，省去重复 JAR 和临时目录；其 JAR 可从 `2026-11-04-comparison-control/tested-jars.zip` 按原 manifest 的 SHA256 恢复。不得把合成数据作为 JMH 测量。

| 文件 | SHA256 |
|---|---|
| summarize-comparison.ps1 | `6AD70914215D7E9476DE29A6821E3A7C2924DA6F98774BA5D9FC18FF13D95606` |
| tests/validate-comparison.ps1 | `68A1DF9608B62D4E52145CF0819378F5BD68F0030EB45EAC35B91BE9394A2AAE` |
| PERFORMANCE.md | `F20BBEFD4BA15DF73827D737DED0D62BC40592F7BB818CA0A8BBFFB4FEB7D4DC` |
| 核心 Java | `FDE0AB62AC0A20EC5CB501C34909894E58A9F5BA5AC2741D039CACFD36C88DA0` |
| 示例 Java | `8DCFDD07BA5AC8198B7472B1EFAD01C0389D61D3DEDA9D78ED41DD96BCE10BD8` |
| benchmarks.jar | `AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C` |

两个 ZIP 创建后均逐项 SHA256 回读检查，结果见 archive-validation.json；SHA256SUMS.json 覆盖目录其余全部文件。

## 限制和下一项

这些校验只约束 JMH 已记录字段，不能证明所有生效 VM flags 相同或 CPU 无竞争；JAR 来源清单仍不是防伪签名。缺失身份字段的历史数据不补造。所有额外选项相同并不自动符合参考工作负载/测量条件，仍须人工解释；performanceAcceptance 保持 not-assessed。

CIM Win32_Process 仍返回“拒绝访问”；Get-Process 可见 Java 27 的 PID 72908、83004，但无法确认命令行或无竞争重负载。没有停止进程。这个反复阻塞只影响受控测量/归因：须先能记录确认无竞争重负载，解除后另轮预登记一次不超过 20 分钟的同 JAR Control，不跳到 Reference。

下一轮先核对状态与测量前提；若前提未变，审查 BlockingQueue 的定时 offer/poll 中断和超时竞争是否存在可复现缺口，有证据再修。已否决的计数填充/FIFO 桶链/JIT 拆分实验不重跑。本次只进行本地修改、验证与报告，无 Git/远端写操作。
