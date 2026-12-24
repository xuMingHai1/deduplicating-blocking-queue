# Q-MEAS-13 批量元数据类型误接受修复

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：summarize-comparison.ps1 对 warmupBatchSize/measurementBatchSize 先使用已有 Test-FiniteMetricNumber 检查，再要求值等于1，拒绝 PowerShell 隐式类型转换。validate-comparison.ps1 新增两字段各8个反例，并让 Mutated-Check 可指定预期错误。合法数值1由既有完整/Smoke三种study正例覆盖；未收紧数值1.0为整数词法。

before.log及fixtures.zip保留旧比较器对字符串批量大小1生成summary的真实复现。after.log/validation.json：完整110项检查通过，新增16项均以JMH execution settings mismatch拒绝且不产生summary；目标内容修改后重新绑定摘要，确保检测的是字段契约。

显式Microsoft Java21.0.12/Maven3.9.16，mvn -B -ntp '-Dmaven.repo.local=work/m2' verify exit0，82项零失败/错误。bindings.json绑定HEAD、JAR与路径；reports.zip保留XML。33个源码/测试/pom/index保护哈希不变，原1500/900及drain900保留。两份增量diff已检查；git diff --check通过。无核心修改、Git写操作、性能运行或旧基线改写。

限制：合成协议反例，不证明真实JMH曾输出非法字段；不是性能接受。95%LBQ及独立measuredOps核验仍未完成。Q-MEAS-13关闭。

下一项Q-MEAS-14：当前同一execution settings分支的threads/forks/warmupIterations/measurementIterations仍直接使用-ne。一次性审查这些固定整数及run退出码的类型契约，先查既有反例；仅完整fixture复现误接受时修复，合并处理同类缺口，不逐字段拆轮。不得重复batch回归或运行Control作为进展。
