# SCSS 项目 AI 开发规范

## 1. 作用范围与工作方式

- 本规范适用于 `C:\Users\hp\javaProject\scss` 及其子目录。Git 仓库根目录为 `C:\Users\hp\javaProject`，同级 `demo11/` 属于其他项目。
- 默认在 `scss/` 下工作。修改仓库根配置、父目录或其他项目，需要任务明确覆盖相应范围。
- 按任务读取相关入口、实现、直接依赖和测试。例如，修改选课容量判断时，先看 `EnrollmentServiceImpl`、`CourseMapper` 和相关测试。只有调用关系或排查证据需要时才扩大范围。
- 用户指定“只读分析”时，只执行读取和分析。不得创建、修改或删除文件，不运行会写入 `target/` 的构建或测试，不启停服务、连接数据库、调用模型或改变 Git 状态。
- 以方法体、调用关系和执行结果为依据，区分源码已确认的实现、运行验证结果和待核实事项。

## 2. 技术栈与架构

- 构建以 `pom.xml` 和 Maven Wrapper 为准。当前项目使用 Java 21、Spring Boot 4.1.1、Spring MVC、MyBatis-Plus 3.5.18 和 MySQL 驱动。
- 认证使用 JJWT 0.12.5 和 BCrypt。课程查询使用 Spring Cache，项目声明了 Redis 依赖。AI 功能使用 Spring AI 2.0.0、OpenAI 模型 Starter 和 `ChatClient`。
- Java 根包为 `com.example.scss`，启动类为 `ScssApplication`。常规 HTTP 入口在 `controller/`，业务接口在 `service/`，实现在 `service/impl/`，数据访问在 `mapper/`。
- `entity/` 存放持久化实体，`dto/` 存放请求、响应和统计对象。`config/` 包含 MVC 拦截器等配置，`annotation/` 包含角色注解，`utils/` 包含 JWT 工具。
- AI Controller、Service 接口和实现均声明在 `com.example.scss.ai` 包，源码目录为 `src/main/java/com/example/scss/ai/`。Controller 包括 `AiChatController`、`AiCourseController` 和 `AiTestController`。服务接口为 `AiChatService`、`AiCourseService`，对应实现为 `AiChatServiceImpl`、`AiCourseServiceImpl`。
- 新增逻辑沿用相关模块的分层、DTO 和 `Result` 返回约定，优先复用已有服务和 Mapper。
- **升级依赖前必须分析兼容性和影响。** 核对目标版本对 Java、Spring Boot 的要求，以及父 POM、BOM 和传递依赖的版本约束。识别受影响的 API、配置项和业务调用，确定回归测试范围后再修改版本。避免在无关任务中顺带升级。

## 3. 核心业务与修改约束

| 模块 | 已确认的实现与修改要求 |
|---|---|
| 学生档案 | `StudentController` 和 `StudentServiceImpl` 处理档案维护与查询。保留管理接口的 `ADMIN` 限制，以及新增和更新时的学号重复检查。当前用户信息接口在 `SysUser.studentId` 有值时按该 ID 查询档案。涉及本人档案时，须处理 `studentId` 为空或档案不存在的情况。 |
| 课程管理 | `CourseServiceImpl` 提供列表、详情、分页和维护功能。列表与详情使用缓存，课程维护方法清理课程缓存。修改课程展示字段或已选人数时，检查相关写入路径及缓存可见性。 |
| 选课与退课 | `EnrollmentServiceImpl` 在选课时检查时间窗口、开课状态、重复选课、课表冲突和容量。选退课通过事务及 `CourseMapper.selectByIdForUpdate` 锁定目标课程行。修改时保持选课记录与已选人数一致，核对失败回滚路径。 |
| 学业与教务 | 现有接口涵盖课表、成绩、学分、学业进度、修读要求、管理员录分与统计。修改选课状态或成绩口径时，检查直接依赖这些数据的查询和统计。 |
| AI 问答与推荐 | `AiChatServiceImpl` 根据课表和候选课程组织问答。`AiCourseServiceImpl` 解析模型返回的 JSON，仅接受候选集内的课程 ID，去重后最多返回三门。修改提示词或输出格式时，同步检查解析、候选校验和异常处理。 |

## 4. 认证、权限与敏感数据

