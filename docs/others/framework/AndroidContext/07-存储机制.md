# Context 与存储体系：沙盒目录、SharedPreferences 与 ANR 机制

## 1. 是什么：Context 的应用私有沙盒与存储入口

`Context` 是应用访问私有存储空间、共享偏好（`SharedPreferences`）以及内容提供者（`ContentResolver`）的唯一法定入口。Android 通过 `ContextImpl` 将**进程所属包名、用户 ID（`userId`）与存储加密区域（CE / DE）**绑定到所有文件操作中，形成严格的应用沙盒隔离：

```mermaid
flowchart LR
    C["ContextImpl"] --> D1["内部私有目录<br/>getFilesDir / getCacheDir"]
    C --> D2["外部私有目录<br/>getExternalFilesDir / getExternalCacheDir"]
    C --> SP["SharedPreferencesImpl<br/>进程级 sSharedPrefsCache 单例"]
    C --> CR["ApplicationContentResolver<br/>跨进程访问 ContentProvider"]
    SP --> QW["QueuedWork 单线程队列<br/>ActivityThread.handleStopActivity 等触发等待"]
```

---

## 2. 为什么这样设计

### 2.1 为什么不让应用直接拼接应用数据绝对路径，而必须通过 `Context` 获取目录

1. **多用户与多开隔离**：现代 Android 支持多用户、工作资料（Work Profile）与双开空间，实际物理路径会随 `userId` 动态变化（如主用户与子用户的隔离根目录不同），硬编码路径在多用户环境下会直接失效或越权。
2. **Direct Boot（直接启动）双加密区隔离**：Android 7.0+ 将应用存储划分为：
   - **凭证加密存储（CE，Credential Encrypted）**：默认模式，必须在用户首次解锁屏幕（输入锁屏密码/指纹）后才可解密读写。
   - **设备加密存储（DE，Device Encrypted）**：通过 `context.createDeviceProtectedStorageContext()` 获取，开机后未解锁即可读写（适用于闹钟、无障碍、车载启动服务）。
   通过 `Context` 抽象隔离路径计算，业务无需关心底层挂载点差异。
3. **外部存储权限与 `vold` 托管**：当应用无法在进程内直接创建外部私有目录时，`ensureExternalDirsExistOrFilter()`（`core/java/android/app/ContextImpl.java`:3815-3845）会通过 `StorageManager.mkdirs()` 请求系统守护进程 `vold` 代建并修复目录权限。

### 2.2 为什么 `SharedPreferencesImpl` 要做进程级单例缓存，且 `apply()` 仍可能引发 ANR

- **为什么进程级单例**：多个 `Activity` 或 `Service` 可能同时读写同一个配置文件。`ContextImpl` 使用静态映射 `sSharedPrefsCache`（`core/java/android/app/ContextImpl.java`:233-235，按包名分桶再映射到 `File -> SharedPreferencesImpl`），保证同一进程内同一个 XML 文件永远只对应唯一一份内存 `Map` 实例，实现"内存即最新"。
- **为什么 `apply()` 会导致 ANR**：虽然 `apply()` 把磁盘写入扔给了后台工作线程，但为了防止进程在用户切后台或组件销毁后被系统快速回收而丢失刚修改的数据，Framework 在 `ActivityThread.handleStopActivity()`（`core/java/android/app/ActivityThread.java`:5192, 5231, 5537, 5816）以及 `BroadcastReceiver.PendingResult.finish()` 等生命周期收尾节点，强制在**主线程**调用 `QueuedWork.waitToFinish()` 同步等待所有排队的落盘任务完成。一旦异步队列积压了大量 `apply()` 或磁盘 I/O 繁忙，主线程就会在 `onStop` / `onPause` 阶段发生卡顿甚至 ANR。

---

## 3. 实现原理与核心源码

### 3.1 目录懒创建与路径穿越防护

`ContextImpl` 内部目录（如 `getFilesDir()`、`getCacheDir()`、`getCodeCacheDir()`，`core/java/android/app/ContextImpl.java`:826-915）均采用**惰性创建**策略：仅在首次访问时确保目录存在，并统一通过 `makeFilename()` 校验文件名合法性：

```java
// core/java/android/app/ContextImpl.java:3796-3806
private File makeFilename(File base, String name) {
    if (name.indexOf(File.separatorChar) < 0) {
        final File res = new File(base, name);
        BlockGuard.getVmPolicy().onPathAccess(res.getPath());
        return res;
    }
    throw new IllegalArgumentException(
            "File " + name + " contains a path separator");
}
```

