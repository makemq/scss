# SCSS 课程缓存版本号一致性改造 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 五类课程写操作成功响应后，普通列表和详情立即反映该次提交或更新的已提交状态。

**Architecture:** MySQL 在业务事务中推进全局版本，单实例在提交后、返回成功前单调发布版本。Redis 按版本隔离列表与详情。故障时查 MySQL，启动和恢复时从 MySQL 确认版本。

**Tech Stack:** Java 21、Spring Boot、MyBatis-Plus、MySQL、Spring Data Redis、JUnit、Mockito、Maven Wrapper。

**Spec:** 项目需求基线见 [SCSS-PRD-V3.0.md](../../../../docs/product/SCSS-PRD-V3.0.md)。本计划对应 PRD 的 `PRD-CACHE-01`（课程写入成功后，后续开始的列表/详情查询不得读到旧版本）和验收项 `AC-23`。产品层需求与本计划的技术设计、任务步骤和测试条件共同构成本次实施依据；如技术计划与 PRD 的业务边界冲突，以已确认的 PRD 和用户后续明确决策为准。

## Global Constraints

- 单个 Spring Boot 实例，覆盖多用户并发和应用重启。保持现有 HTTP 路由、角色、响应结构和分页行为。
- 事务提交前开始的查询允许返回旧值。成功响应后开始的查询必须至少看到该次提交。容量判断以锁定后的 MySQL 课程记录为准。
- 五类写入与版本递增在同一事务。Redis 不可用时仍可提交并返回业务成功。当前版本命中时不查询 MySQL。
- 旧键物理删除不是恢复条件。缓存键有 TTL，允许后台回收。TTL 10 分钟和降级恢复探测间隔 5 秒仅为待验证的初始参数，结合基准调整，均不作为性能指标或恢复验收时限。不得升级依赖。
- 仅在后续实施授权后执行任务。Git 暂存、提交和切换分支另按 AGENTS.md 的授权边界执行。
- 测试命令从 SCSS 根目录执行。单元测试使用 Mockito 或内存替身，禁止加载完整应用。集成测试只加载明确注册的事务、Mapper 或 Redis 组件，使用专用本地一次性 MySQL 与 Redis，不继承应用默认数据源、Redis 或模型端点。
- 连接前由测试夹具拒绝非回环主机和非测试专用库名，例如前缀 `scss_cache_it_`。测试账号仅能访问专用库。Redis 使用专用实例和每次运行唯一前缀。缺少安全配置时，集成验证应明确失败，不能静默通过或回退到默认连接。
- 集成环境显式禁用 `app.seed-test-accounts` 和 `spring.sql.init.mode`，其中后者设为 `never`，并且不注册 `StudentAccountSeeder`。测试夹具只对专用库装载最小虚构数据。生产迁移由授权部署流程单独执行，应用启动不执行迁移脚本。
- 验证用 `-Dtest` 指定文件中的类名。现有 `ScssApplicationTests`、`RedisTest`、`UserServiceTest` 和 `PasswordConfigTest` 会加载完整应用，不能作为本计划的默认全量回归命令。

## 需求与验收追踪

| 层级 | 来源 | 本计划中的对应内容 |
| --- | --- | --- |
| 产品需求 | `docs/product/SCSS-PRD-V3.0.md` / `PRD-CACHE-01` | 课程写入成功后，后续开始的列表/详情查询不得读到旧版本。 |
| 产品验收 | `docs/product/SCSS-PRD-V3.0.md` / `AC-23` | 五类写操作成功后，列表和详情返回新提交状态；覆盖并发回填、Redis 故障与应用重启。 |
| 技术规范 | 本计划的 Global Constraints、Review Focus | 单实例一致性、MySQL 事务版本、Redis 故障降级、启动恢复和并发边界。 |
| 实施步骤 | Task 1–6 | 持久化版本、单实例协调、写事务、查询缓存、故障恢复、接口联调与性能基准。 |
| 测试证据 | 各 Task 的测试类与最终定向回归 | 只把实际执行并通过的测试记为通过；性能目标不预设未经测量的阈值。 |

**范围边界：** 本计划只实施课程缓存版本一致性，不修改产品 E-R 图，不改变既有 HTTP 路由、角色、请求/响应结构或分页行为；若实施中发现必须改变这些边界，先暂停并取得用户确认。

