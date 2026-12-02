# SIMHub NAS 1.1.4 个人号码呼叫白名单可行性分析

分析日期为 2026-12-01。范围为本仓库、指定的本地 JAR 和可访问的上游公开资料。

用户后续转述维护者认可单个本人号码外呼，并明确继续基于指定 JAR 的内部实现接入。新增适配层、构建和验证见第 10 节。第 1 至 8 节记录的是此前的分析和计划。

## 结论

**当前未找到 SIMHub NAS 1.1.4 官方支持的个人号码白名单接入路径。** 样本在 NAS 拨号服务和底层 VoWiFi 外呼中均执行大陆号码检查。内置 Web 控制台能看到通话状态并请求挂断，但其挂断请求对当前会话异步生效，缺少绑定指定会话和确认结束的公开契约。现有通话历史在结束时写入，也无法覆盖所有发起失败的请求。

独立 Agent 已完成原生类加载与模拟验证。自用部署可直接在 Compose 配置最多三个完整的大陆手机号码，签名模式使用凭证绑定的号码。两种方式均使用持久化状态。真实外呼及运营商计费尚未验证。

## 1. 样本与复核方法

| 项目 | 实际观察 |
| --- | --- |
| 本地文件 | `reference/simhub-nas-1.1.4.jar` |
| 大小 | 75,803,543 字节 |
| JAR SHA-256 | `8fe2350fae20539658b6d2c8785a0f18ffe2bc4f99a9266b54c31d7633b8879f`，与原分析一致 |
| 版本证据 | `javap` 和常量引用扫描在 NAS 版本输出分支（如 `ap.k(HttpExchange)`）中找到 `1.1.4`。Manifest 只有 `Manifest-Version: 1.0` |
| 归档结构 | `jar --list` 与 ZIP 枚举均有 2,457 项，其中 1,255 个 Class 文件。号码策略类的 Class 文件版本为 65.0 |
| 环境和工具 | Windows PowerShell `Get-FileHash`、Python 3.11 `zipfile` 和 Class 常量池及指令引用扫描，WSL Ubuntu 24.04 OpenJDK 21.0.13.1 `jar`、`javap` |

在 WSL 或其他 JDK 21 环境中可复核部分证据。Kotlin 注解和 SMAP 定位原始名称，指令及分支确认实际执行行为，Web 资源交叉验证界面所用的调用链。

```sh
sha256sum reference/simhub-nas-1.1.4.jar
jar --list --file reference/simhub-nas-1.1.4.jar
javap -classpath reference/simhub-nas-1.1.4.jar -v -p s.k.m
javap -classpath reference/simhub-nas-1.1.4.jar -c -p \
  'cc.forserein.simhub.nas.f$l' 's.p.g$m' cc.forserein.simhub.nas.ap
```

本轮只读访问本地 JAR。SHA-256 识别的是本地样本，镜像摘要与发布者签名未核对。原 JAR 未被 Git 跟踪，`.gitignore` 已加入显式的 `reference/`。

## 2. 现有读卡器 Agent

- `build.sh` 使用 JDK 内部 ASM 编译单一 Java 源文件，以 `Premain-Class: SimHubReaderAgent` 打包。现有 Docker 示例经 `SIMHUB_NAS_OPTS` 提供 `--add-exports` 与 `-javaagent`。
- `premain` 读取 `SIMHUB_MAX_READERS`，接受 2–16。缺省、空值、2 或非法值时直接返回。其余合法值注册类加载转换器。
- 转换器先匹配 `cc/forserein/simhub/nas/m`，再复核 Class SHA-256 `c9edef650c4df1ec966a5c07c05ec844f44a16754df0b9c8f02aef929aee12bc`。本轮对 ZIP 条目重新计算，结果吻合。兼容性判断依据是类指纹，标签或整个 JAR 的版本号没有进入 `premain` 判断。
- ASM 访问方法 `a(Collection, Collection): List`，要求恰有两条 `ICONST_2` 才将其替换为配置容量。JDK 21 反汇编也在偏移 46、78 观察到相应指令。类哈希、指令数量不符或转换异常时返回 `null`，JVM 保留原类。Agent 缺失等 JVM 启动故障仍可能导致应用启动失败。
- `SelectionTest.java` 以合成设备 ID 覆盖首次选取、保留活动设备并补位、设备移除、单设备及空集合等行为。历史报告记载 8 组 JVM 运行的 40 个断言通过，以及单独打包冒烟测试的 5 个断言通过。群晖部署可用来自使用者反馈。两项均为既有记录。[读卡器技术分析](analysis.md) · [既有测试报告](report.md)

