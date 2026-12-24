# 07. 工程实战与车机特化：AOSP 新增系统服务全流程与 AAOS `CarService` 体系对照

> **核心主线**：读懂原理的终极检验是“能不能亲手造一个”以及“遇到复杂领域（如智能座舱 AAOS）时能不能做出正确架构选型”。本篇分为上下两半场：**上半场**给出在 AOSP 13 中从零新增一个标准 Java `SystemService` 的完整 7 步工程清单（覆盖 AIDL、服务端、注册、客户端门面、SELinux 与 API 校验）；**下半场**对照本地 `AAOS13_study` 与 `AAOS13` 真实源码，深度解剖车机 **`CarServiceHelperService` + 独立进程 `CarService` + `Car.createCar()`** 双轨架构，讲透为什么 AAOS 坚决不把 30+ 车控服务塞进 `system_server`。

![双轨架构对照：AOSP 标准 SystemService vs AAOS 车机 CarService 体系](images/07-aaos-carservice-bridge.png)

---

## 7.1 上半场：AOSP 13 从零新增一个标准 Java SystemService（7 步落地清单）

假设我们要在 AOSP 13 中新增一个名为 **`DemoTelemetry`** 的标准 Java 系统服务，让特权应用可以像 `mContext.getSystemService(DemoTelemetryManager.class)` 一样优雅调用它。完整落地需要打通 **7 个环节**，缺一不可：

### Step 1：定义跨进程 AIDL 契约

在 `frameworks/base/core/java/android/app/IDemoTelemetryManager.aidl`（或对应子包）定义接口，并纳入 `frameworks/base/Android.bp` 编译列表：

```java
package android.app;

interface IDemoTelemetryManager {
    @EnforcePermission("android.permission.MANAGE_DEMO_TELEMETRY")
    void reportEvent(String tag, int value);

    int getLastValue(String tag);
}
```
> **要点**：高敏感方法优先使用 `@EnforcePermission` 注解，或在 Stub 实现入口显式鉴权；回调客户端接口使用 `oneway interface` + 服务端 `RemoteCallbackList` 自动清理死亡客户端。

### Step 2：实现服务端 `SystemService` + 内部 `Local` 接口

在 `frameworks/base/services/core/java/com/android/server/telemetry/DemoTelemetryService.java` 实现：

```java
public class DemoTelemetryService extends SystemService {
    private static final String TAG = "DemoTelemetryService";
    private final Object mLock = new Object();

    public DemoTelemetryService(Context context) {
        super(context);
    }

    @Override
    public void onStart() {
        // 1. 发布跨进程 Binder 服务（名称与 Context 常量一致）
        publishBinderService(Context.DEMO_TELEMETRY_SERVICE, new BinderService());
        // 2. 按需发布进程内 LocalServices 接口，供兄弟服务零 Binder 直调
        publishLocalService(DemoTelemetryInternal.class, new LocalService());
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_SYSTEM_SERVICES_READY) {
            // 此时再安全查 LocalServices 或读取 Settings
        }
    }

    private final class BinderService extends IDemoTelemetryManager.Stub {
        @Override
        public void reportEvent(String tag, int value) {
            getContext().enforceCallingOrSelfPermission(
                    Manifest.permission.MANAGE_DEMO_TELEMETRY, TAG);
            Binder.withCleanCallingIdentity(() -> {
                // 系统特权内部逻辑（绝不在持锁状态跨进程调用！）
            });
        }

        @Override
        public int getLastValue(String tag) { /* ... */ return 0; }

        @Override
        protected void dump(FileDescriptor fd, PrintWriter pw, String[] args) {
            if (!DumpUtils.checkDumpPermission(getContext(), TAG, pw)) return;
            // 输出诊断状态，支持 adb shell dumpsys demo_telemetry
        }

        @Override
        public void onShellCommand(FileDescriptor in, FileDescriptor out, FileDescriptor err,
                String[] args, ShellCallback callback, ResultReceiver resultReceiver) {
            new DemoTelemetryShellCommand(DemoTelemetryService.this)
                    .exec(this, in, out, err, args, callback, resultReceiver);
        }
    }
}
```

### Step 3：在 `SystemServer` 合适波次拉起服务