## Review Focus

1. Redis 超时的旧回填可能晚到。其版本键固定为发起时版本，不能污染新版本。任务 2。
2. 更新影响行数异常时不能留下已经递增的版本或孤立的选课记录。任务 3。
3. 并发写入的提交回调可能反序执行。发布结果必须保持单调。任务 2。
4. 恢复探测期间可能又发生一次写入或故障。过时的探测结果不能重新启用旧状态。任务 5。
5. 重启前旧键可长期存在。重启后的首个列表或详情必须以 MySQL 版本为准。任务 5。

---

## 文件与任务关系

Java 主目录为 `src/main/java/com/example/scss/`，测试目录为 `src/test/java/com/example/scss/`。下列新增路径是计划命名。SCSS 源码与资源中未发现现有 SQL 脚本或 Flyway/Liquibase 迁移入口。新迁移放在 `db/migrations/`，部署时显式执行。

| 任务 | 已有文件 | 新增文件 |
| --- | --- | --- |
| 1. 持久化版本 | 无 | `db/migrations/001-course-cache-version.sql`、`mapper/CourseCacheVersionMapper.java`、`cache/CourseCacheVersionStore.java`、`cache/CourseCacheVersionStoreMySqlTest.java` |
| 2. 单实例协调 | 无 | `cache/CourseCacheCoordinator.java`、`cache/CourseCacheCoordinatorTest.java` |
| 3. 写操作事务 | `service/impl/EnrollmentServiceImpl.java`、`service/impl/CourseServiceImpl.java`、`mapper/CourseMapper.java`（核对） | `cache/CourseCacheWriteTransaction.java`、`cache/CourseCacheWriteMySqlTest.java` |
| 4. 列表与详情切换 | `service/impl/CourseServiceImpl.java`、`service/impl/EnrollmentServiceImpl.java` | `cache/CourseQueryCache.java`、`cache/CourseQueryCacheTest.java` |
| 5. 故障与重启 | 无 | `cache/CourseCacheRecovery.java`、`cache/CourseCacheRecoveryTest.java`、`cache/CourseCacheRecoveryRedisTest.java` |
| 6. 联调与性能 | `controller/CourseController.java`、`controller/EnrollmentController.java`（核对） | `cache/CourseCacheConsistencyMySqlTest.java`、`cache/CourseCacheContentionPerformanceTest.java` |

依赖关系为 1 → 3，2 → 3，2 和 3 → 4，1、2 和 4 → 5，3 至 5 → 6。任务 1 和 2 可独立开发验证。任务 3 在缓存切换前保留现有失效路径，任务 4 一并完成读写切换。整套变更在任务 6 验收后作为一个版本发布。

### Task 1: MySQL 版本记录与迁移

**Files:** 新增迁移、Mapper、版本存储及 MySQL 测试，路径见文件表。

**Interfaces:** `CourseCacheVersionMapper.selectVersion(): Long`、`incrementVersion(): int`。存储层提供 `readCurrentVersion(): long` 和 `advanceInCurrentTransaction(): long`。原计划接口名 `readCommittedVersion` 改为 `readCurrentVersion`，读取遵循调用方事务和数据源的隔离语义，不指定 `READ COMMITTED`。在已有事务中可见该事务自身的写入，也可能受其快照限制。启动和恢复调用应使用新的读取上下文，避免继承业务写事务或旧快照。