读卡器转换的目标只涉及设备选择。白名单可以作为独立策略模块开发，保留现有入口、环境变量、类指纹检查和 Docker 部署。现阶段无需拆分或搬动读卡器源码。

## 3. 号码策略与错误返回

`s/k/m.class` 的 Kotlin Metadata 和 SMAP 指向 `cc.forserein.simhub.vowifi.calling.CallNumberPolicy` 与 `CallNumberPolicy.kt`。以下映射还有对应的指令证据。

| 主题 | 指令或资源观察 |
| --- | --- |
| 号码清理 | NAS 的 `f$l.invokeSuspend` 在判定前过滤空白、连字符和括号。策略的 `a(String): String` 执行 trim，保留 `Character.isDigit` 接受的字符和开头的 ASCII 加号。大陆判定另将全角加号转为 ASCII 加号。该处理允许清理宽松输入，并不保证 E.164 或号码所有权 |
| 大陆号码分类 | `a(String,String): boolean` 检查 `+86`、国际拨号前缀加 `86`，也包含裸 `86` 和 11 位本地手机形态的识别分支。国际前缀集合包括 `00`、`011`，并通过 `c(String)` 和 `d(String)` 加入 IMS 域名中 MCC 对应的前缀。因此 `+86` 和 `0086` 都可命中这一禁拨分类，结果本身仅是区域布尔值 |
| NAS 呼叫拒绝 | `f$l.invokeSuspend` 偏移 224 调用大陆判定，命中时以 `call_china_blocked` 本地化并提前返回。未命中时偏移 260 调用 `b(String): boolean`，后者用清理后的号码查固定紧急号码集合。命中时以 `nas_call_emergency_unsupported` 本地化并提前返回。HTTP 拨号处理器 `ap.g` 将这类非空错误文本映射为 409 |
| 底层 VoWiFi | `f$l$1` 调用 `s/p/g` 发起呼叫。`s/p/g$m.invokeSuspend` 偏移 73 再次检查大陆号码，命中返回空值，正常分支才调用 `s/k/P.c(String,double)` 构造 SIP INVITE。该证据覆盖所追踪的 NAS VoWiFi 路径 |
| 短信与地区错误 | `Q` 与 `s/i/d` 存在发送前的大陆目的号检查和 `nas_sms_china_blocked` 分支。`l`、`O`、`Q` 的部分短信或线路选择分支也通过大陆判定返回 `region_restricted`。因此共享号码判定影响的范围超出语音呼叫 |
| SIM 来源地区 | `s/i/d$e.D()` 调用 `s/k/q.a(String,String,String)` 做 SIM 来源判断。后者有大陆 MCC `460` 分支。NAS 和 VoWiFi 另有 `nas_sim_china_blocked` 分支。来源卡限制与目的号码限制是两项判断 |
| USSD 及可拨性 | `s/k/m.b(String,String)` 提取部分 USSD/MMI 语法中的目的字段，再调用大陆判定。`e(String)` 检查清理后至少三个数字。未在样本的策略调用类中找到这两个方法的生产调用。能确认模块 USSD 在 `nas/hw/A` 中有独立处理及校验分支，全部 USSD 入口的最终区域行为仍待验证 |

