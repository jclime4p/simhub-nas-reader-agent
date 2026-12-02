# 技术分析：SIMHub NAS 1.1.4 活动设备容量

本文记录对指定上游构建的诊断过程与独立 Agent 的设计依据。内容仅适用于所分析的样本，不代表对所有上游版本、硬件或授权机制的结论。

## 1. 问题定位

原部署在群晖 NAS 上运行，使用 Docker Compose 将整个 USB 总线设备目录映射至容器：

```yaml
volumes:
  - /dev/bus/usb:/dev/bus/usb
device_cgroup_rules:
  - "c 189:* rmw"
```

Linux USB 字符设备主设备号为 189；`*` 代表所有次设备号，`rmw` 表示相应的设备访问权限。因此这段配置不包含两台设备的数量限制，但也不保证所有设备具有兼容驱动或可访问权限。

宿主机的 `lsusb` 输出识别了 SCR3512（`04d9:8008`）与 SCR Prime（`04d9:c001`）。容器未安装 `lsusb`，但 `ls -lR /dev/bus/usb` 能显示字符设备，运行日志也显示两条读卡器线路已完成 IMS 注册。由此可确认现有两台设备能够被应用使用；当时并没有第三台设备的完整 USB 枚举记录，不能单凭这些日志证明任意新增设备都能正常接入。

## 2. 镜像启动链与配置入口

镜像的入口为 `/opt/simhub-nas/bin/simhub-nas`。这是 Gradle 生成的 POSIX 启动脚本，使用 Java 21 运行 `cc.forserein.simhub.nas.MainKt`，应用 JAR 位于：

```text
/opt/simhub-nas/lib/simhub-nas-1.1.4.jar
```

启动脚本读取 `DEFAULT_JVM_OPTS`、`JAVA_OPTS`、`SIMHUB_NAS_OPTS` 并传递给 Java。镜像默认环境中有 `SIMHUB_DATA`、`SIMHUB_PORT`、`SIMHUB_HTTPS_PORT`、`SIMHUB_SING_BOX_BIN`、`JAVA_OPTS` 等，但未发现能直接调整所分析筛选方法容量的配置项。

`SIMHUB_NAS_OPTS` 提供了独立 Agent 的加载入口；它本身并不是读卡器数量配置。

## 3. 原始样本识别

| 项目 | 值 |
| --- | --- |
| 文件 | `simhub-nas-1.1.4.jar` |
| 大小 | 75,803,543 bytes |
| SHA-256 | `8fe2350fae20539658b6d2c8785a0f18ffe2bc4f99a9266b54c31d7633b8879f` |
| 目标类 | `cc.forserein.simhub.nas.m` |
| 目标 Class SHA-256 | `c9edef650c4df1ec966a5c07c05ec844f44a16754df0b9c8f02aef929aee12bc` |
| 方法名 | `a` |
| JVM descriptor | `(Ljava/util/Collection;Ljava/util/Collection;)Ljava/util/List;` |

哈希记录用于识别样本与复核兼容性，不意味着本项目分发该样本。上游类名经过混淆，即使版本号相同也不能假设目标类不变。

复核工具：JDK 21 `javap`、`unzip`、`sha256sum`。在合法取得上游样本的前提下，可以自行复核：

```bash
sha256sum simhub-nas-1.1.4.jar
unzip -p simhub-nas-1.1.4.jar cc/forserein/simhub/nas/m.class | sha256sum
javap -classpath simhub-nas-1.1.4.jar -c -p cc.forserein.simhub.nas.m
```

## 4. 筛选逻辑分析

目标方法的反汇编在偏移 46 和 78 均出现 `iconst_2`，分别用于已活动设备的保留上限和新增设备的剩余容量计算。它们向操作数栈压入整数 2，而不是从环境变量或 Java 系统属性读取数值。

行为可用以下概念性伪代码描述（为分析者的归纳，并非上游源代码）：

