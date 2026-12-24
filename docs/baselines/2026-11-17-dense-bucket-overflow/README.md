# 四槽主桶与FIFO溢出索引：未采用

2026-11-17本次新增。完成隔离候选、6项索引回归及独立实现审查；Java21 clean verify为91项通过，4项Smoke完成。保留原packed状态、双锁、FIFO、queued-only及规范对象身份；新增数组在容量4096时约48KiB，非空删除至多搬移一条索引，空回收仍按退役项计O(k)。

默认CPU条件完整96JVM、12格比较在877.249秒内完成。结果INCONCLUSIVE：12格均未通过重复性门槛，0格通过验收，8格观测均值低于95%LBQ。不能声称性能改善、达标或架构不可能；主实现未采用。候选JAR SHA256：BC0AED6909D56B2D91EF3D2F216D5DCD6291B61240DC4B01190BD008A8DCEE33。

完整设计、代码、测试、日志、原始测量及结论保存在ignored work/dense-bucket-overflow-20261117/，入口为DECISION.md，完整矩阵为measurement/verdict.csv。69项冻结输入、48项主工作区源文件、HEAD及Git索引已核对；历史证据保留。此次是实际研究推进，95%性能目标仍未完成。