新设计将授权限定在单次语音外呼。紧急呼叫、短信、USSD、SIM 地区限制和软件许可继续由上游各自的策略判断。

## 4. 生命周期与可用控制

| 阶段 | 已确认的样本行为 |
| --- | --- |
| 拨号与振铃 | `static/app.js` 通过内置控制台提交 `calls/dial`。`ap.g` 的 `dial` 分支经 `ap$b` 进入拨号服务。`f$l$1` 建立 `dialing` 状态，`f.a(s/k/Q,s/p/g,Continuation)` 处理 `ringing` 和 `active` |
| 接通与显示 | `ap` 将通话状态和 `connectedAt` 序列化供控制台显示。`static/app.js` 在 `active` 下用 `Date.now() - connectedAt` 刷新时长。网页计时用于显示 |
| 通知 | `ap` 注册 `/api/events` 并返回 `text/event-stream`。`f.a(f$b)` 发布 `call` 通知。前端收到通知后刷新状态和通话记录，页面逻辑可合并刷新。样本未提供供第三方执行时限的事件投递、顺序、重放或恢复承诺 |
| 挂断与结束 | 控制台通过 `calls/hangup` 提交空对象，`ap.g` 偏移 636 调用无参 `f.n()`，启动挂断协程后即向 HTTP 调用者返回。协程再读取当前通话。若状态查询和挂断之间会话已更换，请求可能作用于另一个会话。结束处理 `f.e(String)` 记录结束时间，并有分支发布 `ended` |
| 历史记录 | `aj` 定义 `calls` 表和插入语句，记录呼入标志、开始、接通、结束等字段。`f.e(String)` 在已有会话的结束路径插入。能在会话建立前返回的号码策略拒绝和拨号失败不会由这条路径计入 |

**每日配额**可以在离线模块中用事务或等价的原子持久化实现。正式接入需要一个覆盖所有授权尝试的前置准入点，在信令发送前提交配额。依赖通话历史会漏记早期失败，也无法在并发时先占用名额。

**通话时限**需要上游服务端按会话约束。触发挂断的时间与通话实际结束的时间存在差异，HTTP 返回和网页计时都不足以证明已在 60 秒内断开。只有获得可确认的接通、按会话取消或挂断、结束确认和故障恢复能力，才能评估硬上限。接通时限与拨号、振铃超时应分别管理。

## 5. 官方支持调查与接入条件

