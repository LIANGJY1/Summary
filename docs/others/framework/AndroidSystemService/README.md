# Android SystemService 原理与框架全链路深度剖析

> **面向 Android / AAOS 系统与应用开发者的 SystemService 一体化深度教程（9 篇正文 `00`–`08`，平铺目录，紧凑高密，由浅入深）**
> 本系列以日常最常见的一行代码 `mAm = mContext.getSystemService(ActivityManager.class);` 为引子与贯穿标本，自上而下打通 **四维服务版图、客户端发现面（`Context` 路由 + `SystemServiceRegistry` + `ServiceManager` + `PropertyInvalidatedCache`）、服务端基座（`SystemService` 契约 + `SystemServiceManager` + `SystemServer` 四波装配 + BootPhase 拓扑）、进程内协同与并发治理（`LocalServices` + 共享线程族 + 锁纪律）、四重安全鉴权与 `Watchdog`/`dumpsys` 高可用守护、AOSP 自定义系统服务全流程与 AAOS `CarService` 车机双轨对照、以及线上故障排障与面试闭环**。全部对照本地 **AAOS 13**（`AAOS13_study` / `AAOS13`）真实源码逐行核验，并配 **7 张高清 PNG 原理图 + 多幅 Mermaid 状态机与时序图**。

![Android SystemService 原理与框架全链路五模块 9 篇演进路线图](images/00-series-roadmap.png)

---

## 目录（`00`–`08`，平铺紧凑结构）

### 模块一：全景、客户端发现与 IPC 缓存（`00`–`02`）

0. [00. 全景与架构：从 `getSystemService` 引子到 Android 系统服务四维版图](00-全景与架构.md)
   - 从 `mAm = mContext.getSystemService(ActivityManager.class)` 切入四大世界；彻底厘清 6 组最易混淆概念（`Manager` vs `Service`、`SystemService` 基类 vs 四大组件 `Service`、`ServiceManager` vs `SystemServiceManager`、`LocalServices` vs Binder 具名服务）；Java / Native / APEX(Mainline) / HAL 四维版图与 `system_server` 定位演进。
1. [01. 客户端发现面：`Context` 路由、`SystemServiceRegistry` 注册表与 Fetcher 并发缓存](01-客户端发现与缓存.md)
   - `Context.getSystemService(Class<T>)` `final` 二次委托、`Activity`/`ContextThemeWrapper` 截胡（`WINDOW`/`SEARCH`/`LAYOUT_INFLATER`）、五档 `mContextType` 与 `StrictMode` 审计、`PackageManager` 例外；`SystemServiceRegistry` 三张只读 `ArrayMap`、Mainline `registerContextAwareService`/`registerStaticService` 钩子与定长槽位数组；`CachedServiceFetcher` 无锁四态闸门与 `StaticServiceFetcher` 剖析；**源码实证辟谣 `ActivityManager` 真实注册策略**与隐蔽 `Context` 泄漏。
2. [02. 跨进程桥梁与缓存：`ServiceManager` 客户端门面、句柄去重与 `PropertyInvalidatedCache`](02-ServiceManager与PIC.md)
   - `ServiceManager.java` 查询四态（`getService`/`getServiceOrThrow`/`checkService`/`waitForDeclaredService`）、`ActivityThread.bindApplication` 启动期 `initServiceCache()` 预灌 `sCache` 与未命中不回填真相；`Singleton<T>` 懒加载、`Stub.asInterface()` 同进程短路与 `BinderProxy` 句柄唯一性；Native `ServiceManagerShim` 等待语义；现代高性能 **`PropertyInvalidatedCache`**（基于 `SystemProperties` 共享内存版本号的零 IPC 缓存与失效广播源码）。

### 模块二：服务端基座、启动拓扑与并发治理（`03`–`04`）

3. [03. 服务端基座与装配：`SystemService` 生命周期、`SystemServiceManager` 与 `SystemServer` 四波启动](03-服务端基座与启动.md)
   - `SystemService` 两段式契约（构造 + `onStart()` + 10 个 `onBootPhase()` + 多用户全周期钩子）、`publishBinderService()` vs `publishLocalService()`、`Lifecycle` 薄壳桥接；`SystemServiceManager` 反射构造与相位分发源码；`SystemServer.run()` 四波装配（Bootstrap → Core → Other → Apex）、BootPhase 依赖拓扑（100→480→500→520→550→600→1000）破解循环依赖、`SystemServerInitThreadPool` 并行加速。
