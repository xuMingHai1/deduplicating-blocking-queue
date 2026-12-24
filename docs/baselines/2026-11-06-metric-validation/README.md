# 2026-11-06 数值完整性校验修复

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改仅 summarize-comparison.ps1、validate-comparison.ps1 和 docs/PERFORMANCE.md；核心与构建未变。

复现：新增 invalid-iteration-null 后，旧汇总器返回有效 summary，回归以 exit 1 失败。before-regression.log 和对应原始 fixture/summary 保存在 validation-evidence.zip。不是性能实验，不启动 JMH。

修复：Test-FiniteMetricNumber 禁止 null、字符串与布尔值的数值隐式转换；score 必须有限且正，iteration 样本必须有限且非负。单 fork 吞吐 score 与 iteration 算术均值作相对 1e-10 舍入校验；该容差不是性能验收阈值。JAR 内 ThroughputResult 的 iteration aggregator 使用 AVG，聚合每 iteration 的 score；字节码输出保存在证据包。

最终 70 项合成脚本检查成功（新增16项），包括零值 iteration 和微小舍入差异的允许路径；旧回归保持通过。中间 after-regression 为63项，最终以 final-regression 为准。

mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit 0，58 JUnit 测试零失败/错误，总计12.192秒。Java JAVA_HOME/bin/java.exe 21.0.12+8-LTS；Maven MAVEN_HOME/bin/mvn.cmd 3.9.16；只设置进程 JAVA_HOME。git diff --check通过。

main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11 加既有本地修改。JAR SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C 未变。起始222个既有归档文件和index哈希逐项未变；没有Git写入或远端操作。

限制：本次只修主指标和原始样本数值完整性，不校验所有JMH字段，不证明来源真实性或机器稳定性，不产生吞吐结论。scoreConfidence 的形状/缺失及 Smoke 单样本 NaN 区间兼容性留待定向审查。Java PID11908仍在，CIM命令行读取拒绝；不停止进程。无竞争重负载仍未确认，仅阻塞受控性能测量；解除后先预登记一次20分钟内的同JAR Control。LBQ 95%目标未达成，80.73%历史差异未归因。