- 上游 Docker 公共仓库提供部署资料与 Compose 示例，说明后端为专有软件，NAS 的受支持部署范围在中国大陆以外。公开的 1.1.2 说明也记载保留大陆号码呼叫与短信屏蔽。官网、公开部署资料和论坛公开说明中未找到个人号码例外、白名单环境变量或受支持的通话策略 SDK。公开 GitHub Release 页面也未取得针对 1.1.4 的接口说明。以上结论限于可访问的公开材料。[Docker 文档](https://github.com/maow318/simhub-docker#english) · [Compose](https://github.com/maow318/simhub-docker/blob/main/compose.yaml) · [SIMHub 官网](https://simhubkit.com/) · [官方论坛仓库](https://github.com/maow318/simhubforum)
- 在 JAR 的条目内容中搜索拟议的四个白名单配置键均无结果。对应用入口及其他直接 `System.getenv` 调用的检查找到数据目录、端口、日志和硬件等配置。本样本的应用类和相关归档条目未发现可归属于个人号码白名单的配置或插件注册点。内置控制台路由的存在只能证明这版界面使用了它们。
- 若上游接受提案，请其书面明确个人号码例外、适用地区、运营商条件与接入和分发范围。支持方式可以是上游实现，也可以是受支持的 SDK。若需要源码集成，应由上游提供获准访问的相关源码及变更范围。上游合理使用条款对反向工程和许可证规避有约束，并保留法律允许的例外。[SIMHub 服务条款第 9 节](https://simhubkit.com/terms.html)

上游提案可请求下列契约：

1. 由上游维护的语音准入点，覆盖已授权入口和底层传输，绑定同一个已验证目的号码与授权尝试。上游继续执行紧急号码、SIM 地区和许可检查。
2. 管理员登记和撤销授权、独立证明号码控制权及按上游要求确认本人归属的接口。验证状态应绑定安装实例、号码与授权主体，并可过期或撤销。
3. 支持在一次事务内预留每日额度的前置回调，提供稳定的尝试 ID 和幂等语义。明确转接、自动重试和故障恢复会如何处置。
4. 稳定的呼叫 ID、权威的接通时间、终态及查询能力。由服务端设置时限，支持指定会话的幂等取消、挂断及结束确认，并提供可离线模拟的测试环境。

## 6. 建议架构与行为

| 单元 | 建议职责 |
| --- | --- |
| 读卡器 Agent | 沿用当前 `src/SimHubReaderAgent.java` 和构建方式。保持独立配置、兼容校验与回退 |
| `callpolicy` | 独立模块负责配置校验、号码标准化、验证凭证、精确匹配、原子配额和脱敏审计。第一步只用假验证器、假时钟及测试存储 |
| 呼叫会话与上游适配 | 模拟层提供事件与控制接口，用于状态机和竞态测试。获准后才实现与受支持、版本化接口的适配，启动时验证所需能力。依赖缺失或故障时关闭白名单例外 |

| 环境变量 | 拟议默认值 | 语义 |
| --- | --- | --- |
| `SIMHUB_MAX_READERS` | `2` | 当前读卡器配置，合法范围 2–16 |
| `SIMHUB_CALL_ALLOWLIST_ENABLED` | `false` | 拟议模块开关 |
| `SIMHUB_CALL_ALLOWLIST` | 空 | 一个完整的本人中国大陆手机号码。配置值须与独立验证结果一致 |
| `SIMHUB_CALL_DAILY_LIMIT` | `3` | 拟议每日外呼尝试上限 |
| `SIMHUB_CALL_MAX_DURATION` | `60` | 拟议从接通起允许的通话时长，单位为秒 |

- **输入与授权。** 采用严格的 E.164 表示。只接受完整大陆手机号码的 `+86` 或 `0086` 形式，将后者归一到前者，再比较标准化后的完整号码。拒绝本地短号、国家码、通配符、正则表达式、号码段、分机、分隔符、Unicode 变体和其他歧义输入。默认关闭或名单为空时沿用上游策略。号码未验证、凭证过期或配置异常时拒绝授予例外，非名单号码依上游策略处理。[ITU‑T E.164](https://www.itu.int/rec/T-REC-E.164/en)
- **额度。** 建议按安装实例共享一个额度，覆盖该实例的所有起呼线路。以 UTC 自然日计数，按首次获准发送该次呼叫请求的日期归属。拨号前原子预留并持久化，失败、未接通和结果未知的尝试保留额度。持久化与进程间互斥共同防止并发超额。重启沿用原额度，可信时钟到达次日零点后才开启新额度。时钟回拨、状态损坏或写入失败时关闭例外。容器显示时区可继续使用 `TZ`。
- **时限。** 原型区分申请、拨号、振铃、接通、结束。每次授权只接受一通呼叫，禁止批量拨号，同一时间只允许一个获授权会话。接通后用单调时钟建立期限。到期对该会话执行幂等结束请求，并验证终态，正常结束时清理定时器。一旦事件断流、状态不可恢复或上游无法确认结束，停止发放新授权。只有上游能约束实际断开时间并通过故障测试才启用该能力。
- **审计。** 用独立前缀 `[simhub-call-allowlist]` 记录启用状态、额度和判断原因，号码用脱敏形式或以不含号码的内部标识关联。配置值、完整号码、SIM 标识、密钥和鉴权资料应避免进入新模块日志、异常与测试输出。上游通话历史包含完整目的字段的存储面也需由上游纳入隐私评审。

主要风险包括多个外呼入口的策略不一致、重试或时钟回拨导致重复计费、事件延迟导致超时或错误挂断、验证被撤销后继续生效，以及环境变量、服务日志或通话历史泄露号码。运营商是否将此类呼叫计为活跃度、本地法规适用性和实际费用均未验证。

## 7. 第一阶段测试计划与状态

| 层级 | 本轮状态及后续检查 |
| --- | --- |
| 静态分析 | 已完成样本哈希、归档、版本痕迹、关键号码策略、调用分支、应用内事件和公开接口调查 |
| 单元测试 | 待实现。覆盖默认关闭、空名单、未验证和撤销、经授权的精确匹配、`+86`/`0086` 等价、非名单、非法配置及号码格式。验证紧急号码、短信、USSD 和 SIM 地区路径继续执行上游策略 |
| 模拟测试 | 待实现。用假时钟和持久化存储验证第四次被拒、失败仍计数、并发占用、重启与 UTC 跨日、状态损坏和时钟回拨。模拟未接通、超时结束、手动挂断、重复或乱序事件、旧定时器、断线重连、挂断失败和错误会话。检查所有模拟日志 |
| 集成与兼容测试 | 待上游接口和测试环境。核实所有授权入口和底层路径、接口版本不兼容时回退、原有读卡器扩容回归及 Docker 重建后额度持久化。当前未重跑既有 `SelectionTest`，历史结果见原报告 |
| 物理设备测试 | 待授权。先验证合成环境，再按获准范围核实真实接通和断开、真实计费时长、费用及原有功能回归。本轮未运行 NAS、发起真实电话、发送短信、发送 USSD 或读取个人数据库及 SIM 密钥 |

## 8. 分阶段接入计划

1. 将第 5 节提案提交上游评审，优先确认是否允许例外，以及是否能在其服务端支持配额准入和实际通话时限。上游答复及接口文档仍待取得。
2. 按需在 `src/callpolicy/` 下开发独立离线策略。计划增加 `tests/PhoneNumberTest.java`、`tests/CallAllowlistTest.java`、`tests/CallRateLimitTest.java` 与 `tests/CallDurationTest.java`，用合成数据和模拟接口验证。不需要重构现有 Agent。适配层的源码位置和构建方式由获准的上游方案决定。
3. 获准并拿到受支持的接口后，在沙箱接入。通过兼容性、配额、故障恢复和时限测试后，再评估实机。只有实际功能开发和测试完成后，才更新 `README.md`、`README_EN.md`、`analysis.md`、`report.md`、`CHANGELOG.md` 与 `SECURITY.md`，并评估将其纳入 v1.1.0。

## 9. 离线原型

`src/callpolicy/` 提供号码标准化、授权判定、持久化配额及会话状态机。测试使用注入的号码验证结果、模拟挂断、可控 UTC 时间和单调时钟。四个拟议环境变量由测试传入的配置映射提供。原有 `build.sh` 仍只打包读卡器 Agent。上游评审材料见 [本人号码语音外呼白名单提案](proposal-call-allowlist.md)。

- 验证器按安装实例、账户及完整标准化号码查询验证结果。原型在写入配额前复核验证有效期和 UTC 日期。正式接入需由上游将验证结果与实际传输绑定。
- 每个安装实例用一个持久化目录记录每天消耗的名额、处理过的尝试 ID 和未确认结束的会话。持久化需要支持文件锁、原子替换和目录同步的文件系统。状态损坏、缺失或系统时间回拨时拒绝例外。重试携带原尝试 ID 与 UTC 日期，重复或已过期的尝试无法取得新授权。
- 原型在收到接通事件后用单调时间计时，由模拟驱动器调用 `CallSession.tick`。到期仅对该尝试提出挂断，确认同一尝试进入终态后才释放会话。断流、挂断失败或进程重启后发现未确认的会话时维持阻断，实际的会话恢复和定时调度由待定的上游接口提供。

在装有 JDK 21 的 Linux 或 WSL 环境中执行：

```sh
sh tests/run-call-allowlist.sh
```

WSL Ubuntu 24.04、OpenJDK 21.0.13.1 下，`PhoneNumberTest`、`CallAllowlistTest`、`CallRateLimitTest` 和 `CallDurationTest` 全部通过。配额测试另启动独立 JVM 验证跨进程文件锁、保留未结束会话和重开后保留已用配额。时长测试验证模拟的 60 秒挂断请求和单独的终态确认。原读卡器 Agent 从源码重新打包，八组 `SelectionTest` 共 40 个合成数据断言通过。正式接口集成、真实通话时限、运营商和物理设备测试仍待验证。

## 10. 1.1.4 独立 Agent 接入

独立 Agent 先核对原始 JAR 的 SHA-256，再核对三个修改目标类的指纹及插入位置。全部目标类成功链接方法并完成运行时初始化后，才接受已配置号码的外呼尝试。底层拨号只接收由该次 NAS 外呼传递的同一对象，再与原生通话 ID 及 SIP 事务绑定。共享号码策略类继续服务于原有短信、USSD 和其他功能。

SIP 收包观察由 VoWiFi 客户端在调用原生引擎时完成。拨号包装在 Kotlin 协程返回之后读自己的参数，SIP 引擎对象在构建呼叫请求之前采集。这样可以遵循原应用的 JVM 栈映射，避免在原方法已经丢弃局部变量后再次读取它们。

接通限时根据 VoWiFi 接通事件开始。拨号和振铃阶段也使用同样时长的独立超时。超时时按指定通话 ID 调用 1.1.4 的内部挂断逻辑。该版本会在发送 SIP 挂断请求前生成本地结束事件，因此 Agent 持续占用会话，直到收到本地终态，并观察到匹配的对端信令。对已建立会话，挂断回复还需匹配通话 ID、方法、CSeq 和 Via 分支。连接异常或超过 SIP 确认窗口后，保留未完成记录并拒绝继续授予例外。

### 自用 Compose 配置

用 JDK 21 执行 `sh build-call-allowlist.sh`，把生成的 Agent JAR 放进现有 `patches` 目录。将 JVM 参数追加到现有 `SIMHUB_NAS_OPTS`，保留读卡器 Agent 参数、现有数据和 USB 挂载。以下片段按默认的 `/data` 挂载展示。

```yaml
volumes:
  - ./data:/data
  - ./patches:/patches:ro
environment:
  SIMHUB_NAS_OPTS: >-
    --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
    -javaagent:/patches/simhub-call-allowlist-agent-1.1.4.jar
  SIMHUB_CALL_ALLOWLIST: "${SIMHUB_VERIFIED_OWN_PHONE:-}"
```

`SIMHUB_CALL_ALLOWLIST` 接受一到三个完整的大陆手机号码。用引号包住整串号码，多个号码用英文逗号分隔。每个号码以 `+86` 或 `0086` 开头，号码内部不留空格。重复号码、空条目或格式无效会使白名单回退到原策略。不填写号码时功能关闭，也可以设置 `SIMHUB_CALL_ALLOWLIST_ENABLED: "false"`。每日次数上限已移除，可以从旧配置中删除 `SIMHUB_CALL_DAILY_LIMIT`。同一时间只允许一通白名单呼叫，接通后默认 60 秒请求挂断。自用模式信任 Compose 管理员填写的号码，签名模式使用凭证绑定的一个号码。

首次启用时，Agent 在数据卷中建立 `call-allowlist` 目录与同级 `.call-allowlist.installation` 文件。默认数据卷路径为 `/data`，设置了 `SIMHUB_DATA` 时以该路径为准。显式配置 `SIMHUB_CALL_STATE_DIR` 时使用该配额目录。重建容器需复用原数据卷。

从此前的签名配置切换到自用时，从 Compose 的 `environment` 删除 `SIMHUB_CALL_VERIFICATION_KEY`、`SIMHUB_CALL_VERIFICATION_PROOF`、`SIMHUB_CALL_INSTALLATION_ID` 和 `SIMHUB_CALL_OWNER_ID`。如果旧部署已使用过显式会话状态目录，保留原 `SIMHUB_CALL_STATE_DIR` 及挂载，Agent 会沿用已记录的尝试和未确认结束的会话。新部署可使用默认的数据卷。

### 可选签名模式的构建和初始化

使用 JDK 21 构建。设置 `SIMHUB_CALL_INSTALLATION_UUID` 为本次安装的 UUID，并在后续部署中复用同一个值。配额目录应放在持久化卷内，每个安装实例只初始化一次。初始化时应先创建父目录，配额子目录由初始化命令创建。

```sh
sh build-call-allowlist.sh
mkdir -p ./call-state
java -jar build/simhub-call-allowlist-agent-1.1.4.jar \
  --init-quota ./call-state/quota "$SIMHUB_CALL_INSTALLATION_UUID"
```

### 签名模式的号码验证凭证

选择能独立核验号码控制权及归属的签发方。Agent 验证该签发方的 Ed25519 签名和有效期。公钥须为 X.509 SubjectPublicKeyInfo DER 文件，由管理者在可信渠道固定。签发方持有私钥，部署只需要公钥及签发的凭证。

凭证为下列七行 ASCII 文本，以 LF 分行并保留最后一个 LF。第七行是对前六行原始字节（含第六行末尾的 LF）的 Ed25519 签名，以标准 Base64 编码。号码必须为规范 `+86` 形式，时间使用 UTC ISO-8601。

```text
simhub-call-number-proof-v1
<installation-uuid>
<owner-uuid>
<verified-full-number>
<verified-at-utc>
<expires-at-utc>
<base64-ed25519-signature>
```

### 签名模式的 Docker 配置

把构建好的 Agent JAR 放到现有 `patches` 目录。以下片段增加白名单需要的挂载与环境变量。将两个 JVM 参数合并进现有 `SIMHUB_NAS_OPTS`，保留原有 Compose 的数据、USB 及读卡器 Agent 选项。

```yaml
volumes:
  - ./patches:/patches:ro
  - ./call-proof:/call-proof:ro
  - ./call-state:/call-state
environment:
  SIMHUB_NAS_OPTS: >-
    --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
    -javaagent:/patches/simhub-call-allowlist-agent-1.1.4.jar
  SIMHUB_CALL_ALLOWLIST_ENABLED: "false"
  SIMHUB_CALL_ALLOWLIST: "${SIMHUB_VERIFIED_OWN_PHONE:-}"
  SIMHUB_CALL_MAX_DURATION: "60"
  SIMHUB_CALL_INSTALLATION_ID: "${SIMHUB_CALL_INSTALLATION_UUID:-}"
  SIMHUB_CALL_OWNER_ID: "${SIMHUB_CALL_OWNER_UUID:-}"
  SIMHUB_CALL_STATE_DIR: "/call-state/quota"
  SIMHUB_CALL_VERIFICATION_KEY: "/call-proof/issuer.der"
  SIMHUB_CALL_VERIFICATION_PROOF: "/call-proof/number-proof.txt"
```

确认配额目录对容器运行用户可写、凭证与 UUID 匹配后，可在受控验证环境设置开关为 `true`。日志 `1.1.4 adapter initialized` 表示类适配器已加载。测试阶段只验证了本地调度、真实 Class 的加载和模拟 SIP 事务关联，真实运营商断开时间及计费时长仍待验证。

如需回退，将开关设为 `false`，或移除白名单的 `-javaagent` 参数，再重建容器。保留配额目录有助于后续验证重启行为。如果上次通话在进程停止时仍未确认结束，配额保持占用。当前实现不会凭重启自动释放这一记录。
