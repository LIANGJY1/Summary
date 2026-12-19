# Android 网络框架

> 学习资料：Connectivity 状态、默认网络、多网络绑定、DNS、策略路由、车机以太网与排查。VPN 见 [VPN](03-VPN.md)，多 APN 见 [多APN与虚拟网卡](../../07-AAOS/05-车载网络/02-多APN.md)。版本敏感结论以各题标明的 Android 版本和源码为准。

**Q1: [learning] 为什么应以 NetworkCallback 替代 NetworkInfo.isConnected()？**

`NetworkInfo.isConnected()` 随 `NetworkInfo` 在 API 29 废弃；它只描述单个旧式网络对象的连接状态，不能完整表达多网络的能力、默认网络和验证状态。应用应注册合适的 `ConnectivityManager.NetworkCallback`，按回调提供的 `Network` 与能力更新状态。`INTERNET` 表示网络配置为访问互联网，`VALIDATED` 表示系统验证成功；二者都不保证业务端点可达。依据：Android SDK `NetworkInfo`、`ConnectivityManager` 与 `NetworkCapabilities` API 参考。

**Q2: [learning] 默认网络怎么选出来？为什么连上新 Wi-Fi 会“自己切回去”？**

系统在满足请求条件的网络中选择默认网络，验证状态、用户选择、网络类型和系统策略都会影响结果。具体排序随 Android 版本和设备策略变化，不能套用固定加分公式。新 Wi-Fi 连接后尚未验证时，系统可能继续使用或切回已验证的蜂窝网络，是否切换仍取决于设备策略。

排查时核对目标网络能力，记录 `NetworkCallback` 的 available、capabilities 和 losing 事件，再检查进程或 socket 是否绑定了指定 Network。

**Q3: [learning] 应用怎么把流量固定到某个网络？有哪些“绑不住”的例外？**

进程级绑定影响当前进程之后创建的套接字和主机名解析；套接字级可用 `Network.bindSocket()`、该网络的 `SocketFactory` 或 `Network.openConnection()`。显式指定网络的套接字按其指定网络通信，不受进程绑定覆盖。`bindProcessToNetwork()` 不会自动绑定独立进程中的套接字；Android SDK 推荐优先使用单个 `Network` 的套接字工厂和解析方法，避免全进程副作用。依据：Android SDK `ConnectivityManager.bindProcessToNetwork()`、`Network` API 参考。

**Q4: [learning] Android 的 DNS 解析走哪条链路？Private DNS 是什么？**

应用通过 libcore/Bionic 调用系统 resolver，查询使用所属 `Network` 的 DNS 配置。Android 9 起的 Private DNS 有两种策略：自动模式会尝试加密解析，按系统策略回退；指定提供方主机名的严格模式要求 TLS 和主机名证书验证成功，失败时不回退明文。自定义 DNS 客户端不会自动继承系统 resolver 的策略。排查时核对 DNS 服务器、出口接口及返回地址；多 APN 场景还要确认查询使用了预期的 `Network`。依据：Android SDK `LinkProperties` API 对 Private DNS 模式的说明。

resolver 的代码与模块边界随版本演进；应用无需依赖其内部路径。Android 13 AAOS 源码树不含 Connectivity/DnsResolver 模块，不能据该树推断其内部实现。平台服务按网络配置 resolver；应用可针对特定 `Network` 解析，但没有公开的全局 DNS 管理权。

**Q5: [learning] DnsResolver 的 Looper、Executor 与 CancellationSignal 分别控制什么？query() 与 rawQuery() 的错误信息差别为什么重要？**

Android 17（API 37）新增 `DnsResolver(Context, Looper)`，由该 `Looper` 监视 resolver 文件描述符；同版本弃用 `getInstance()`。查询参数中的 `Executor` 决定回调执行位置，`CancellationSignal` 用于取消异步查询。传入明确的 `Network` 做解析会使用该网络的 DNS 配置。依据：Android SDK `DnsResolver`、`Network` API 参考。