- [ ] 先建立隔离夹具。连接参数和专用库必须显式提供。连接前校验回环地址、专用库名前缀 `scss_cache_it_` 和专用账号，缺项或不符立即失败。连接后、执行任何迁移或写入前，检查当前库、实际匹配的账号及其有效授权，包括角色。仅允许专用库权限，拒绝跨库或全局操作权限及授权转授。使用最小 Spring 测试上下文，不加载主应用，不注册 Seeder，并显式禁用 Seeder 和 SQL 自动初始化。不得回退到默认数据源。
- [ ] 写 `migrationIsRepeatableAndPreservesVersion`。断言初值为 0，递增到 1 后重跑迁移仍为 1。
- [ ] 写 `missingVersionRowRejectsRead` 和 `missingVersionRowRejectsAdvance`。缺行时直接调用 Mapper 的 `selectVersion()` 和通过存储层读取均应明确失败。递增影响零行也应失败。递增失败场景先在外层事务写入测试标记，让异常传出事务边界，再从新的独立事务确认标记已回滚、版本记录仍缺失。
- [ ] 写 `advanceRollsBackWithTransaction`。事务内观察版本由 0 变为 1，再抛出异常。外层事务结束后，在新的独立事务中断言版本为 0，业务测试标记未提交。
- [ ] 写 `advanceWithoutOuterTransactionIsRejected`。从 Spring 容器取得代理 Bean，在测试方法和调用线程均无事务的情况下调用，断言抛出 `IllegalTransactionStateException`。从新事务验证版本未变化。测试不得直接实例化存储组件或通过自调用触发此方法。
- [ ] 写 `concurrentIncrementsDoNotLoseUpdates`。两个线程各用独立连接和事务，通过闩锁同时进入递增路径，使用有界等待并确认都已提交。初值为 0 时，两次调用分别返回 1 和 2，排序后核对返回值。结束后在第三个独立事务读取最终版本，断言为 2。两个写事务不共享测试外层事务。
- [ ] 在隔离环境运行 `.\mvnw.cmd "-Dtest=CourseCacheVersionStoreMySqlTest" test`，记录预期 RED。
- [ ] 创建 InnoDB 单行表 `course_cache_version`，固定主键 1，非空有符号 `BIGINT` 版本初值 0。插入初始行时保留已存在行的版本值。获授权的部署流程在迁移前检查已有同名表的引擎、字段类型、非空约束及主键，并核对记录符合固定主键约定。结构有差异时停止，重复建表语句不能替代结构校验。完成获授权的迁移及版本行校验后再发布应用。
- [ ] Mapper 按固定主键读取，`selectVersion()` 必须确认恰好取得一条记录。可用 Mapper 默认方法包装单结果查询，缺行抛出明确异常，多结果由单结果映射拒绝，不用截断结果或默认值掩盖异常。原子递增要求影响行数为 1。存储组件经 Spring 事务代理调用 `advanceInCurrentTransaction()`，使用 `Propagation.MANDATORY` 并与业务 Mapper 共用数据源和事务管理器。在同一事务中读回递增后的值。
- [ ] 重跑上述命令，预期全部通过。核对 Surefire 报告的执行、失败和跳过数。任务提交点在验证通过后，仅在已获 Git 提交授权时提交。

### Task 2: 版本发布和旧查询隔离（高风险）

**Files:** 新增协调器及单元测试，路径见文件表。

**Interfaces:** `CourseCacheCoordinator.snapshot(): Snapshot`。快照包含 `long version`、`long epoch` 和 `boolean cacheEnabled`。提供 `publishCommitted(long): void`、`disableCache(): void`、`enableIfCurrent(Snapshot, long): boolean`、`tryRefill(Snapshot, Runnable): boolean`。

- [ ] 写 `latePublicationCannotDecreaseVersion`、`invalidatedSnapshotCannotRefill`、`oldRecoveryCannotEnableCache`。断言发布 42 再发布 41 时仍为 42，抓到 41 的回填回调执行次数为 0，发生新故障或版本变化后旧探测不能启用缓存。补充 `publishWhileDegradedKeepsCacheDisabled`，断言降级时发布 42 后版本为 42，列表和详情仍处于降级状态。用闩锁或显式顺序控制测试。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseCacheCoordinatorTest" test`，记录预期 RED。
- [ ] 实现默认禁用、单调发布和恢复代次。`publishCommitted` 只在已提交版本更大时推进版本，始终保留启用或降级状态。每次报告查询缓存故障都更新实例共享的故障代次，即使已经降级，或者故障来自旧查询。版本推进及故障代次变化都使此前恢复快照失效。只有 `enableIfCurrent` 可依据有效恢复探测重新启用缓存。复核及提交回填与版本切换使用同一短临界区，查 MySQL 的过程不持有该临界区。Redis 回填有有限超时，并始终使用查询发起时的版本键。协调器不得让 Redis 异常从提交回调冒出。
- [ ] 重跑上述命令，预期全部通过。通过后形成独立审查点，提交须已获授权。