4. [04. 进程内协同与并发治理：`LocalServices` 总线、共享线程族与锁纪律](04-LocalServices与并发.md)
   - `LocalServices`（`ArrayMap<Class<?>, Object>`）设计哲学与为何 `system_server` 内部服务互调不走 Binder；`ServiceThread` 模板与 6 大共享线程（`FgThread`/`IoThread`/`UiThread`/`DisplayThread`/`AnimationThread`/`BackgroundThread`）优先级、StrictMode 防线与误用阻塞事故；`AMS.mGlobalLock`/`WMS.mGlobalLock` 锁层次演进与防死锁四大铁律。

### 模块三：标本端到端贯通（`05`）

5. [05. 标本贯通：以 `ActivityManager` 与 `AMS` 走完 SystemService 完整一生](05-ActivityManager贯通.md)
   - 将引子 `mAm = mContext.getSystemService(ActivityManager.class);` 到业务调用 `mAm.getRunningAppProcesses()` 彻底闭环：串联服务端 `AMS.Lifecycle` 启动与双通道发布（`ServiceManager.addService("activity")` + `LocalServices.addService(ActivityManagerInternal)`）、客户端门面按 `Context` 缓存与底层 `IActivityManagerSingleton` 进程单例、以及 App 跨进程 RPC vs `system_server` 同进程短路两条完整执行轨迹。

### 模块四：安全防线、高可用守护与实战特化（`06`–`07`）

6. [06. 安全边界与高可用保障：四重鉴权、`Watchdog` 守护、`dumpsys` 与崩溃恢复](06-安全与Watchdog.md)
   - 四重安检链：内核不可伪造 `CallingUid/Pid` + SELinux `canFind` → `enforceCallingPermission` vs `enforceCallingOrSelfPermission` 与 `@EnforcePermission` → `AppOpsManager` 动态控制 → `clearCallingIdentity`/`restoreCallingIdentity`/`withCleanCallingIdentity` 防提权红线；`Watchdog` 双轨巡检（`Monitor` 测锁 + `HandlerChecker` 测 Looper）、30s/60s 四态判定、抓栈自杀与 `Zygote` 联锁重启；`dumpsys` 优先级协议、`cmd` `ShellCommand` 交互框架与客户端 `DeathRecipient` 重建。
7. [07. 工程实战与车机特化：AOSP 新增系统服务全流程与 AAOS `CarService` 体系对照](07-新增服务与CarService.md)
   - AOSP 13 从零新增一个标准 Java 系统服务 7 步落地清单（AIDL → `SystemService` 服务端 → `SystemServer` 装配 → `Manager` + `SystemServiceRegistry` → `Context` 常量 → SELinux `service.te`/`service_contexts` → API 校验）；AAOS 车机特化深度对照：`CarServiceHelperService`（相位 550 轻桥接）→ 独立进程 `com.android.car`（`CarService` + `ICar` 聚合 30+ 车控子服务）→ `Car.createCar()`，讲透为何 AAOS 不把车机业务塞进 `system_server`。

### 模块五：工程排障与面试闭环（`08`）

8. [08. 线上排障手册、知识图谱与高频面试题库全集](08-排障图谱与面试.md)
   - 五大高频线上故障定位实录（开机卡 BootPhase、`Watchdog` 60s 死锁、`ServiceNotFoundException`/SELinux `avc: denied`、`SecurityException` 身份泄漏、`system_server` 共享线程卡死）与命令行诊断工具箱；SystemService 全栈知识图谱一页速查总表；20 道按模块分组的资深 Android Framework / AAOS 面试深挖连环问。

---

## 源码基准与关联系列

- **核心源码基准**：本地 **AAOS 13 批注学习树**（`/home/liang/Project/MyProject/AAOS13_study/`：`frameworks/base/core/java/android/app/`、`frameworks/base/core/java/android/os/`、`frameworks/base/services/`、`frameworks/opt/car/services/`）与原始完整树（`/home/liang/Project/AAOS13/packages/services/Car/`）。行号均以 `AAOS13_study` 实际文件为准（车机 `Car.java`/`CarService.java` 注明引自 `AAOS13`）。
- **与本地既有系列的清晰边界**：
  - [AndroidBinder 全链路系列](../AndroidBinder/README.md)：专注内核 Binder 驱动、`open/mmap/ioctl` 系统调用、`servicemanager` 守护进程与 `libbinder` 传输机制；本系列在其之上聚焦 **SystemService 框架设计、服务发现缓存、生命周期编排、并发与安全治理**，不重复展开驱动细节。
  - [AndroidContext 全链路系列](../AndroidContext/README.md)：专注 `Context` 类型体系、四大组件上下文装配、资源/存储与内存泄漏；本系列在 `01` 篇从系统服务发现视角切入并深入到服务端闭环。
  - [AndroidART虚拟机深度剖析](../AndroidART虚拟机/README.md)：衔接 `Zygote` 进程孵化、类加载器（`SystemServerClassLoader`）与 Monitor 锁底层。