错误信息差别影响诊断：`query()` 返回整理后的 `InetAddress` 列表，`DnsResolver.Callback` 能区分成功与 `DnsException`。`rawQuery()` 还提供 DNS rcode 与原始应答报文。而 `InetAddress` 与 OkHttp 常规路径把多种失败折叠成 `UnknownHostException`——不能从这一个异常反推 NXDOMAIN、SERVFAIL、超时还是本地策略拒绝。`FLAG_NO_CACHE_LOOKUP`、`FLAG_NO_CACHE_STORE`、`FLAG_NO_RETRY` 是诊断或特定协议用途：旁路缓存会增加延迟、流量与 resolver 压力，不适合为“更实时”长期全量开启。

**Q6: [learning] 切网后“域名已解析到新地址、请求却还在走旧链路”是怎么回事？系统怎么组织 DNS 缓存与配置？**

DNS 配置与缓存按网络隔离。Android 17 的 Connectivity 实现将 `LinkProperties` 中的 DNS 配置交给 `DnsManager`，再通过 `IDnsResolver` 配置对应 `netId` 的 resolver。AAOS 13 libcore 源码中，`Inet6AddressImpl` 的缓存键为主机名与 `netId`；系统可广播 `ACTION_CLEAR_DNS_CACHE`，由 ActivityManager 通知进程清理 Java 地址缓存。证据：Android 17 `packages/modules/Connectivity`；AAOS 13 `libcore/ojluni/.../Inet6AddressImpl.java`、`libcore/luni/.../AddressCache.java`、`ActivityManagerService.java`。

旧链路问题的根源通常不是 DNS 而是连接复用：清理 resolver 或 VM 缓存不会关闭 OkHttp 连接池里已建立的 socket，域名解析到新地址后，复用的旧连接仍发往旧网络。排查时回看 connect 事件、目标地址与 socket 绑定的 `Network`，而不是怀疑 DNS 污染。应用自定义缓存要遵循同一边界：只以 hostname 作 key 会让旧网络的地址在新网络继续使用，VPN 分流与企业域名尤其受影响。

**Q7: [learning] Android 的策略路由怎么组织？“一张网卡一个路由表”对应用意味着什么？**

Android 为每个网络维护独立路由表并用 `ip rule` 规则按 fwmark 把流量导到对应表（netd 执行，通用 Android/Linux 机制，官方与社区分析口径）：应用绑定 Network 后其 socket 被打上该网络的 mark，查对应表，从该网卡发出。未绑定的流量查默认表的默认网络。含义：`ip route` 直接看的“主表”不等于应用实际路由，分析车机多网卡路由必须按表+规则一起看。这也是 VPN、多 APN、双网口能共存的基础——各自治各自的路由表。

**Q8: [learning] 车机以太网在 Android 里是什么形态？与 Wi-Fi/蜂窝在框架里同权吗？**

以太网是 Connectivity 层的一等公民网络：以太网服务把它包装成带 `TRANSPORT_ETHERNET` 的 NetworkAgent 参与评分，车机常见“以太网优先于蜂窝”就是靠评分与能力配置实现（社区分析口径：Android 13 起以太网框架模块化重构并引入 Metric 评分体系，本地树无该模块源码）。对应用透明——它就是一个普通 Network，可用 NetworkRequest 按 TRANSPORT 请求。车载差异化在配置侧：静态 IP/DHCP、VLAN 与多口策略由 OEM 的以太网服务配置提供。

**Q9: [learning] 网络切换瞬间，旧网络上的套接字会怎样？应用该怎么写重连？**

默认网络切换影响之后创建的 socket 和 DNS 解析，不迁移已经建立的连接。旧网络被拆除或 socket 被策略关闭后，旧连接可能超时或重置；旧网络仍可用时，也可能在一段时间内继续工作。

应用应监听网络变化，按需要关闭旧网络的连接池并建立新连接。幂等请求可按策略重试，有副作用的请求须结合服务端幂等机制处理。绑定特定网络时，新 socket 可使用 `Network.bindSocket()` 或对应 SocketFactory，DNS 可使用 `Network.getAllByName()`。`onLosing()` 只是可选预告，不能把新网络的 `onAvailable()` 当成业务连接已恢复。

**Q10: [learning] dumpsys connectivity 排查网络问题先看什么？**

