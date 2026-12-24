# Q-MEAS-02 分母和原始字段审计

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮分析阶段完成，没有运行性能实验，也未修改核心、测试、构建或基准热路径。

与2026-11-06 Transfer静态审查不同，本轮追踪当前生成harness的归一化和既有Control八份原始JSON的字段。audit.ps1可在仓库根目录复跑；fields.json保存全部字段名及原始JSON哈希。8份均只有速率及GC指标，无精确工作总数/实际纳秒。不是重新判断Control稳定性，也不重新采样机器。

生成harness的thrpt stub先调用producers1再operations++，最后保存实际startTime/stopTime及measuredOps；外围按opsPerInv/batchSize换算，交给ThroughputResult。当前生成源码只是现工作区的观察副本，不声称它来自历史Control JAR。当前Transfer源码BATCH=64及三个OperationsPerInvocation注解一致；Pool也为64。summarize-comparison直接采用速率，不二次乘批大小/线程数，验证batchSize=1并保留迭代速率和fork均值。compare参数未覆盖opsPerInvocation。未找到当前矩阵的分母换算错误。

确定的限制：原始JSON不能恢复精确整数完成数，配置2秒不等于各线程实际计时；也不导出独立重复/超时次数。已有完成吞吐语义仍成立，但不可宣称已保存精确总工作量。docs/PERFORMANCE.md已明确此边界。旧证据保持原样。

下一可执行阶段Q-MEAS-03：查本地JMH 1.37 IterationResult/IterationResultMetaData及InternalProfiler接口，确认能否在迭代结束导出measuredOps而不在热循环加共享计数。先设计与预热、warmdown、线程聚合的对应关系；能可靠导出则实现独立诊断导出和已知批数正反例，执行verify；不能则记录具体API缺口，不伪造总数。任何新遥测影响测量协议，必须标为诊断，不能回填旧结果或直接比较新旧性能。

验证：字段提取脚本成功读取8份结果；Java21.0.12/Maven3.9.16显式路径确认。无实现/构建修改，未重复Maven或JMH。有限静态审计，不是运行时计数故障验证；H1/H2未采用，95%LBQ未完成。