### Task 3: 五类写操作与版本同事务（高风险）

**Files:** 新增事务协作类及 MySQL 测试。修改两个现有服务实现。现有 Mapper 的行锁和人数 SQL 作为回归核对对象。

**Interfaces:** `CourseCacheWriteTransaction.advanceVersionInTransactionAndRegisterAfterCommitPublication(): void`，消费任务 1、2 的接口。现有五个服务方法签名保持不变。

- [ ] 写 `fiveSuccessfulWritesAdvanceExactlyOnce`、`rejectedWritesDoNotAdvance`、`failedWriteRollsBackDataAndVersion`、`publishRunsOnlyAfterCommit`。在隔离 MySQL 上使用实际事务及 Spring 服务代理，分别断言五类写入的行状态和版本变化。覆盖重复选课、满额、无有效选课记录、课程不存在或不满足删除条件，以及版本推进前后注入失败的回滚。断言成功返回时已完成本地版本发布，原有降级状态保持。补充 `businessWritePrecedesVersionRowLock`，对五类入口在业务 Mapper 调用返回后、版本递增前使用闩锁暂停写事务，另一个独立事务用有界等待锁定并释放版本行，再放行写事务。断言没有先持有版本行锁，并检查同一事务内后续操作不再写入业务表。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseCacheWriteMySqlTest" test`，记录预期 RED。
- [ ] 给 `addCourse` 和 `updateCourse` 增加服务层事务。沿用删除和选退课事务。校验必须成功的选课记录写入行数和人数写入行数。五类路径统一锁序。先完成业务校验所需的锁定、业务行锁定和全部业务写入，再递增全局版本行。持有版本行锁后不得再锁定或修改业务行。`advanceVersionInTransactionAndRegisterAfterCommitPublication()` 在当前 MySQL 事务中执行递增并捕获版本，只注册发布回调。回调在事务提交成功后调用 `publishCommitted`，不递增数据库版本。回滚不发布。现有失效路径在任务 4 统一替换，测试用替身隔离它。
- [ ] 重跑上述命令，预期全部通过。确认现有容量校验、角色和接口语义未变，通过后形成独立审查点。

### Task 4: 普通列表、详情与版本化 Redis 缓存

**Files:** 新增查询缓存及单元测试。修改两个现有服务实现。

**Interfaces:** `CourseQueryCache.list(Supplier<List<Course>>): List<Course>`、`detail(Long, Supplier<Course>): Course`。消费协调器快照与安全回填接口，保持 `CourseService` 签名。

- [ ] 写 `hitDoesNotQueryMySql`、`missLoadsAndRefillsOwnVersion`、`oldListAndDetailCannotRefillAfterPublication`、`redisGetOrSetFailureDisablesListAndDetail`、`missingDetailKeepsExistingResult`。断言命中时 loader 调用次数 0。分别挂起列表和详情的旧 loader，发布新版本后放行，断言旧结果未写入且后续读新值。分别注入 GET 和 SET 异常，断言列表和详情均查询 MySQL，下一请求不再访问 Redis，直到有效恢复探测启用缓存。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseQueryCacheTest" test`，记录预期 RED。
- [ ] 使用独立 Redis 键前缀 `scss:courses:v<version>:`，后缀为 `list` 或 `detail:<id>`。显式使用有限 TTL，以 10 分钟为待验证初始值。列表保留空列表语义，详情不存在时直接返回现有结果。课程查询路径的 Redis GET、SET 等缓存操作抛出异常时，先调用 `disableCache()` 进入当前实例共享的课程缓存降级状态，记录异常。GET 失败的当前请求查 MySQL，SET 失败时可返回本次有效的查库结果。降级期间列表与详情都绕过 Redis 读取和回填。独立的旧键回收失败按任务 5 处理。移除这两条查询路径上的固定键注解、相关全区失效注解和选退课旧清理回调。分页保留原调用。
- [ ] 重跑上述命令，预期全部通过。复核成功写响应路径已无 Redis 清理调用，通过后形成独立审查点。

### Task 5: Redis 恢复、重启与后台回收（高风险）

**Files:** 新增恢复组件、单元测试、隔离 Redis 测试。