三段式读法（社区经验归纳）：先看默认网络与各网络清单（netId、transport、capabilities、验证状态），确认“系统认为谁可用”。再看 per-uid/per-pid 绑定与 NetworkRequest 登记，确认“应用实际挂在谁上”。最后对齐 netd 侧路由与 DNS 配置。配合 `dumpsys telephony.registry`（蜂窝数据状态）与抓包定位“框架认为通、实际不通”的分裂——这类分裂在车机多 APN 环境是高发问题。

**Q11: [learning] VALIDATED 探测是怎么做的？私网-only 环境永远“未验证”，应用该怎么判断可用性？**

系统使用配置的探测方式评估互联网连通性和认证门户。探测成功可标记 `NET_CAPABILITY_VALIDATED`，门户检测结果可提示用户认证；探测地址和流程随版本及设备配置变化。

只连接私网 APN 且无法访问互联网探测端点时，网络可能未验证，但私网业务仍可用。应用应以目标业务端点的实际请求结果判断业务可用性；反过来，系统验证成功也不能保证特定服务正常。

**Q12: [learning] 一条底层链路要怎么才能变成“框架可见的网络”？NetworkAgent 扮演什么角色？**

框架网络由 NetworkAgent 注册产生：链路提供方（Wi-Fi 服务、蜂窝 data 栈、以太网服务、VPN）创建 NetworkAgent，声明 capabilities、评分与底层 LinkProperties（地址/路由/DNS），系统据此把链路纳入评分与分发体系，并回调两侧的连通性验证结果（机制为官方与社区分析口径，ConnectivityService 不在本地树）。它解释了 02 册的两套绑定机制：Wi-Fi/蜂窝/以太网有 NetworkAgent 所以能用 `bindProcessToNetwork`，而裸 veth 没有——要让 veth 成为“框架网络”，正确路径是写一个 NetworkAgent 注册它（OEM 常这么做来统一管理车机以太网口），而不是让应用各自写套接字选项。

**Q13: [learning] 应用发出 NetworkRequest 之后，“网络”是怎么被拉起来的？**

请求并不直接驱动硬件：NetworkRequest 进入 ConnectivityService 后按 capabilities 匹配已注册的网络。若无人满足，系统把需求通知给对应的 NetworkFactory（Wi-Fi、蜂窝、以太网各持一个工厂），由工厂评估后创建 NetworkAgent 拉起链路（机制为官方与社区分析口径，源码不在本地树）。两个推论：蜂窝的 PDN 激活是“有请求才拉、无请求可放”的按需模型——车机私网 APN 没人请求就可能不激活，表现为“没流量时私网网卡消失”。factory 的评估逻辑在 OEM/模块实现里，“请求没回调”要先看有没有 factory 认领这类 capability，再查网络本身。

**Q14: [learning] netd 在网络管理面还管什么？带宽控制怎么实现？**

netd 是框架到内核的网络命令通道与守护：路由/规则下发、防火墙与带宽控制、网络共享的转发规则都经它落内核。带宽面按 per-uid 管理——黑白名单（限哪些应用可用计费网络）、配额触发后的整网限制、以及针对后台的 idle 归类（机制为官方与社区分析口径，netd 不在本地树。流量统计的 eBPF 见 05 册）。排查“某应用被限速/断网”的顺序：Connectivity 侧的 NetworkPolicy 状态（04 册 Q 分层）→ netd 的带宽规则 → 应用自身配置。三者中第二层在 `dumpsys netd` 类输出里核对，量产 user 版可能受限，要以可观测的替代（抓包看是否被丢）兜底。

**Q15: [learning] 按流量计费的网络，应用该怎么适配？“连着 Wi-Fi”为什么不可信？**

判定用 `ConnectivityManager.isActiveNetworkMetered()` 与网络能力中的计费语义，不能仅凭 Wi-Fi 或蜂窝类型推断。Wi-Fi 热点可能使用计费上游，实际标记由系统和网络配置决定。

自动更新、大文件预取等非紧急任务可要求非计费网络；用户主动发起的任务则应按产品策略提示费用或允许继续。长任务要监听网络能力变化并重新评估，不保证某次查询结果永久有效。

**Q16: [learning] Android 的系统代理体系怎么工作？为什么“设了代理抓不到包”？**

