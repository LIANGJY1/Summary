# 第 31 章　VPN

[上一章](02-蜂窝与无线.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-应用网络约束.md)

> 介绍 Android VPN 的数据路径、路由、应用范围、生命周期与诊断。车机多 APN 场景见 [多APN与虚拟网卡](../../07-AAOS/05-车载网络/02-多APN.md)。版本和用户范围差异在相关题中说明。

## 第1节　隧道与路由

**Q1: [learning] VpnService 如何转发 IP 包？**

`establish()` 返回的 `ParcelFileDescriptor` 关联 TUN 接口。系统按 Builder 路由把命中的 IP 包送给 VPN 服务，服务从文件描述符读取并处理数据包。Android 按用户/profile 管理 VPN；同一用户范围内的新 VPN 可替换当前 VPN，并通知旧服务撤销，不同用户的 VPN 状态相互隔离。依据：Android SDK `VpnService` 与 Android 多用户 VPN 文档。

**Q2: [learning] VPN 的地址、路由和 DNS 各控制什么？**

Builder 方法语义（VpnService.java 564–795 行核对）：`addAddress()` 给 tun 配 tun 侧地址。`addRoute()` 决定哪些目的网段进 VPN——**没 addRoute 的网段根本不会进 tun**，`addRoute(0.0.0.0, 0)` 才是全局接管。`addDnsServer()` 设置 VPN 内 DNS。`setMtu()` 定 tun 的 MTU。DNS 泄漏的经典成因：接管了业务网段但 DNS 服务器地址没进 addRoute（或用了系统默认 DNS），解析请求从物理网卡明文发出——既拿不到内网解析也暴露访问意图。配置完整性检查：业务网段、DNS 服务器网段、（IPv6 双栈时）v6 默认路由三样都要进路由。

**Q3: [learning] VPN 应用自己连服务器为什么必须 protect()？**

`protect()` 将指定套接字排除在 VPN 路由之外，供 VPN 自身连接隧道服务器，避免流量再次进入 TUN 形成回环。应在建立底层连接前调用；它不会自动保护后续新建套接字或独立 DNS 查询。使用连接池或网络库时，应确认隧道外连接经过可保护的套接字路径。依据：Android SDK `VpnService.protect()`。

**Q4: [learning] 分应用 VPN 怎么配？**

`addAllowedApplication()` 与 `addDisallowedApplication()` 不能同时使用。设置白名单后，仅列出的应用通过 VPN；设置黑名单后，列出的应用绕过 VPN；不设置则默认所有应用通过 VPN。白名单模式下，未列入的应用会像 VPN 未运行一样使用系统网络，因此系统下载服务的流量可能与应用内请求不同。包安装状态变化后应重新生成配置，不应把 UID 或包清单当作永久不变。依据：Android SDK `VpnService.Builder`。

## 第2节　策略与多网络

**Q5: [learning] always-on 与 lockdown 是什么？**

always-on：用户在设置里指定开机自动拉起的 VPN 应用，系统在启动时直接启动其 VpnService（无需用户点开应用）。VPN 服务默认支持 always-on，也可通过 `SERVICE_META_DATA_SUPPORTS_ALWAYS_ON` 显式声明不支持。lockdown（锁定模式）在 always-on 基础上加“VPN 不通就断网”：未建隧道期间禁止流量走底层网络，白名单经 `ALWAYS_ON_VPN_LOCKDOWN_WHITELIST`（Vpn.java:207 核对）管理豁免应用。对应用的要求：服务需支持系统后台启动并正确管理凭据。`onRevoke()` 表示 VPN 授权已撤销，服务应关闭隧道和文件描述符，后续启动遵循系统及用户授权状态。

**Q6: [learning] 平台 VPN 和自建 VpnService 怎么选？**

Android 11（API 30）起，平台提供 `VpnManager` 和 `Ikev2VpnProfile`，由系统内置 IKEv2/IPsec 实现管理配置和隧道。适用标准 IKEv2 且无需自定义数据面的场景；需要自定义隧道协议或包处理时才评估 `VpnService`，后者要自行实现数据转发和套接字生命周期。两种方案都受每个 Android 用户范围的 VPN 管理策略约束。依据：Android SDK `VpnManager`、`Ikev2VpnProfile` API。

用网络切换、隧道断连和服务重启分别验收路由与域名解析。显示已连接时还应确认目标业务流量经过预期网络。

**Q7: [learning] 车机上 VPN 与多 APN/多网卡怎么共存？**

VPN 本身被系统包装成一张“有 VPN transport 的网络”参与统一评分与策略路由（框架机制），与蜂窝/Wi-Fi/多 APN 的 veth 各占独立路由表，靠 mark+rule 分流：进 VPN 路由的流量从 tun 走，未接管的（如私网 APN 网段没进 VPN 路由）继续走原链路。

车机典型组合：TSP 私网业务走专网 APN 不进 VPN，公网业务进 VPN 隧道——配置时根据目标版本能力与所需网段设计拆分路由，再验证系统选网与专网策略。是否能直达专网还取决于用户、应用及 lockdown 配置。风险点：VPN 的 addRoute 若含 0.0.0.0/0 会连私网一起接管，车机上表现为私网业务断连。排查时在 分段排查前面加一段——“包是否被 tun 截走”。

## 第3节　诊断与配置

**Q8: [learning] VPN 应用的常见故障怎么按生命周期归位？**

按四个阶段对号：授权——首次运行必须 `prepare()` 弹用户授权，用户拒绝则 establish 失败（静默重试无意义，要引导设置页）。建立——检查用户授权、地址和参数，以及返回值与异常。新 VPN 可以替换同一用户范围内的旧 VPN，不能仅凭建立失败推断已被占用。**运行**——隧道断流表现为“应用全部超时”，先查底层网络是否可用（VPN 的 underlying network），再查 protect 是否遗漏（回环死循环的特征是完全无出口流量）。**被收走**——onRevoke 触发（用户撤销、被别的 VPN 抢占、always-on 切换）后必须停栈关 fd，重启策略要区分“用户主动撤销”（不重连）与“系统恢复”（always-on 场景等系统拉起）。线上监控抓 establish 成功率、tun 读写速率与底层网络切换事件三个信号。

**Q9: [learning] VPN 的配置存哪里、诊断看哪里？**

平台侧配置存储由 VpnProfileStore 承担（本地 AAOS13 源码文件核对），应用自研方案通常自己加密持久化 profile——凭据不能明文落盘。诊断三处：`dumpsys connectivity` 看 VPN 网络的 capabilities 与底层网络（underlying）指向。always-on 状态变化系统会发带 `CATEGORY_EVENT_ALWAYS_ON_STATE_CHANGED` 的通知事件（Vpn.java:776 核对），可据此做开机自启失败告警。抓包层面确认“包进 tun 没、出物理网卡没”两段。车机交付注意：VPN 配置随用户/系统用户走（AAOS 多用户下 headless system user 的 VPN 状态与前台用户隔离，多用户行为参考 OEM 册多用户篇），升级系统后 always-on 包名失效是常见回归点。

**Q10: [learning] VPN 隧道下“小包通、大包不通”——tun MTU 与分片黑洞怎么破？**

额外封装会使内层包超过外层路径 MTU；若路径 MTU 发现或 ICMP 错误报文被阻断，就可能出现小包可达、大包超时。可按隧道开销配置 `Builder.setMtu()`，并检查外层路径 MTU、分片策略与 ICMP 反馈。探测命令和权限依设备而异；按内层 MTU、隧道开销和外层 MTU 逐层核对。具体默认 MTU 应以目标 Android 版本及 VPN 实现为准。
