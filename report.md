# 验证报告：SIMHub Reader Agent for 1.1.4

**报告日期：2026-11-28**

**状态：目标方法自动化测试通过；项目发起者反馈实机部署成功；完整硬件并发验证尚未完成。**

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