系统代理有两级：全局静态代理（每网络配置里的 host:port，Wi-Fi 详情页/以太网配置可设）与 PAC 自动代理（脚本按 URL 决定走哪个代理，由系统的 PacProxyService 托管执行——本地源码文件核对）。代理随**网络**走：换默认网络代理就换了，绑定到指定 Network 的流量用那张网络的代理配置。抓不到包的两大原因：走自定义 `Socket`/自有协议的应用不读系统代理（代理只在应用主动使用 `ProxySelector` 默认值时生效，OkHttp/HttpURLConnection 默认读，裸 socket 与很多 SDK 不读）。HTTPS 需要在代理上装信任证书否则只能看到 CONNECT 隧道。PAC 的坑：脚本执行失败或超时会退回直连，“代理时好时坏”先查 PAC 脚本可达性。TUN 型抓包（VPN 应用）比代理覆盖面完整，因为它在 IP 层截获（06 册取证口径）。

**Q17: [learning] 验证探测地址本身不可达会怎样？这个地址能改吗？**

探测地址不可达时，系统可能无法验证对应网络，即使业务专网端点可以访问。实际结果取决于探测配置、备用地址、网络能力和系统版本，不能推断所有网络都会未验证。排查时先核对设备实际使用的地址和对应网络上的探测结果。

探测地址属于系统网络配置，具体覆盖入口随系统版本和产品实现变化。应用没有通用权限修改它，应通过自身业务请求判断目标服务是否可达。

**Q18: [learning] 网络相关的系统权限阶梯是什么？OEM 应用为什么“改不动”网络设置？**

网络权限取决于目标 API 和系统版本：`INTERNET`、`ACCESS_NETWORK_STATE` 等支持普通网络访问与状态查询；修改系统网络设置的接口可能要求签名、特权权限或特定角色。即使持有普通权限，操作仍可能受到目标 SDK、用户授权和系统策略约束。

预装位置或平台签名不能单独证明所有相关权限已经授予。排查应核对具体 API 的权限与角色要求、应用实际授权状态和系统日志，再决定使用公开系统入口还是由具备相应权限的系统组件提供能力。

**Q19: [learning] Connectivity 属于 Mainline 模块，ConnectivityService 跑在哪个进程？网络验证卡住时是 system_server 在发 HTTP 探测吗？**

模块归属与进程归属不同。标准独立 NetworkStack 构建中，ConnectivityService 在 `system_server`，NetworkMonitor 由 NetworkStack 组件承载；AOSP 也提供进程内构建变体，因此不能把 `com.android.networkstack.process` 当作所有设备的固定进程名。验证探测由 NetworkStack 路径执行，不能仅凭探测卡住就断定 `system_server` 正在发 HTTP 请求。netd 则是执行网络、路由和 UID 网络策略配置的原生守护进程。依据：AOSP NetworkStack 独立与 InProcess manifest、Connectivity AIDL；设备构建配置可能不同。

**Q20: [learning] Android 的 INTERNET、VALIDATED 和 NOT_METERED 分别说明什么？**

三个能力分别描述网络用途、系统探测结果和计费属性。可用网络还可能被策略限制，应用能否访问具体端点要看请求结果。

1. **NET_CAPABILITY_INTERNET** 表示网络被配置为访问互联网。Wi-Fi 已关联、路由已建立时也可能无法访问公网。
2. **NET_CAPABILITY_VALIDATED** 表示系统最近一次互联网验证成功。可用它提示离线状态、延迟非紧急公网同步、标记监控数据。认证门户与企业专网可能未经验证，却能访问局部端点。系统探测成功后，业务端点也可能单独不可达。
3. **NET_CAPABILITY_NOT_METERED** 表示系统将网络视为非计量网络，可据此安排大文件传输。Wi-Fi 热点所用的上游可能按量计费，传输类型无法替代计费能力。

系统先注册 NetworkAgent，创建带 netId 和路由规则的原生网络，再将已连通的网络用于满足请求。onAvailable 表示网络满足注册条件。Data Saver、Doze、应用待机或 lockdown VPN 可以阻止某个 UID 使用它，具体状态由 onBlockedStatusChanged 提供。默认网络回调收到 onLost 时，旧网络可能仍保持物理连接。

