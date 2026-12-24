# 2026-11-06：独立 fork 聚合回归

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改仅 benchmarks/tests/validate-comparison.ps1 的 distinct-fork-aggregation 用例。现有相同100分数fixture不能识别错组和分母错误；新用例按8轮设置100/300/200/400/800/600/500/300，保留每轮五个非恒定样本及不同区间，断言每标签两个fork、round、均值、区间、样本和三个比值。Control候选/合并基线=133.333...%，候选/LBQ=66.666...%，A/B=50%。这些是人工合成数据，不是性能结果。没有修改生产汇总器或队列行为。

完整脚本验证54项通过。工作副本把Control分母由(A+B)/2改为A，新用例以 incorrect ratio candidateToBaselinePercent 精确拒绝；未改仓库汇总器。此前两次开发执行因PowerShell数组表达式缺少括号失败，修复后使用新输出目录完整执行成功；失败日志保留在work/fork-aggregation-validation*.log。

Java21.0.12、Maven3.9.16；进程内JAVA_HOME。mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：58项JUnit零失败/错误/跳过，10.812秒。最后一次变动仅修正PowerShell测试表达式，随后完整脚本通过；不重复与脚本无关的Maven验证。

git diff --check通过；211个已有归档文件及.git/index哈希保持不变。main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11；JAR SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C。保留原有未提交修改，无Git写入。

附件包含最终测试/汇总器/协议快照、完整验证结果与日志、Maven日志、变异结果、可移动合成fixture及输出汇总。哈希绑定不构成真实性签名。合成区间只测试原样保留，不验证JMH区间计算或统计独立性。

Java PID11908仍在，CIM命令行读取拒绝；没有停止进程。受控测量条件未确认，未运行JMH，95%LBQ目标仍未达成，历史80.73%仍未归因。当前列表仅本项目本任务active。

下一项：测量条件解除后先预登记一次<=20分钟同JAR Control；否则定向检查原始score/rawData非有限值、缺失字段及二者一致性校验，先复现真实缺口再修改。不重复已有fork聚合和Pool/Transfer/Drain审查。
