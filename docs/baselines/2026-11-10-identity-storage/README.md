# Q-PERF-06 H4：默认键共用数组被规范身份反例否定

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。

本轮核心主线结果：关闭“默认构造器可以直接让keys/elements共用数组”的H4假设。不是发现生产缺陷，也没有采用优化。

## 实际证据

原版与隔离单行alias版本分别javac编译并运行IdentityStorageProbe：原版exit0、全部13项检查通过；alias exit1，6项失败，明确AssertionError而非超时。工厂返回对象value与请求key是两个相等的record实例。offerOrGet(key,factory)返回value，但enqueue先写element后写key，别名使存储值变成key；随后重复返回、peek、poll、重建后poll和clear重入后的poll均失去value身份。原版保留两个引用。反例仅使用默认构造器，因此隔离改动对自定义构造器的额外影响不影响此反证。

关键源码：offerOrGet(K,Function)只要求Objects.equals(key,keyOf(result))，然后enqueue(result,key,...)；不是引用相同约束。现存factory测试主要使用自定义提取器；本次fixture直接服务存储候选，没有扩充外围回归链。

## 优化选择如何改变

- 直接合并不合法；删除第二次key写入虽可保留value，却会替换目前保留的请求key，改变回调对象和引用保留，不能偷偷采用。
- 若引入稀疏工厂覆盖、首次工厂调用时分离数组等方案，需要额外状态、分支及并发发布证明，已不是“无条件消除冗余写”。本轮不扩展设计、不声称这些方案不可能。
- resetArrays重复fill本身不会解决入队身份错误；removeMatching重建先values后keys同样会覆盖，fixture已实际验证。
- 原版字节码记录了两个引用数组写入，但未获取HotSpot机器码，因此不声称实际写屏障成本或JIT未消除。语义反例已足以在JIT/性能实验之前停止此候选。
- 仍选择历史Transfer8/1差距作为背景（82.24%，冻结绑定见上一轮empty-handoff README）；历史源码不同，绝不作为当前吞吐。

## 验证与范围

Java JAVA_HOME/bin/java.exe，Microsoft21.0.12+8；Maven MAVEN_HOME/bin/mvn.cmd，3.9.16；版本原始输出已保存。
主工作区 mvn -B -ntp '-Dmaven.repo.local=work/m2' verify exit0，85项、零失败/错误/跳过。核心和Git index哈希保持，未触及原有暂存状态；没有生产源码/构建修改，没有Control/Reference，无吞吐或95%LBQ验收结论。隔离alias是明确拒绝的诊断版本，不能用于生产。
绑定包含HEAD、完整当前核心、两个编译版本和字节码、fixture、原始日志、验证JAR哈希。编译类仅用于语义反例，不是性能被测JAR。

## 下一可执行项 H5

审查spread每次新入队的两次整数乘法是否能用单次乘法混合保留实际key分散性。实际Transfer键hashCode为(threadIndex << 16) xor batchIndex，简单xor-shift在低桶位会聚集，不能直接退回旧散列。
先检索已有散列优化证据，避免重做已关闭方案；若未关闭，固定一个单乘法候选，对真实1/8/32生产者×64键、当前8192桶及顺序/高位/全碰撞边界，做固定顺序的探测/最大簇诊断，预算一组原版与候选，不扫参数。若探测明显退化即拒绝；否则建立隔离完整verify候选，保持hash/equals回调次数与索引一致性。该诊断只能筛除聚集风险，不证明速度；采用仍需现有Control/Reference门槛。不派生本H4的相邻变异或额外边界测试。