在 `frameworks/base/services/java/com/android/server/SystemServer.java` 的 `startOtherServices()`（普通功能服务切忌乱塞进 `startBootstrapServices()` 拖慢早期引导！）中登记：

```java
t.traceBegin("StartDemoTelemetryService");
mSystemServiceManager.startService(DemoTelemetryService.class);
t.traceEnd();
```

### Step 4：定义 `Context` 服务名常量

在 `frameworks/base/core/java/android/content/Context.java` 中声明常量并加入 `@ServiceName` 注解列表：

```java
public static final String DEMO_TELEMETRY_SERVICE = "demo_telemetry";
```

### Step 5：编写客户端门面 `Manager` 并在 `SystemServiceRegistry` 注册

1. 新建 `frameworks/base/core/java/android/app/DemoTelemetryManager.java`（标注 `@SystemService(Context.DEMO_TELEMETRY_SERVICE)`），内部封装 `IDemoTelemetryManager mService`，将 `RemoteException` 统一通过 `throw e.rethrowFromSystemServer();` 转换；
2. 在 `frameworks/base/core/java/android/app/SystemServiceRegistry.java` 的 `static {}` 块中注册（按需选 `CachedServiceFetcher` 或无参 `StaticServiceFetcher`）：

```java
registerService(Context.DEMO_TELEMETRY_SERVICE, DemoTelemetryManager.class,
        new CachedServiceFetcher<DemoTelemetryManager>() {
    @Override
    public DemoTelemetryManager createService(ContextImpl ctx) throws ServiceNotFoundException {
        IBinder b = ServiceManager.getServiceOrThrow(Context.DEMO_TELEMETRY_SERVICE);
        return new DemoTelemetryManager(ctx.getOuterContext(),
                IDemoTelemetryManager.Stub.asInterface(b));
    }});
```

### Step 6：配置 SELinux 策略（新手最容易漏、上线必报 `avc: denied` 的一步！）

在 `system/sepolicy/private/`（及对应 `public/` 兼容版本文件）完成三处声明：
1. **`service.te`**：声明新服务的 SELinux 类型：
   ```te
   type demo_telemetry_service, system_api_service, system_server_service, service_manager_type;
   ```
2. **`service_contexts`**：将服务名字符串与 SELinux 类型绑定：
   ```text
   demo_telemetry    u:object_r:demo_telemetry_service:s0
   ```
3. **授权规则**：确保 `system_server` 拥有 `add` 权限（`system_server_service` 属性自动赋予），并按最小权限原则给指定域（如 `priv_app`、`platform_app` 或 `untrusted_app`）授予 `allow <domain> demo_telemetry_service:service_manager find;`。

### Step 7：权限声明与 API 签名更新

- 若新增了系统权限，需在 `frameworks/base/core/res/AndroidManifest.xml` 中定义 `<permission>`（如 `protectionLevel="signature|privileged"`）；
- 若暴露为 `@SystemApi` 或公开 SDK API，构建前执行 `m api-stubs-docs-non-updatable-update-current-api` 更新 `current.txt` / `system-current.txt`（否则编译期 Metalava API 门禁会直接报错）。

---

## 7.2 下半场：AAOS 车机特化——`CarService` 体系与标准 `SystemService` 深度对照

走进智能座舱（Android Automotive OS，AAOS 13）后，你会立刻发现一个醒目的架构差异：
- 空调控制（`CarHvacManager` / `CarPropertyManager`）、车载多音区音频（`CarAudioManager`）、车机电源状态机（`CarPowerManager`）、仪表盘、ADAS、车辆驾驶限制（`CarUxRestrictionsManager`）等 **30 多个车机核心系统服务，全部不走 `mContext.getSystemService(...)`！**
- 相反，车机应用必须先调用 **`Car.createCar(context)`**，再调用 **`car.getCarManager(Car.PROPERTY_SERVICE)`**！

这绝不是历史包袱，而是 Google 面向车规级高可靠性做出的典范架构设计。让我们对照本地 `AAOS13_study` 和 `AAOS13` 真实源码，拆透它的**“轻桥接 + 独立重进程”双轨架构**！

### 1. 为什么 AAOS 坚决不把 30+ 车机服务塞进 `system_server`？

