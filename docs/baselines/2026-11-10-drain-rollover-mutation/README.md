# Q-COR-16: batch publication mutation sensitivity

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本次新增：只增加隔离诊断脚本、证据和维护交接，未修改主源码或测试。Q-COR-01源码900组drain历史及既有README已核对，原1500/900组保留。

固定预算：原版完整clean verify一次，单一变异目标clean verify一次。原版Microsoft Java21.0.12/Maven3.9.16全部79项通过；变异只把drainTo的state.getAndAdd(DEQUEUE_DELTA * removed)改为state.getAndAdd(DEQUEUE_DELTA)。DrainRolloverTest:41明确断言失败expected 2 but was 4，exit1；不是超时或环境错误。见run.ps1、plan.txt、results.json、完整日志和JUnit XML。

该变异同时损坏占用计数和退役序列，测试在首个组合的占用断言即检出。因此仅证明批量漏计敏感性，不单独证明回绕边界或退役序列错误敏感性；不追加邻近变异。Q-COR-16关闭。未发现生产缺陷，不是全部交错/JMM证明或性能验收；95%LBQ目标仍未完成。

保护：源码、既有测试、所有pom及Git index前后SHA256保持；diff --check exit0。所有既有基线未改，无Git写或性能运行。原版全源码及pom归档和JAR绑定提供复核入口。初次定位误用了src路径、PATH无java/mvn，随后按实际queue模块及显式工具路径执行成功，没有环境配置变更。

下一项Q-MEAS-06：先核对既有transfer审计是否已量化当前真实基准key的hash分布；若未覆盖，固定1/8/32生产者×64项，对当前spread与8192桶映射计算唯一hash、home bucket占用及静态探测分布，作为工作负载描述。当前spread已有两次乘法混合，不假设高位命名空间必然碰撞；不能将全量静态同时占用视作真实运行驻留或吞吐。只做一次固定输入诊断、保存原始key/hash/bucket映射，不改基准key/验收矩阵、不重跑Control；已有等价证据则关闭并重新选项。
