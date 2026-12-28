# 第 27 章　Room

[上一章](04-Retrofit.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](06-AppCompat与ViewBinding.md)

> Room 机制学习资料。边界：本文回答“编译期生成与 SQL 校验、InvalidationTracker 的表级失效通知、suspend DAO 与事务的执行线程、迁移的机制层校验”；迁移策略见[应用数据库](../../03-系统服务/07-存储管理/03-应用数据库.md)，离线写入见[应用存储](../../03-系统服务/07-存储管理/02-应用存储.md)。依据以 Android Developers 官方文档与 androidx.room 源码为准。

## 第1节　数据库与变更通知

**Q1: [learning] @Database 与 @Dao 的实现代码从哪里来？**

Room 的编译期处理器读取 @Entity、@Dao、@Database 等声明，生成数据库和 DAO 实现，并检查查询与已声明数据库结构是否匹配。处理器配置随 Room 版本和构建工具变化，应以项目实际使用版本为准。

生成机制与边界：

1. **编译期校验**：DAO 方法里的查询在编译期对着实体字段做合法性检查（列名、类型、参数匹配），写错即编译失败——这是 Room 与裸 SQLiteOpenHelper 的本质差别，错误从运行时提前到构建期。
2. **schema 导出**：`exportSchema = true` 时处理器把数据库结构导出为 JSON，供迁移校验与历史比对使用；不导出则编译期警告，且自动迁移失去依据。
3. **运行期形态**：运行时只有普通 Java/Kotlin 类在跑，没有反射查注解的开销——查询路径的成本等价于手写 SQLite 代码加上少量状态簿记。
4. **处理器配置**：按所用 Room 版本选择支持的注解处理方式。不要把某一版本的处理器支持范围推广到其他版本。

实体改动后需要重新构建。排查生成代码未更新时，先确认项目配置的处理器已运行并重新生成实现类。

依据：Android Developers《Add Room dependencies》与 Jetpack Room 发布说明（KSP 生成、Room 3.0 移除 KAPT）。

**Q2: [learning] Room 如何通知 LiveData 和 Flow 数据变化？**

靠 InvalidationTracker 的表级失效通知：Room 在建库时给监控的表安装失效追踪，事务提交后该表被标记失效，收集端（LiveData 或 Flow）收到通知后重新执行查询并把新结果投递出去——观察的是“表有没有变化”，不是“哪一行变了”。

机制与边界：

1. **粒度**：失效按表计算。DAO 查询声明自己读了哪些表，任何对其中一表的写操作都会让该查询失效重跑。同一事务里多次写同一表只触发一次通知。
2. **投递语义**：Flow 在重查后发射查询结果，不提供逐行变更 diff。需要比较变化时，可对前后结果计算差异。
3. **跨实例边界**：Room 2.6.1 默认不启用多实例失效。多个实例访问同一数据库文件时，可在各实例启用 `enableMultiInstanceInvalidation()`；内存数据库和不同数据库文件不能使用它相互同步。
4. **代价**：每次失效重跑整条查询。大结果集配合高频写入会造成重复全量查询，应缩小查询范围或在收集端做聚合。

排查“界面数据不刷新”时按此分层：确认查询声明了正确的表、写入走的是同一个 RoomDatabase 实例、多进程场景确认失效配置——三个检查点互不替代。

更新同一张表中不满足查询条件的行，观察查询是否重跑以及最终列表是否变化。表失效与结果内容改变是两件事。

依据：androidx.room 源码（InvalidationTracker）与 Jetpack 发布说明（多实例失效 API）。

## 第2节　异步访问与迁移

**Q3: [learning] suspend DAO 方法在哪个线程执行？**

suspend DAO 方法由 Room 内部的查询执行器调度，不在调用方线程、也不在主线程。事务用 `withTransaction { }` 挂起块或 @Transaction 注解表达，块内可以安全调用其他 suspend DAO 方法而共享同一个事务。

线程与事务规则：

1. **suspend 与 Flow 的线程**：suspend 查询被派发到 Room 的执行器（可用 `RoomDatabase.Builder.setQueryExecutor`/`setTransactionExecutor` 定制）；返回 Flow 的方法在 Flow 上下文执行查询，失效重查也走同一执行器。普通（非 suspend）DAO 方法不自动切线程，误在主线程调用仍会触发主线程 I/O 问题。
2. **withTransaction**：挂起块内的 DAO 调用参加该事务，成功结束后提交，异常或取消时回滚。Room 串行执行事务任务，但配置的事务执行器本身不要求必须是单线程执行器。
3. **@Transaction**：为需要原子性的 DAO 方法显式声明事务。涉及 @Relation 的多次查询若需一致快照，也应显式声明事务。
4. **边界**：withTransaction 内不要做网络请求或长时间计算——事务持有数据库锁并延长 WAL 帧写回，跨进程读端会观察到长事务。

依据：Android Developers《Access data using Room DAOs》（suspend/Flow 支持与 withTransaction 语义）。

**Q4: [learning] 迁移在机制层怎么被校验和执行？**

以 Room 2.6.1 为例，打开已有 Room 数据库时，Room 读取保存的 identity hash 并与生成代码中的期望值比较。升级时寻找已注册的迁移路径，执行迁移后验证结构。找不到路径时，默认抛异常，也可显式配置破坏性重建。

机制要素：

1. **identity hash**：已有 Room 元数据时，对比保存的哈希与代码期望值，不等同于每次打开都重新检查实际表结构。预置库没有 Room 元数据时，Room 会验证结构。
2. **Migration 路径**：`addMigrations` 注册的迁移可以跨越多个版本。Room 查找从当前版本到目标版本的路径；缺少路径时，是否抛错取决于破坏性迁移配置。
3. **autoMigration**：编译期使用迁移起点与终点的 schema 推导支持的结构变化。有歧义或无法自动处理的变更需要迁移规范或手写 Migration；自动迁移依赖导出的 schema。
4. **测试锚点**：MigrationTestHelper 可依据历史 schema 创建旧版本库、执行迁移并校验新结构。应保存历史 schema，覆盖用户可能升级的版本路径。

大表回填和破坏性重建的取舍见[应用数据库](../../03-系统服务/07-存储管理/03-应用数据库.md)。

依据：Android Developers《Migrate your Room database》与 autoMigration 文档。
