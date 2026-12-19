# SIMHub Reader Agent

> 面向 SIMHub NAS 1.1.4–1.1.7、2.0.0 和 2.0.2 的非官方实验性 Java Agent，通过 Docker 环境变量配置活动读卡器数量。

[English README](README_EN.md) · [技术分析（analysis.md）](analysis.md) · [测试报告（report.md）](report.md)

## 项目背景

SIMHub NAS 是一款支持 USB CCID 读卡器等设备的 SIM 卡管理服务。官方 1.1.4 版本的设备筛选逻辑采用固定的两台活动设备上限。在多 SIM 卡管理场景中，即使 Docker 已映射全部 USB 设备，更多读卡器仍可能等待名额。

本项目提供一个独立 Java Agent，在目标类加载时调整设备筛选方法中的容量常量，并通过自定义环境变量 `SIMHUB_MAX_READERS` 设置数量。项目仅包含独立插件源码及测试代码，不分发 SIMHub 原始 JAR、官方镜像或用户数据。

**非官方项目。** 本项目并非 SIMHub 开发者发布或背书的产品。请仅在获得相应授权、符合上游软件许可条款的环境中使用。插件不以修改授权验证为目的，也不提供或替代官方授权。

## 功能与兼容性

- 通过 `SIMHUB_MAX_READERS` 设置设备筛选容量，接受整数 2–16，默认 2。
- 使用 Gradle 启动脚本已有的 `SIMHUB_NAS_OPTS` 加载 Agent。
- 仅匹配指定类、方法签名及类文件 SHA-256，并检查指令替换数量。
- 保留原来的设备排序、活动设备优先保留及补位逻辑。
- 不覆盖官方 JAR，不需要修改原镜像；可通过移除 Agent 配置回退。
- 不读取 SIM 卡密钥、短信、数据库或网络流量。

| 项目 | 状态 |
| --- | --- |
| 上游版本 | SIMHub NAS 1.1.4–1.1.7、2.0.0 和 2.0.2（仅匹配已验证的类文件哈希） |
| Java | OpenJDK 21（已验证） |
| 部署方式 | Docker Compose / 群晖 Container Manager |
| 自动化测试 | 2、4、8、16 容量及无效值回退均通过 |
| 实机部署 | 项目发起者反馈成功；具体设备数及长期稳定性待补充 |

> 2–16 是 Agent 接受的参数范围，不代表官方承诺的硬件容量或已验证的实际并发数量。其他版本及架构尚未完成实机验证。

## 快速开始

### 1. 准备插件

按现有 SIMHub NAS 版本构建或下载对应的 Agent。GitHub 标签标识 Agent 的发行版本，JAR 文件名标识其构建目标。