**Interfaces:** `CourseCacheRecovery.reconcile(): void`、`reclaimObsoleteKeys(): void`。使用任务 1 的持久版本、任务 2 的快照与代次、任务 4 的键空间。

- [ ] 写 `restartIgnoresOldKeysOnFirstRequest`、`recoveryProbeCannotOverrideNewWrite`、`recoveryProbeCannotOverrideNewFault`、`cleanupFailureDoesNotPreventRecovery`、`oldKeysExpireAndCleanupPreservesCurrentKeys`。分别让列表、详情成为模拟重启后的首笔查询。断言 Redis 尚未可用或版本尚未确认时查库，确认后读新版本键。两个竞态测试均用闩锁在探测已获取快照和探测结果、尚未尝试启用缓存时暂停。分别提交并发布更高版本、报告新的缓存故障（初始已经降级），然后放行旧探测。断言旧探测不能启用缓存，两处查询继续查 MySQL，重新探测确认后才恢复。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseCacheRecoveryTest,CourseCacheRecoveryRedisTest" test`，记录预期 RED。
- [ ] 应用初始保持查库。后台尝试在独立读事务读取 MySQL 版本并探测 Redis，原子确认探测快照的版本与故障代次仍有效、MySQL 版本未落后且 Redis 探测成功后，才启用缓存。失败记录异常，并按有界频率重试。降级检查间隔以 5 秒为待验证初始值。旧键采用 TTL 加独立的后台限量清理，按应用前缀和严格小于已确认版本的条件删除，避免全库扫描命令或全库清空。清理失败不阻塞恢复。
- [ ] 重跑上述命令，预期全部通过。确认 Redis 故障、重启及清理失败三条分支均已覆盖，通过后形成独立审查点。

### Task 6: 接口联调及全局记录性能基准（高风险）

**Files:** 新增一致性联调测试与性能测试。现有 Controller 仅核对路由和返回语义。

**Interfaces:** 通过现有 Controller 或最小 MVC 测试装配验证。`EnrollmentController` 类级 `/enrollment` 与方法注解组合为 `POST /enrollment/select/{courseId}`、`DELETE /enrollment/drop/{courseId}`。`CourseController` 类级 `/course` 与方法注解组合为 `POST /course/add`、`PUT /course/update`、`DELETE /course/{id}`、`GET /course/list`、`GET /course/{id}`、`GET /course/page`。

- [ ] 写 `successfulResponsePrecedesFreshListAndDetail`、`redisOutageDoesNotChangeWriteResponse`、`restartFirstQueryIsFresh`、`capacityUsesLockedCourseUnderConcurrency`。使用安全夹具、最小 MVC 装配及虚构角色身份。为五类写入预热列表和详情，检查响应后的查询。满额测试断言有效选课记录数和人数不越过容量。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseCacheConsistencyMySqlTest" test`。这些是联调验收测试，前置任务完成后应直接通过。有失败时先复现并定位，再回到所属任务补回归验证。
- [ ] 在 `CourseCacheContentionPerformanceTest` 增加同一门课与不同课程两组负载，比较 1、8、32 个并发写者，记录写入吞吐、事务 p50/p95/p99、版本行更新等待、缓存命中率、回源查询和 Redis 键数。隔离环境可用时采集 MySQL 锁等待证据。每组检查提交次数、版本增量、容量与查询正确性，记录硬件、样本量、Redis TTL 和恢复探测间隔。将两项初始参数与测得指标分别记录。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseCacheContentionPerformanceTest" test`。预期正确性断言通过并输出可复查基准，不设置未获批准的毫秒阈值。重点标记不同课程仍争抢同一版本行，以及写入频繁时整个缓存代次切换带来的回源。
- [ ] 运行 `.\mvnw.cmd "-Dtest=CourseCacheVersionStoreMySqlTest,CourseCacheCoordinatorTest,CourseCacheWriteMySqlTest,CourseQueryCacheTest,CourseCacheRecoveryTest,CourseCacheRecoveryRedisTest,CourseCacheConsistencyMySqlTest" test`。检查 Surefire 报告，要求指定类全部执行且无失败、无跳过。复核改动仅覆盖 SCSS 授权范围。通过后形成发布前审查点。
