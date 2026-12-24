# Q-MEAS-14 固定数值元数据误接受修复

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增修改：benchmarks/summarize-comparison.ps1 的执行设置、运行身份及完成性检查对 threads/forks/warmupIterations/measurementIterations/exitCode/round/expectedRuns/completedRuns 先要求有限数值，再比较固定协议值。沿用数值相等语义，1.0仍合法。额外纳入round和两个总计数字段，因为属于同类清单完整性契约，避免逐字段拆轮。

benchmarks/tests/validate-comparison.ps1新增8字段×6类型/数值反例。旧比较器在numeric-threads-string完整fixture生成summary，回归exit1明确检出；before.log及fixtures.zip保留输入和错误接受的摘要。修复后158项通过，新增48项在预期拒绝分支失败且无摘要。合法完整/Smoke正例保留。测试针对合成协议数据，不说明真实JMH曾输出此非法数据。

Java21.0.12/Maven3.9.16显式路径见bindings.json；mvn -B -ntp -Dmaven.repo.local=work/m2 verify exit0：82项零失败/错误。日志、XML、前后源码及增量diff已保存。33个核心/测试/pom/index保护哈希不变，git diff --check通过。当前其他相关聊天无活动写入者，未进行Git写操作、性能运行或旧基线覆盖。Q-COR-01当前900组及检查器、原1500/900保留。

Q-MEAS-14关闭，不继续逐字段扩展同类审计。95%LBQ与measuredOps独立核验仍未完成。

下一可执行项Q-COR-19：核对继承的Collection.removeIf/removeAll/retainAll与快照迭代器删除票据的组合契约。先读取核心iterator/removeMatching、CollectionTest和MembershipTest，确认是否已覆盖谓词执行期间同对象出队再入队后不得误删新入队票据。已有等价覆盖则关闭；仅独立缺口才加入有界回归，保持现有弱一致快照语义，不声称批量原子性，不依赖Control。不机械补测试或追加邻近变异。