**Q21: [learning] NetworkMonitor 验证失败会宣布 Wi-Fi 断开吗？PARTIAL_CONNECTIVITY 是普通应用能用的常量吗？**

不会。NetworkMonitor 是事件驱动的状态机（评估、探测、门户、Private DNS、已验证等状态），验证对象是互联网质量与门户状态，不是物理链路：探测失败按逐渐延长的退避策略重试，失败不产生“链路断开”的结论，物理断开由提供者与 Connectivity 管理，NetworkMonitor 中没有对应断网的 LOST 状态。探测 URL、并行策略与超时受资源配置、DeviceConfig 和模块版本影响，不能写成“验证固定 30 秒”。结果语义：VALIDATED 表示验证成功（部分不要求互联网验证的网络按规则跳过）。CAPTIVE_PORTAL 表示需先登录或确认。PARTIAL_CONNECTIVITY 表示组合探测得到有限连通。后者在 Android 17 仍是隐藏 SystemApi，普通 SDK 应用不能引用。稳妥做法是用 INTERNET + VALIDATED 判断通用可用性、可公开检查 CAPTIVE_PORTAL、其余未验证状态依赖业务请求结果并保留连接与读写超时——系统验证通过也不等于你的服务端健康。

**Q22: [learning] “Wi-Fi 60 分 + validated 40 分 = 100 分，比蜂窝 90 分高所以选 Wi-Fi”——这个打分模型对吗？系统实际怎么排序？**

不对。Android 17 源码明确 legacy int 只供测量与日志、不再参与网络排名（材料按 android-17.0.0_r1 核对。本模块源码不在本地 AAOS13 树，按材料锚点转写）。实际选择由 FullScore 的布尔策略位加 NetworkRanker 的有序筛选完成：先排除不满足 capabilities、transport、specifier、UID 要求的网络，再按 invincible offer、已连接 VPN、用户选择并接受未验证、已验证或被用户接受（含让位低质量 Wi-Fi 的兼容策略）、非 EXITING、同 transport 的 primary、Ethernet/Wi-Fi/Bluetooth/Cellular 的 transport 顺序、等价蜂窝中的 VCN、非等待替代状态逐级缩小候选，全部等价时保持当前 satisfier 以减少无意义切换。VPN 的 legacy int 101 只是历史兼容值，排序靠 TRANSPORT_VPN 策略位而非“继承底层分数”。非计费网络也不会直接获得数值加分。业务代码不应复制这套顺序：运营商配置、VPN 与后续版本都会改变结果，且 requestNetwork 之外的打分无公开 API。

**Q23: [learning] 怎样选择 ConnectivityManager 的网络回调，并避免同步查询产生的竞态？**

按观察范围和是否需要系统维持连接选择注册方式。收到回调后，以该次投递携带的 Network、capabilities 和 link properties 更新状态。同步查询会取调用瞬间的快照，在 onAvailable 或 onCapabilitiesChanged 中查询可能读到更新后的状态，导致较旧事件与较新属性被拼到一起。

1. **registerDefaultNetworkCallback** 观察本应用的默认网络。
2. **registerNetworkCallback** 被动观察所有匹配网络。只需要当前最佳匹配时可用 registerBestMatchingNetworkCallback（API 31 起）。
3. **requestNetwork** 要求系统按请求建立或维持网络，可能触发扫描或令数据链路保持活动，适合需要额外网络的短期任务。

Android 8.0 起，onAvailable 后会收到能力和链路属性回调；onBlockedStatusChanged 是 Android 10（API 29）起提供的回调。需要初始能力时，等 onCapabilitiesChanged 到达再发布状态。默认在应用的 Connectivity 线程串行分发，指定 Handler 后使用其 Looper。若应用把结果转交并发执行器，仍要按 Network 身份同步更新。同样是 Wi-Fi，断开重连也可能产生新的 Network，HTTPDNS 缓存和按网络绑定的套接字应保留这个身份。

网络观察需声明相应权限，例如 ACCESS_NETWORK_STATE。用完调用 unregisterNetworkCallback；复用进程级观察者可减少重复注册。Android 17 材料记录每 UID 的未注销请求与回调数量上限为 100，Android 13 应用也需配对释放。