- Docker 版 2.0.2 的 amd64 镜像为 `simhubkit/simhub:2.0.2`。从 2.0.0 升级时，请按下方命令构建并替换两个 Agent。旧版读卡器 Agent 无法调整容量，旧版白名单 Agent 会回退到原呼叫策略。[SIMHub 官方安装页](https://simhubkit.com/docker.html)
- SIMHub NAS 1.1.6 和 Docker 版 1.1.7 的已验证 amd64 构建沿用 `simhub-reader-agent-1.1.5.jar`。白名单使用 `sh build-call-allowlist.sh 1.1.6` 构建。
- SIMHub NAS 1.1.5 提供 `simhub-reader-agent-1.1.5.jar` 和 `simhub-call-allowlist-agent-1.1.5.jar`。[GitHub Release v1.1.0](https://github.com/jclime4p/simhub-nas-reader-agent/releases/tag/v1.1.0)
- SIMHub NAS 1.1.4 可下载 `simhub-reader-agent-1.1.4.jar`。[GitHub Release v1.0.0](https://github.com/jclime4p/simhub-nas-reader-agent/releases/tag/v1.0.0)

在 Docker 宿主机上，进入存放 Compose 文件的目录，创建插件目录：

```bash
mkdir -p patches
```

将对应版本的 Agent JAR 放入 `patches/` 目录。

### 2. 修改 Compose 配置

以下是适用于 x86-64 Linux 和群晖 NAS 的 2.0.2 示例，活动读卡器容量设为 4。`./data` 和 `./patches` 都相对于 Compose 文件所在的项目目录。

**已有 SIMHub 部署时，保留原有的 `/data` 挂载和 USB 配置。** 只需把 `./patches:/patches:ro` 和两个 Agent 环境变量加到现有服务。若 `SIMHUB_NAS_OPTS` 已有内容，将示例中的两个 JVM 参数追加到原有选项。修改前建议备份数据和 Compose 配置。

```yaml
services:
  simhub:
    image: simhubkit/simhub:2.0.2
    platform: linux/amd64
    pull_policy: missing
    restart: unless-stopped
    network_mode: host
    volumes:
      - ./data:/data
      - /dev/bus/usb:/dev/bus/usb
      - ./patches:/patches:ro
    device_cgroup_rules:
      - "c 189:* rmw"
    environment:
      TZ: "${TZ:-UTC}"
      SIMHUB_MAX_READERS: "4"
      SIMHUB_NAS_OPTS: >-
        --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
        -javaagent:/patches/simhub-reader-agent-2.0.2.jar
```

`SIMHUB_MAX_READERS` 设置 Agent 的筛选容量。上游启动脚本通过 `SIMHUB_NAS_OPTS` 传入 JVM 参数，分别开放 Agent 所用的 JDK 内部 ASM 包和加载 Agent。

建议从 4 开始验证，再按需增加数量。无需新增 `privileged: true`。USB 目录映射本身权限范围较大，请仅在可信主机上使用。

### 3. 重新创建容器

在群晖 Container Manager 中更新项目并重新部署，或在 Compose 文件所在目录执行：

```bash
docker compose up -d --force-recreate simhub
```

如果已有服务使用其他名称，请在部署和查看日志的命令中替换 `simhub`。

单纯 `docker restart` 不会将新环境变量和挂载写入现有容器。重新创建期间 SIMHub 服务及卡片连接会短暂中断。

### 4. 验证

```bash
docker compose logs --no-log-prefix simhub 2>&1 | grep -F '[simhub-reader-agent]'
```

预期输出（容量 4）：

```text
[simhub-reader-agent] Waiting for version-matched device selection class.
[simhub-reader-agent] Device selection capacity configured: 4
```

第二行表示目标类转换成功，而不是证明四台物理读卡器均已正常工作。请接入额外读卡器并在界面确认各设备状态，再分别测试 SIM 鉴权、IMS 注册及实际短信收发。

## 参数与故障排查

| 情况 | 行为或处理 |
| --- | --- |
| 变量未设置、为空或为 2 | 保留默认容量 2 |
| 变量为 3–16 的整数 | 对匹配的目标类应用对应容量 |
| 非整数、小于 2 或大于 16 | 输出 Invalid 日志并保留原始逻辑 |
| 目标类哈希不符 | 输出 `Skipping class with an unexpected hash` 并跳过该类 |
| 指令数量不符或转换内部异常 | 输出相应日志并保留原始类 |
| 仅出现 Waiting 日志 | 尚未确认目标类已转换；检查上游版本、类加载及启动日志 |
| JVM 启动失败 | 检查 JAR 挂载路径、Java 版本及启动参数；必要时立即回退 |
| 仍出现写死的上限 2 提示文字 | Agent 未修改上游提示文本，应以转换日志和实际活动设备状态为准 |

注意：Agent 的类转换失败回退机制不能覆盖 JVM 找不到 Agent JAR、Agent 无法初始化等启动错误。

## 个人号码呼叫白名单

独立的白名单 Agent 为指定的 SIMHub NAS 1.1.4–1.1.7、2.0.0 和 2.0.2 样本提供实验性个人号码外呼白名单。默认关闭。自用时在 Compose 的 `SIMHUB_CALL_ALLOWLIST` 填入最多三个完整的大陆手机号码，用英文逗号分隔。每日次数不限，同一时间只允许一通白名单呼叫，接通后默认 60 秒请求挂断。白名单 Agent 与读卡器 Agent 可独立构建或同时加载。

同时启用两个 Agent 时，将以下配置合并到服务已有的 `environment` 中。将 `+861XXXXXXXXXX` 替换为自己的完整号码。升级时直接替换旧的两行 `-javaagent`，保留原有的容量、白名单和其他 JVM 参数。

```yaml
environment:
  SIMHUB_MAX_READERS: "4"
  SIMHUB_NAS_OPTS: >-
    --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
    -javaagent:/patches/simhub-reader-agent-2.0.2.jar
    -javaagent:/patches/simhub-call-allowlist-agent-2.0.2.jar
  SIMHUB_CALL_ALLOWLIST: "+861XXXXXXXXXX"
```

重建容器后，检查日志中的 `Device selection capacity configured: 4`（数字应与配置一致）和 `2.0.2 adapter initialized`。若初始化失败，检查 JAR 版本、数据卷权限及 JVM 参数。自用模式首次启动时在数据卷中创建会话记录，签名凭证配置仍适用。将 `SIMHUB_CALL_ALLOWLIST_ENABLED` 设为 `false` 并重建容器可关闭白名单。

2.0.2 已通过模拟拨号和 JVM 类校验，实机通话和计费时长待验证。[2.0.2 测试报告](report.md#9-simhub-nas-202) · [安全说明](SECURITY.md)

后续升级时可通过启动日志确认白名单 Agent 能否复用。整包 SHA-256 变化时，Agent 会核对 NAS 拨号、VoWiFi、IMS 和 SIP 相关类的指纹。日志出现 `compatible 1.1.6 adapter initialized` 表示新版应用匹配已验证的 1.1.6 通话实现。指纹不匹配时，SIMHub 继续执行原有呼叫策略。

## 回退方法

从 Compose 中移除本项目新增的 `SIMHUB_MAX_READERS`、`-javaagent` 和对应 `--add-exports` 参数；如果 `SIMHUB_NAS_OPTS` 没有其他用途，可删除整个变量。再移除 `/patches` 挂载（可选），重新创建容器。

原应用 JAR 未被覆盖，因此无需恢复官方程序文件。若曾有超过两台活动设备，回退后上游仍按其原始容量选择设备；这不等于自动回退所有应用运行期间产生的数据变更。

## 从源码构建

在安装 JDK 21 的环境中运行：

```bash
sh build.sh 2.0.2
sh build-call-allowlist.sh 2.0.2
```

两个 JAR 生成在 `build/`。构建 1.1.4、1.1.5 或 2.0.0 时传入对应的版本。构建 1.1.6 和 1.1.7 的白名单 Agent 时传入 `1.1.6`。

源码使用 JDK 内部 ASM API，不需要额外下载 ASM 依赖，但此 API 不属于稳定的公共 Java API，不能假定未来的 JDK 版本仍兼容。

## 仓库结构

```text
.
├── README.md
├── README_EN.md
├── analysis.md
├── report.md
├── build.sh
├── src/
│   └── SimHubReaderAgent.java
├── tests/
│   └── SelectionTest.java
├── .gitattributes
└── .gitignore
```

## 反馈与维护

提交 Issue 时建议提供上游镜像版本、Java 版本、读卡器型号、设置数量、实际活动数量及脱敏后的 Agent 日志。请勿上传手机号、IMSI、ICCID、短信内容、授权信息、数据库、密钥或 TLS 证书私钥。

升级 SIMHub NAS 前请核对新版指纹和 Agent 兼容性。真实硬件容量和持续在线能力需在目标环境验证。

上游项目：[maow318/simhub-docker](https://github.com/maow318/simhub-docker)。独立插件源码的开源许可由本仓库维护者明确选择；上游软件仍适用其自身许可。本仓库不声明拥有上游软件的版权或再分发权。

## 致谢

感谢 SIMHub 作者 [maow318](https://github.com/maow318) 开发并维护 SIMHub NAS。