- `UserController` 提供注册、登录和刷新入口。公开注册由服务端设置 `STUDENT` 角色，注册方法未设置 `studentId`。禁止从公开注册请求接受管理角色。密码使用 BCrypt 编码，接口不得返回密码或密码摘要。
- 登录签发 Access Token 和 Refresh Token。业务接口仅接受 Access Token。刷新接口必须使用服务端配置的 **Refresh Token 专用验签密钥**验证签名，禁止与 Access Token 共用密钥或在验签失败时回退到 Access Token 密钥。要求 `exp` 存在且尚未过期，并检查令牌类型为 `REFRESH`、用户仍存在。任一条件失败时不得签发新令牌。当前刷新成功后仅签发新的 Access Token。
- `JwtUtil` 签发 Refresh Token 时写入到期时间，解析时使用 JJWT 的 `verifyWith(...)` 和 `parseSignedClaims(...)`。修改时保留经过验签的解析路径。禁止仅解码载荷后信任用户名或令牌类型。对缺少 `exp` 的令牌单独验证拒绝行为。
- `WebConfig` 全局注册 `JwtInterceptor`，当前放行 `/user/login`、`/user/register` 和 `/user/refresh`。新增路由时明确访问主体。需要角色约束的接口，在处理方法上使用 `@RequireRole`，当前拦截器读取方法级注解。
- 本人数据接口从认证后的请求属性取得身份。禁止仅凭客户端提交的 `studentId`、用户名或角色授权访问。保持拦截器认证失败返回 HTTP 401、角色不符返回 HTTP 403 的行为。
- 不读取、输出或提交 `.env`、真实密码、完整令牌、签名密钥、API Key 或私钥。排查配置时使用非敏感配置结构或脱敏示例。日志、测试数据、提交说明和模型提示词遵守同一规则。
- 发送给模型的学生数据限于完成功能所需的最小范围。将用户输入和模型输出视为不可信数据，保留服务端身份校验、课程候选过滤和结果校验。
- 连接真实数据库或 Redis、调用真实模型或启停服务前，确认操作在任务授权范围内且目标环境正确。
- **未经明确授权，禁止执行真实数据库初始化。** 此规则涵盖直接执行初始化脚本、导入种子数据，以及启动应用或运行测试间接触发初始化。`StudentAccountSeeder` 是受配置条件控制的启动组件，启用时可能写入账号数据。执行可能加载它的任务前，核对目标数据源和初始化开关。普通启动或测试授权不包含真实库初始化授权。

## 5. Git 操作边界

- 开始修改前，在 `scss/` 下执行 `git rev-parse --show-toplevel --show-prefix` 确认仓库根目录和当前前缀，再用 `git status --short --branch -- .` 查看 SCSS 内已有改动。
- 从仓库根目录检查 SCSS 时，显式限定路径，例如 `git status --short -- scss/` 和 `git diff -- scss/`。分支、提交和暂存区由整个仓库共享。
- 保留用户已有修改和未跟踪文件。只暂存任务涉及的明确文件，不在仓库根目录执行 `git add .` 或无路径限制的 `git add -A`。
- 提交前执行 `git diff --cached --name-only` 检查整个暂存区，再核对本次差异。若包含 `demo11/` 或其他任务文件，不直接提交，也不擅自取消他人的暂存。
- 仅在任务授权时提交、推送或切换分支。未经明确授权，不执行 `git reset --hard`、`git clean`、强制推送或覆盖工作区的批量还原。

## 6. 修改、测试与验收

- 修改前确认目标行为、调用入口和验收条件。保持改动集中，保留任务范围外的接口路径、请求字段、响应结构和业务行为。
- 优先运行能覆盖变更的最小测试。在 `scss/` 下使用 Maven Wrapper。确认测试环境和副作用后，可执行 `.\mvnw.cmd "-Dtest=测试类名" test`，将占位名称替换为实际测试类名。
- `ScssApplicationTests`、`RedisTest`、`UserServiceTest` 和 `PasswordConfigTest` 均使用 `@SpringBootTest`。运行前检查是否会触发启动组件、访问外部服务或写入数据。优先使用隔离环境、模拟依赖和虚构数据。
- 按改动选择验收场景：
  - **认证与权限**：检查允许角色、错误角色、缺失令牌、类型混用和本人数据访问边界。修改刷新逻辑时，覆盖有效令牌、签名无效、使用 Access Token 的签名密钥签发的 REFRESH 类型令牌、已过期、缺少 `exp` 和用户不存在，并确认失败响应不含新令牌。
  - **选课与退课**：检查正常选退课及受影响的边界，如重复选课、满额、冲突和窗口外请求。涉及并发时，验证选课记录、人数和回滚后的状态。
  - **课程缓存**：先查询建立缓存，再执行写操作，最后复查列表与详情。
  - **AI 功能**：优先模拟模型响应，覆盖有效结果、候选集外 ID、重复 ID、格式错误和模型调用失败。
- 完成后核对任务范围内的差异。交付时列出修改内容、已执行的检查及结果、未执行的验证和原因。只有实际运行通过的测试才记录为通过。

## 7. 已知验证边界

- 源码已确认双 Token 分工、方法级角色检查、选退课事务与课程行锁、课程查询缓存和 AI 推荐候选集校验。这些属于静态检查结果。
- `StudentAccountSeeder` 的条件初始化路径含有设置 `studentId` 的代码。公开注册账号后续是否绑定已有学生档案、通过何种流程绑定，仍待验证。排查时分别追踪公开注册和条件初始化两条路径。
- 选退课后缓存中的已选人数是否及时更新，仍需针对性验证。先复核当前写入与缓存失效路径，再判断是否需要修复。
- Spring AI 调用链和 DeepSeek 相关标识已在源码中确认。实际模型、服务地址、连通性，以及数据库、Redis 和完整测试套件的运行状态，以目标环境中的授权验证为准。