禁止传入包含路径分隔符的相对路径（如包含斜杠的子目录拼接），从框架层阻断目录穿越漏洞；同时 `checkMode()`（`:3762-3771`）在 Android 7.0+ 禁止使用 `MODE_WORLD_READABLE` 和 `MODE_WORLD_WRITEABLE`，违者直接抛出 `SecurityException`。

### 3.2 `SharedPreferences` 的加载、崩溃恢复与 `MODE_MULTI_PROCESS` 淘汰

`ContextImpl.getSharedPreferences(String name, int mode)` 先通过 `mSharedPrefsPaths` 将名称映射为 `File`，再进入 `getSharedPreferences(File, int)` 获取进程级单例：

```java
// core/java/android/app/ContextImpl.java:651-678
SharedPreferencesImpl sp;
synchronized (ContextImpl.class) {
    final ArrayMap<File, SharedPreferencesImpl> cache = getSharedPreferencesCacheLocked();
    sp = cache.get(file);
    if (sp == null) {
        checkMode(mode);
        if (getApplicationInfo().targetSdkVersion >= android.os.Build.VERSION_CODES.O) {
            if (isCredentialProtectedStorage()
                    && !getSystemService(UserManager.class)
                            .isUserUnlockingOrUnlocked(UserHandle.myUserId())) {
                throw new IllegalStateException("SharedPreferences in credential encrypted "
                        + "storage are not available until after user is unlocked");
            }
        }
        sp = new SharedPreferencesImpl(file, mode);
        cache.put(file, sp);
        return sp;
    }
}
if ((mode & Context.MODE_MULTI_PROCESS) != 0 ||
    getApplicationInfo().targetSdkVersion < android.os.Build.VERSION_CODES.HONEYCOMB) {
    sp.startReloadIfChangedUnexpectedly();
}
return sp;
```

`SharedPreferencesImpl`（`core/java/android/app/SharedPreferencesImpl.java`:147-247）在构造时启动后台线程异步读取 XML：
1. 若主线程在异步加载完成前调用 `getString()` 等读方法，会通过 `awaitLoadedLocked()` **阻塞等待初始化读取完成**（因此冷启动过早读取大 XML 文件同样会阻塞主线程）。
2. 写入磁盘前先将旧文件重命名为 `.bak` 备份；若上次写入中途进程崩溃，下次加载时会自动优先从 `.bak` 文件恢复数据，保证配置不损坏。
3. **为什么 `MODE_MULTI_PROCESS` 已被废弃**：它仅仅在再次调用 `getSharedPreferences()` 时对比文件的修改时间戳与大小来触发重载，没有任何跨进程文件锁或 IPC 同步，多进程并发写依然会互相覆盖丢失数据。

### 3.3 `apply()` 与 `commit()` 的底层执行差异与 `QueuedWork` 阻塞链路

`apply()` 完整源码链路（`core/java/android/app/SharedPreferencesImpl.java`:596-645）：

```java
// core/java/android/app/SharedPreferencesImpl.java:605-644
final MemoryCommitResult mcr = commitToMemory();
final Runnable awaitCommit = new Runnable() {
    @Override
    public void run() {
        try {
            mcr.writtenToDiskLatch.await();
        } catch (InterruptedException ignored) {
        }
    }
};

QueuedWork.addFinisher(awaitCommit);

Runnable postWriteRunnable = new Runnable() {
    @Override
    public void run() {
        awaitCommit.run();
        QueuedWork.removeFinisher(awaitCommit);
    }
};

SharedPreferencesImpl.this.enqueueDiskWrite(mcr, postWriteRunnable);
notifyListeners(mcr);
```

1. **同步入内存**：`commitToMemory()` 立即将变更合并到内存 `Map`，并递增 `memoryStateGeneration`，随后立刻回调 `OnSharedPreferenceChangeListener`。
2. **登记 Finisher 栅栏**：将 `awaitCommit` 注册到 `QueuedWork.sFinishers`。
3. **入队异步写盘**：真正的全量 XML 序列化与 `fsync` 落盘任务投递给 `QueuedWork` 内部单线程 `HandlerThread` 执行；落盘完毕后释放 `writtenToDiskLatch` 并移除 Finisher。
4. **生命周期收尾同步等待**：当 `Activity` 执行 `handleStopActivity` 或 `Service` 销毁时，主线程调用 `QueuedWork.waitToFinish()`（`core/java/android/app/QueuedWork.java`:176-225），逐个运行尚未移除的 `finisher.run()`，在 `mcr.writtenToDiskLatch.await()` 上**死等所有 `apply()` 落盘完毕**。

