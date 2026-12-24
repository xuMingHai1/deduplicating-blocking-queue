# 2026-11-06 区间完整性验证

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

新增 scoreConfidence 结构/类型/包围 score 校验；单样本 Smoke 保留 JMH NaN 对。允许负下界和零宽度，不重新计算置信水平。核心与构建未改。

合成回归旧实现先失败（null 区间仍生成汇总），最终86项通过。首次green因旧零iteration用例score改为80却保留90..110区间而失败，修正该fixture后通过。原始失败/成功日志均保留。历史JMH Smoke区间格式见archived-smoke-confidence.json；初次宽泛NaN搜索匹配了其他指标，archived-nan-example.json不用于Smoke结论。

mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：58项JUnit零失败/错误/跳过，10.145秒。Java21.0.12、Maven3.9.16；路径见本任务断点。git diff --check通过。230个保护项（229个旧归档及index）逐项哈希未变。

main HEAD 06fdf99e46730b6c70000d0a0c9134b1e18a1c11；benchmarks.jar SHA256 AE45A1527F6951E1E83D02D95561960000196B3CB9819D1135FE1C5CADA5446C。源码快照与完整局部验证目录压缩包随附；合成数据不是性能证据。

Java PID11908仍在运行，未确认无竞争重负载，未启动JMH或停止进程。95%LBQ目标未达成、80.73%未归因。只做本地修改，无Git写操作或远端操作。