```text
available_set = set(available)
retained = sorted(set(active) ∩ available_set).take(capacity)
additional = sorted(available_set − set(retained)).take(capacity − size(retained))
return retained + additional
```

原始方法的 `capacity` 固定为 2。它优先保留仍存在的活动设备，并按排序结果补位。只修改其中一个容量常量可能使两部分逻辑不一致，因此插件必须将两处保持一致。

该方法处理的是设备标识集合，不直接操作 USB 读卡器。不能由此推断它控制所有其他设备类型、全部并发资源或所有授权检查。也不能由这两处常量推断上游不存在其他许可限制。

## 5. Agent 设计

```mermaid
flowchart TD
    A[Docker Compose 环境变量] --> B[上游 Gradle 启动脚本]
    B --> C[JVM premain]
    C --> D{容量参数有效且大于 2?}
    D -- 否 --> Z[保留原始类]
    D -- 是 --> E{类名及 SHA-256 匹配?}
    E -- 否 --> Z
    E -- 是 --> F{方法签名及替换计数符合预期?}
    F -- 否 --> Z
    F -- 是 --> G[加载调整后的目标类]
    G --> H[原有筛选逻辑使用新容量]
```

独立 Agent 源码位于 `src/SimHubReaderAgent.java`，通过 JAR manifest 的 `Premain-Class` 在 JVM 启动时注册 `ClassFileTransformer`。环境变量 `SIMHUB_MAX_READERS` 接受 2–16；缺省、空值或 2 均不注册转换器。无效输入同样保留原始行为。

当匹配的类加载时，转换器校验原始 Class SHA-256，使用 JDK 内部 ASM 访问指定方法，将该方法的两个 `ICONST_2` 指令替换为 `BIPUSH` 指令并压入配置容量；要求替换计数恰好为 2，否则放弃转换。方法签名、设备排序、保留与补位流程及其他方法不在该转换目标内。

运行期间调整的是 JVM 加载的类字节，不覆盖原始 JAR。当前 Agent 不对上游提示文字进行修改，也没有针对许可证校验模块的转换逻辑。以上仅是对本 Agent 行为的描述，不是对上游许可授权的判定。

## 6. 为什么不选其他方式

| 方案 | 评估 |
| --- | --- |
| 仅增加 USB 映射或设备权限 | 原部署已映射整个 USB 总线，不能改变目标方法的固定容量 |
| 仅设置自定义环境变量 | 原始方法并不读取该变量，需独立 Agent 才会生效 |
| 增加 JVM 堆内存 | 与目标方法容量无直接关系 |
| 多实例 | 需独立解决数据、端口、设备隔离和授权问题 |
| 官方提供容量配置 | 长期维护的优先选择，可减少版本适配及兼容性风险 |

本项目选择独立 Agent 是为了使现有部署改动少、便于回退。它不是官方支持的扩容方案。

## 7. 风险与维护边界

- 严格的目标 Class 哈希检查使不同构建默认不转换；不是对任意未知版本的自动适配。
- 运行时使用 JDK 内部 ASM，需要 `--add-exports`，未来 JDK 可能出现兼容性问题。
- 转换失败时返回 `null` 保留原始类；Agent 文件缺失、加载失败等 JVM 启动阶段问题可能直接导致服务启动失败。
- 设备筛选容量不等于真实并发容量。USB 供电、读卡器兼容性、代理端口、IMS 注册、短信、语音、重连及资源消耗仍需独立验证。
- 发布时应只包含有权分发的独立 Agent 源码、构建产物、测试和文档，不包含上游程序包或任何用户数据；使用及发布应符合相应许可与授权。

具体自动化用例和实机反馈边界见 [report.md](report.md)。

## 8. 个人号码外呼扩展

白名单采用独立 Agent 和构建入口。适配器核对指定 1.1.4 JAR 及目标类指纹，在 NAS 和 VoWiFi 外呼路径绑定同一次号码授权。配额和计时使用独立策略模块，挂断状态按通话 ID 和 SIP 事务确认。[白名单分析与部署](analysis-call-allowlist.md)