| 维度 | `Editor.commit()` | `Editor.apply()` |
|---|---|---|
| **返回值** | `boolean`（同步告知磁盘写入是否成功） | `void` |
| **执行线程** | 直接在**当前调用线程**同步写盘 + `fsync` | 内存同步更新；磁盘写入投递到 `QueuedWork` 后台线程 |
| **ANR 风险** | 在主线程调用直接阻塞当前帧 | 高频调用积压后，在 `onStop` / `Service.onDestroy` 触发 `QueuedWork.waitToFinish()` 时阻塞主线程 |
| **磁盘写入方式** | 每次修改均重写整个 XML 文件 | 同样全量重写 XML，无法局部增量更新 |

### 3.4 `WeakHashMap` 监听器陷阱与 `ContentResolver` 隔离

- **为什么 `registerOnSharedPreferenceChangeListener` 匿名内部类容易失效**：`SharedPreferencesImpl` 内部使用 `WeakHashMap<OnSharedPreferenceChangeListener, Object>` 存储监听器（`core/java/android/app/SharedPreferencesImpl.java`:125-126）。如果传入匿名内部类或局部变量而不将其保存为宿主成员变量，GC 发生后监听器会被静默回收，导致后续回调丢失；反之若注册了非弱引用监听或 `ContentResolver.registerContentObserver()` 后未在 `onDestroy()` 注销，则会导致生命周期泄漏。

---

## 4. 有什么用、常见陷阱与面试追问

### 4.1 常见工程陷阱

1. **把 `SharedPreferences` 当作轻量数据库频繁存储大 JSON 或高频 `apply()`**：每次 `apply()` 都会把**整个 XML 文件重新序列化并 `fsync` 落盘**。在列表滚动或埋点场景高频调用 `apply()`，不仅浪费 I/O，还会导致切后台时 `QueuedWork.waitToFinish()` 卡死主线程引发 ANR。替代方案应使用 **MMKV**（基于 `mmap` 内存映射）或 **Jetpack DataStore**（基于 Kotlin 协程与 Protobuf）。
2. **开机广播 `LOCKED_BOOT_COMPLETED` 中直接读取默认 `SharedPreferences`**：用户未解锁前凭证加密存储（CE）未挂载，`ContextImpl.getSharedPreferences()` 会直接抛出 `IllegalStateException`。此时必须先调用 `context.createDeviceProtectedStorageContext()` 获取 DE 区域上下文。

### 4.2 面试高频追问

1. **Q：为什么官方推荐用 `apply()` 替代 `commit()`，但线上监控还是经常在 `QueuedWork.waitToFinish()` 处抓到 ANR？**
   - **答**：`apply()` 只是把 `fsync` 推迟到了 `QueuedWork` 的后台线程异步执行，但为了保证进程退出前数据不丢失，Framework 在 `ActivityThread.handleStopActivity()`、Service 销毁等节点会在**主线程**执行 `QueuedWork.waitToFinish()`，等待队列中所有未完成的 Finisher 释放倒计时锁。如果业务高频调用 `apply()` 或存储大 XML 文件导致队列积压，主线程就会在 `onStop` 阶段被磁盘 I/O 卡死触发 ANR。
2. **Q：`SharedPreferences` 能实现跨进程数据同步吗？为什么 `MODE_MULTI_PROCESS` 不靠谱？**
   - **答**：不能。`SharedPreferences` 的进程级缓存 `sSharedPrefsCache` 与同步锁均局限于单进程内存空间。`MODE_MULTI_PROCESS` 只是在再次调用 `getSharedPreferences()` 时对比文件修改时间和大小来尝试重载，既没有跨进程文件锁，也没有写入合并机制，多进程并发修改时后写入的一方会全量覆盖先写入的数据。跨进程配置共享应使用 `ContentProvider` 或支持多进程的 `MMKV`。
3. **Q：为什么注册 `OnSharedPreferenceChangeListener` 时不能直接传匿名内部类，而必须声明为成员变量？**
   - **答**：因为 `SharedPreferencesImpl` 内部使用 `WeakHashMap` 保存监听器引用。如果匿名对象没有被外部强引用持有，下一次 GC 就会将其回收，导致监听回调无声失效；而如果外部持有强引用却忘记在 `onDestroy` 注销，又会在静态 `sSharedPrefsCache` 生命周期内间接泄漏 `Activity`。
