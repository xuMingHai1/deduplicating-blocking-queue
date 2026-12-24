# H2 混合哈希机制诊断（不是吞吐测试）

> 原始附件已完整校验归档；本页保留历史结论，文中的附件路径属于归档快照。恢复方法见[证据索引](../README.md)。
本次新增独立插桩副本，只计数实际 unlinkIndex 非空探测循环和搬移分支；未修改主源码或已有候选。固定 seed 0..255、Random.nextInt(32)、容量128、入队64/消费32，两个版本各256例。持有putLock时另一线程消费，以避免提前回收，随后trimRetired。每例验证剩余规范对象身份和FIFO。
两个版本javac和java均exit0，Microsoft Java21.0.12.1。256例候选扫描和搬移均较少，无相等/增加；seed0扫描79→62、搬移64→51。未找到该固定初始布局集合的退化反例，不证明任意历史单调改进，也不测局部性、分支、GC或吞吐。密集32种原始hash不能代替分散hash或完整Reference。
运行：javac -d <variant> <variant>/DeduplicatingBlockingQueue.java Mixed.java；java -cp <variant> Mixed。计数源码见instrumented.zip（baseline/candidate目录）。计划先于实验写入；执行约3.2秒。没有JMH/Control/Reference；不采用H2，95%LBQ仍未完成。诊断代码独立编译，未改项目实现/构建，不重复Maven；此前功能验证仅为历史依据。
首次PowerShell汇总将另一个属性名当字符串，产生非终止错误，初版summary.json无效；已用脚本块比较原始CSV生成summary-corrected.json，不重跑实验。归档只包含有效汇总。
下一步：优先检查测量条件实质变化；若仍不能重跑Control，针对经历环复用的分散hash布局分析H2成本，不重复本固定集合或宣称普遍收益。
