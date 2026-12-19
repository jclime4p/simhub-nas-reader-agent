# SIMHub Reader Agent 与个人号码白名单验证报告

最新记录见 [SIMHub NAS 2.0.2](#9-simhub-nas-202)。第 1–8 节保留 1.1.4 的测试和实机反馈。

**1.1.4 初次验证于 2026-11-28 完成。** 目标方法自动化测试通过，项目发起者反馈实机部署成功。完整硬件并发验证尚未完成。

## 1. 验证目标与环境

确认原始样本的设备筛选容量为 2；加载 Agent 后，环境变量可使指定方法按配置选择设备，并保留活动设备优先、补位及移除不可用设备的原有行为；无效值不改变原始行为。

| 项目 | 测试环境 |
| --- | --- |
| 日期 | 2026-11-28 |
| 自动化测试 JVM | OpenJDK 21.0.12.1（Debian） |
| 测试 Kotlin 标准库 | 1.9.0（测试环境现有依赖） |
| 上游部署中的 Kotlin 标准库 | 2.4.10（启动脚本所列，非本轮测试所用版本） |
| 上游样本 | `simhub-nas-1.1.4.jar`，75,803,543 bytes |
| Agent 样本 | `simhub-reader-agent-1.1.4.jar`，4,768 bytes |
| 测试方式 | 反射调用原始 JAR 内实际目标方法，使用合成设备 ID；不启动完整 NAS 应用 |

原始上游 JAR SHA-256：

```text
8fe2350fae20539658b6d2c8785a0f18ffe2bc4f99a9266b54c31d7633b8879f
```

已测试 Agent 二进制 SHA-256：

```text
2cbb7b6ef4a73f1048792663dd11602983052e2030be83d97642327918821146
```

重新构建 Agent 时可能因 JDK、JAR manifest 或归档时间戳不同产生不同文件哈希。这一哈希只标识上述实际受测二进制。

## 2. 自动化测试结果

每组运行 5 个断言用例：空活动集合选取设备；保留可用活动设备并补位（含已移除设备）；只有一台设备可用；无设备可用；已有活动设备数量超过或达到容量。

| 编号 | 是否加载 Agent | `SIMHUB_MAX_READERS` | 预期容量 | 实际结果 | 断言 |
| --- | --- | --- | ---: | --- | ---: |
| T01 | 否 | — | 2 | PASS | 5/5 |
| T02 | 是 | 2 | 2 | PASS | 5/5 |
| T03 | 是 | 4 | 4 | PASS | 5/5 |
| T04 | 是 | 8 | 8 | PASS | 5/5 |
| T05 | 是 | 16 | 16 | PASS | 5/5 |
| T06 | 是 | 1 | 2（回退） | PASS | 5/5 |
| T07 | 是 | 17 | 2（回退） | PASS | 5/5 |
| T08 | 是 | invalid | 2（回退） | PASS | 5/5 |

**合计：8 组 JVM 运行、40 个断言用例全部通过。** 这是对目标方法的功能验证，不是 40 次真实读卡器测试，也不是对所有可能输入的穷举。

此外，本轮使用仓库内的 `build.sh` 重新构建 Agent，并对新产物运行容量 4 的独立打包冒烟测试，5 个断言均通过；该组不计入上述 40 个断言。

### 实际测试输出节选

```text
PASS: limit=2 (5 synthetic cases)
[simhub-reader-agent] Default capacity 2; no changes.
PASS: limit=2 (5 synthetic cases)
[simhub-reader-agent] Waiting for version-matched device selection class.
[simhub-reader-agent] Device selection capacity configured: 4
PASS: limit=4 (5 synthetic cases)
[simhub-reader-agent] Waiting for version-matched device selection class.
[simhub-reader-agent] Device selection capacity configured: 8
PASS: limit=8 (5 synthetic cases)
[simhub-reader-agent] Waiting for version-matched device selection class.
[simhub-reader-agent] Device selection capacity configured: 16
PASS: limit=16 (5 synthetic cases)
[simhub-reader-agent] Invalid SIMHUB_MAX_READERS; original limit retained.
PASS: limit=2 (5 synthetic cases)
```

最后两行对应任意一组本轮无效值测试；三组无效值均产生相同形式的输出。

## 3. 复现方法

准备 JDK 21、合法取得且哈希匹配的上游 JAR、Kotlin JVM 标准库 JAR，以及已经构建的独立 Agent。将下列路径改为本机实际位置。在仓库根目录执行（POSIX shell）：

```bash
sh build.sh
mkdir -p build/tests
javac -d build/tests tests/SelectionTest.java

UPSTREAM=/path/to/simhub-nas-1.1.4.jar
KOTLIN=/path/to/kotlin-stdlib.jar
AGENT=build/simhub-reader-agent-1.1.4.jar
CP="build/tests:$UPSTREAM:$KOTLIN"

java -cp "$CP" SelectionTest 2

for value in 2 4 8 16 1 17 invalid; do
  expected="$value"
  case "$value" in
    1|17|invalid) expected=2 ;;
  esac
  SIMHUB_MAX_READERS="$value" java \
    --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
    -javaagent:"$AGENT" \
    -cp "$CP" SelectionTest "$expected" || exit 1
done
```

测试源码包含在 `tests/SelectionTest.java` 中。它不连接真实 SIM 卡，不发送短信或网络注册请求，也不需要用户数据库。

## 4. 群晖实机反馈

项目发起者在本次部署会话中反馈插件可用（“可以了”）。未随反馈提供最终活动设备清单、数量截图、脱敏 Agent 日志、具体测试时长或每张卡的短信/通话结果。因此将其记录为**发起者报告的部署成功**，不将 4、8 或 16 台模拟容量结果升级为相同数量的实机并发结论。

| 验证项目 | 状态 |
| --- | --- |
| 原始群晖环境下两台读卡器被识别、完成 IMS 注册 | 原始日志支持（插件安装前） |
| Agent 部署可用 | 发起者反馈成功 |
| 扩容后的具体活动读卡器数量及型号 | 待补充 |
| 第三台及更多读卡器实际 SIM 鉴权 / IMS 注册 | 待补充详细实机记录 |
| 多卡短信收发及语音 | 未取得扩容后独立验证记录 |
| 多卡代理端口分配、热插拔、断线重连 | 待验证 |
| 24–72 小时持续运行及资源消耗 | 待验证 |
| 不匹配类文件哈希、异常字节码及转换异常 | 源码具有防护逻辑；本轮未注入异常验证 |
| 缺省或空环境变量、3/5 等其他合法值 | 源码支持；未在本轮单独测试 |
| 实机回退原版 | 回退步骤已记录，未取得回退实测记录 |

## 5. 建议追加的实机测试记录

如继续测试，可在不披露手机号、SIM 标识和授权信息的情况下补充：

| 日期 | 配置容量 | 物理设备数 | 活动设备数 | 短信收/发 | 重连/热插拔 | 持续时长 |
| --- | --- | --- | --- | --- | --- | --- |
| 待填写 | — | — | — | — | — | — |

建议每张卡实际发起一次测试短信（注意运营商收费），分别验证下行和上行，不仅依赖 IMS 注册成功。逐步增加设备数量，记录 USB 供电、CPU、内存及错误日志；确认可靠后再用于长期在线场景。

## 6. 结论

本轮测试证明：对于指定哈希的 SIMHub NAS 1.1.4 样本，已测试 Agent 能在 JDK 21 中修改目标设备筛选方法的容量，并使 4、8、16 的配置通过测试，原始容量与无效值回退也符合预期。发起者另行反馈了群晖部署成功。

尚不能据此保证指定数量的物理读卡器全部长期在线、正常收发短信或进行语音通话。也未验证其他上游版本、全部 JDK 构建或全部硬件组合。后续发布应保持实验性标识，并随新增实机证据更新报告。

## 7. 个人号码白名单 Agent 验证

2026-12-01 在 WSL Ubuntu 24.04 和 OpenJDK 21.0.13.1 下重新构建并验证。

| 层级 | 结果 |
| --- | --- |
| 号码、策略、配额与状态机 | 四组离线测试通过。包括精确匹配、撤销、并发、跨进程锁、UTC 跨日以及重启后保留配额 |
| 1.1.4 适配模拟 | 签名凭证、一次授权跨两层号码检查、按通话 ID 挂断请求以及 SIP 回复匹配通过。只观察到本地结束事件时仍占用会话 |
| 原始类加载 | 对真实 1.1.4 JAR 以 `-Xverify:all` 验证新 Agent 启动。使用原生 SIP 数据类构造合成响应验证解析。关闭开关、缺失样本或 JAR 指纹不符均保留原策略。测试主类独立于 NAS 主程序 |
| 自用配置 | 单号码环境变量启动成功，首次自动建立配额。同一数据目录的新 JVM 保留已用额度。原签名配置仍可加载，不完整签名配置安全回退。迁移检查保留旧计数，配额目录丢失时保留标记并拒绝重新初始化 |
| 读卡器回归 | 用生效与回退配置复跑原 `SelectionTest`，八组共 40 个合成数据断言通过。白名单关闭时两个 Agent 可同时加载 |
| 实机通话 | 用户报告修复版已使用 VOXI 接通配置的白名单号码。自动挂断、对端断开时间及运营商计费仍待验证 |

`sh tests/run-call-allowlist.sh` 执行离线套件。用 `SIMHUB_TEST_NATIVE_CLASSPATH` 指定原始 JAR 和 JVM 依赖，可追加原生类加载测试。本轮使用 Kotlin 标准库 2.2.21、Coroutines JVM 1.10.2 和 Kotlin Serialization Core 与 JSON JVM 1.9.0。构建和凭证格式见 [白名单技术分析](analysis-call-allowlist.md#10-114-独立-agent-接入)。

## 8. VoWiFi 注册时的 JVM 校验回归

2026-12-02 的群晖日志显示，Vodafone 线路收到 `200 OK REGISTER` 后遇到 `VerifyError: Bad local variable type`。使用旧白名单 JAR 在本地链接 SIP 引擎方法，复现了同一方法、指令位置和局部变量类型错误。原先的类加载测试未触发该方法的校验。日志还显示 CTExcel 线路在 IKE 阶段出现 SOCKS5 UDP 中继断开。

修复后，JDK 21 在 `-Xverify:all` 下成功链接原始 SIP 引擎和全部目标方法。原生测试分别把合成 SIP 请求及响应交给两条新包装路径，并核对原生引擎结果。离线策略、自用和签名模式、指纹回退均复测通过。同时启用两个 Agent 时，容量 16 的五个合成设备断言通过。本地测试未连接 SIM 或发起真实通话。

随后用户报告在群晖上使用 VOXI 拨打并接通配置的白名单号码。该反馈确认了实机接通，尚缺通话时限、双方断开时间及运营商计费记录。

## 9. SIMHub NAS 2.0.2

2026-12-19 使用 `simhubkit/simhub:2.0.2` 的 `linux/amd64` 应用 JAR 和依赖，在 OpenJDK 21 下运行离线测试和 JVM 类校验。测试未连接物理读卡器或 SIM 卡，尚未验证运营商实拨、挂断时间和计费。

| 场景 | 结果 |
| --- | --- |
| 原有 2.0.0 Agent | 配置 16 时仍只能选中 2 个读卡器。通话相关类指纹不匹配，白名单未启用 |
| 2.0.2 读卡器 Agent | 容量 2、3、4、8、16 均符合预期。输入 17 或非数字时保留默认容量 2 |
| 设备排序 | 优先保留可用的活动设备，补位时本地读卡器优先于远程读卡器 |
| 2.0.2 白名单 Agent | 自用和签名模式均通过。重新打包后可复用适配器，通话类变化时回退到原呼叫策略 |
| 同一 JVM 加载两个 Agent | `-Xverify:all` 校验通过。能选中 16 个模拟读卡器，3 个白名单号码依次通过模拟审批，名单外号码沿用原呼叫策略 |

### 复现单项测试

在仓库根目录使用 JDK 21 运行以下命令。将 `NAS_LIB` 设为本地提取的 2.0.2 应用及依赖 JAR 所在目录。

```sh
export NAS_LIB=/path/to/simhub-nas/lib
sh build.sh 2.0.2
mkdir -p build/tests
javac -d build/tests tests/SelectionTest.java
SIMHUB_MAX_READERS=16 java -Xverify:all \
  --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
  -javaagent:build/simhub-reader-agent-2.0.2.jar \
  -cp "build/tests:$NAS_LIB/*" SelectionTest 16 cc.forserein.simhub.nas.n --local-first

SIMHUB_TEST_NATIVE_CLASSPATH="$NAS_LIB/*" SIMHUB_TEST_NAS_VERSION=2.0.2 \
  sh tests/run-call-allowlist.sh
```