| 维度 | 塞进 `system_server`（标准模式） | 独立 `com.android.car` 进程（AAOS 模式） |
|---|---|---|
| **故障爆炸半径（核心原因）** | 任一车控/CAN 信号解析服务发生 OOM、死锁或 JNI 崩溃，**`Watchdog` 会直接杀掉 `system_server`，导致整机软重启（导航、蓝牙、倒车、屏幕全灭）** | `CarService` 独立运行在 `com.android.car` 进程。即便某个车控业务异常崩溃，**`system_server` 毫发无损**，仅由 `CarServiceHelperService` 快速拉起 `CarService` 并通过连接回调通知车机 App 重连 |
| **厂商定制与 Mainline 升级** | `system_server` 属于核心平台镜像，车厂频繁定制车控特性极易污染 AOSP 主干、抬高升级与 CTS/VTS 成本 | `CarService`（`CarServiceUpdatable`）可作为独立 APK/APEX 模块迭代，实现与 AOSP 基座解耦 |
| **服务数量与 `servicemanager` 治理** | 30+ 车机子服务若全部注册进 `servicemanager`，不仅增加 SELinux `service_contexts` 维护复杂度，还会拉长 `SystemServer` 串行开机链 | 只向 `servicemanager` 注册**一个总入口 `"car_service"`（`ICar`）**，其余 30+ 子服务由 `ICarImpl` 在进程内部聚合管理与按需分发 |

### 2. 三层协作源码走读（`AAOS13_study` + `AAOS13` 实证）

```mermaid
sequenceDiagram
    participant SS as SystemServer (system_server)
    participant Helper as CarServiceHelperService (SystemService)
    participant CS as CarService (com.android.car)
    participant VHAL as Vehicle HAL (IVehicle)
    participant App as 车机 App (car-lib)

    SS->>Helper: 1. startOtherServices(): startService(CAR_SERVICE_HELPER_SERVICE_CLASS)
    Helper->>CS: 2. onStart() -> bindServiceAsUser(CarService, SYSTEM) 拉起独立进程
    CS->>VHAL: 3. 连接 IVehicle HAL + 初始化 30+ 子服务 (ICarImpl)
    CS->>CS: 4. ServiceManager.addService("car_service", mICarImpl)
    SS->>Helper: 5. onBootPhase(550/1000) & 多用户回调 -> 跨进程同步给 CarService
    App->>App: 6. Car.createCar(ctx) -> ServiceManager.getService("car_service") + startCarService()
    App->>CS: 7. car.getCarManager(PROPERTY_SERVICE) -> ICar.getCarService("property")
    CS-->>App: 返回 ICarProperty 代理 -> 包装为 CarPropertyManager
```

#### 第一层：`system_server` 内的轻桥接——`CarServiceHelperService`

在 `AAOS13_study/frameworks/base/services/java/com/android/server/SystemServer.java:365, 2906` 中，当设备具备 `FEATURE_AUTOMOTIVE` 特性时，`SystemServer` 在 `startOtherServices()` 中拉起标准的 `SystemService` 子类 `CarServiceHelperService`（`AAOS13_study/frameworks/opt/car/services/builtInServices/src/com/android/internal/car/CarServiceHelperService.java:100, 243-280`）：

```java
// frameworks/opt/car/services/builtInServices/src/com/android/internal/car/CarServiceHelperService.java:271-280
@Override
public void onStart() {
    EventLogHelper.writeCarHelperStart();

    mCarWatchdogDaemonHelper.addOnConnectionChangeListener(mConnectionListener);
    mCarWatchdogDaemonHelper.connect();
    // 内部经 bindServiceAsUser 拉起独立进程 com.android.car 中的 CarService
    mCarServiceHelperServiceUpdatable.onStart();
}
```

它的定位非常克制——**只做“桥梁”不做重业务**：
1. 负责拉起并守护独立进程 `com.android.car` 的 `CarService`；
2. 订阅 `system_server` 的 `onBootPhase`（如 550/1000）与多用户生命周期（`onUserStarting`/`Switching`/`Unlocking`），经由 `ICarServiceHelper` 双向 Binder 同步给 `CarService`；
3. 衔接车机专属守护进程 `carwatchdogd`（车机级 Watchdog，监控车控进程健康与 I/O 磨损）。

#### 第二层：独立进程聚合宿主——`CarService`（`com.android.car`）

`CarService`（`AAOS13/packages/services/Car/service-builtin/src/com/android/car/CarService.java:24`）本质上是一个声明为 `android:persistent="true"`、运行在独立高权进程中的 **`android.app.Service`**！
- 它在启动后创建核心聚合引擎 `ICarImpl`，一次性编排初始化 `CarPropertyService`、`CarAudioService`、`CarPowerManagementService`、`CarUxRestrictionsManagerService` 等 30+ 车机服务并对接底层 `IVehicle` HAL；
- 最终仅向 `servicemanager` 注册一个总入口名称：**`"car_service"`**（`ICar`）。

#### 第三层：客户端门面连接——`Car.createCar()` 与 `getCarManager()`

查看 `AAOS13/packages/services/Car/car-lib/src/android/car/Car.java:1602-1626`：

```java
// packages/services/Car/car-lib/src/android/car/Car.java:1602-1626
public static Car createCar(Context context, @Nullable Handler handler) {
    assertNonNullContext(context);
    Car car = null;
    IBinder service = null;
    boolean started = false;
    int retryCount = 0;
    while (true) {
        service = ServiceManagerHelper.getService(CAR_SERVICE_BINDER_SERVICE_NAME); // "car_service"
        if (car == null) {
            car = new Car(context, ICar.Stub.asInterface(service), null, null, handler);
        }
        if (service != null) {
            if (!started) {
                car.startCarService();
                return car;
            }
            break;
        }
        if (!started) {
            car.startCarService();
            started = true;
        }
        // ... 重试轮询等待 CarService 上线（异步版本则通过 CarServiceLifecycleListener 回调）
```

拿到 `Car` 实例后，再调用 `car.getCarManager(Car.PROPERTY_SERVICE)`：
1. 先查 `Car` 对象内部的局部缓存 `HashMap<String, CarManagerBase> mServiceMap`；
2. 未命中则向 `ICar` 发起一次 `mService.getCarService("property")` 拿到子服务的 `IBinder`，在客户端构造 `CarPropertyManager(this, binder)` 缓存并返回；
3. 当 `CarService` 异常崩溃时，若使用带 `CarServiceLifecycleListener` 的 `Car.createCar(ctx, handler, waitMs, listener)`，客户端会收到 `onLifecycleChanged(car, ready=false)` → 待 `CarService` 拉活后再次收到 `ready=true`，**实现业务无感重连与故障隔离**！

---

## 7.3 架构选型决策矩阵：业务新增系统能力该放哪儿？

当你在定制 ROM 或车机项目里需要新增一项系统级能力时，按以下矩阵做架构选型，绝不踩坑：

| 选型方案 | 适用特征 | 典型代表 | 禁忌场景 |
|---|---|---|---|
| **标准 `SystemService`（驻留 `system_server`）** | 需要与 AMS/WMS/PMS 做高频进程内 `LocalServices` 联动、极轻量、强系统底座属性 | 窗口/电源/权限/包管理扩展 | 含复杂三方 SDK、重度内存消耗、可能阻塞外部硬件/网络的长任务 |
| **独立进程常驻系统 Service（类 `CarService` 模式）** | 垂直领域服务群、需隔离崩溃风险、高频对接特定硬件/CAN/总线、需独立版本迭代 | 车控聚合服务、语音/座舱域中台服务、蓝牙/电话协议栈 | 需要纳秒级直读 AMS/WMS 内部数据结构的底层调度逻辑 |
| **Native 守护进程（`init` 拉起 + AIDL/Binder）** | 极致低延迟、零 GC 抖动、直接操控内核驱动或音视频/图形缓冲 | 自定义传感/音频处理/安全加解密守护服务 | 高度依赖 Java Framework 生态、UI 或多用户复杂策略 |

---

## 7.4 本篇小结

- **标准新增 7 步法**：`AIDL` → `SystemService`（含 `dump`/`onShellCommand`/鉴权）→ `SystemServer` 登记 → `Context` 常量 → `Manager` + `SystemServiceRegistry` → **SELinux `service.te` + `service_contexts` + `find` 规则** → 权限与 API 门禁。
- **AAOS 车机双轨启示**：`CarServiceHelperService`（轻桥接驻 `system_server`）+ `CarService`（重业务隔离在独立 `com.android.car` 进程）+ `ICar` 单入口聚合，是破解 `system_server` 单点爆炸半径的教科书级范本。
