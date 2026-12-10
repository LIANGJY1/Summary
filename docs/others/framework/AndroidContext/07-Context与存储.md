# Context 与存储

# 1. 目录体系与懒创建

## 1.1 目录总览

ContextImpl 的私有目录全部挂在 getDataDir() 下，按用途分子目录：

| 方法 | 子目录 | 用途 | 缓存字段 |
| --- | --- | --- | --- |
| getFilesDir | files | 应用私有文件 | mFilesDir |
| getCacheDir | cache | 可清除缓存 | mCacheDir |
| getCodeCacheDir | code_cache | 代码缓存（WebView 等） | mCodeCacheDir |
| getNoBackupFilesDir | no_backup | 不随云备份上传的文件 | mNoBackupFilesDir |
| getSharedPreferences 路径 | shared_prefs | SP 配置文件 | mPreferencesDir |
| getDatabasePath 默认 | databases | SQLite 数据库 | mDatabasesDir |
| getDir(name) | app_name | 自定义子目录 | 无（每次建） |

外部存储目录（getExternalFilesDir、getExternalCacheDir、getObbDir）挂在 Environment 给出的各存储卷路径下，按包名隔离。

## 1.2 getDataDir：存储面三选一

```java
public File getDataDir() {
    if (mPackageInfo != null) {
        File res = null;
        if (isCredentialProtectedStorage()) {
            res = mPackageInfo.getCredentialProtectedDataDirFile();
        } else if (isDeviceProtectedStorage()) {
            res = mPackageInfo.getDeviceProtectedDataDirFile();
        } else {
            res = mPackageInfo.getDataDirFile();
        }

        if (res != null) {
            if (!res.exists() && android.os.Process.myUid() == android.os.Process.SYSTEM_UID) {
                Log.wtf(TAG, "Data directory doesn't exist for package " + getPackageName(),
                        new Throwable());
            }
            return res;
        } else {
            throw new RuntimeException(
                    "No data directory found for package " + getPackageName());
        }
    } else {
        throw new RuntimeException(
                "No package details found for package " + getPackageName());
    }
}
```

`core/java/android/app/ContextImpl.java`:3372-3397。

按存储标志三选一：凭证保护存储（默认，用户解锁后可访问）、设备保护存储（Direct Boot 模式可访问）、默认数据目录。系统进程目录缺失记 wtf（不允许静默），应用进程目录缺失抛 RuntimeException。

## 1.3 懒建模式：getFilesDir 为例

```java
@Override
public File getFilesDir() {
    synchronized (mSync) {
        if (mFilesDir == null) {
            mFilesDir = new File(getDataDir(), "files");
        }
        return ensurePrivateDirExists(mFilesDir);
    }
}
```

`core/java/android/app/ContextImpl.java`:908-915。

mSync 锁内判空拼路径，ensurePrivateDirExists 确保目录存在。全部私有目录方法同款模式：首次调用才建，此后复用缓存字段。getCacheDir 与 getCodeCacheDir 走 ensurePrivateCacheDirExists，多一步 xattr 写入（见 1.4 节）。

## 1.4 ensurePrivateDirExists：权限与 xattr

```java
private static File ensurePrivateDirExists(File file) {
    return ensurePrivateDirExists(file, 0771, -1, null);
}

private static File ensurePrivateCacheDirExists(File file, String xattr) {
    final int gid = UserHandle.getCacheAppGid(Process.myUid());
    return ensurePrivateDirExists(file, 02771, gid, xattr);
}

private static File ensurePrivateDirExists(File file, int mode, int gid, String xattr) {
    if (!file.exists()) {
        final String path = file.getAbsolutePath();
        try {
            Os.mkdir(path, mode);
            Os.chmod(path, mode);
            if (gid != -1) {
                Os.chown(path, -1, gid);
            }
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.EEXIST) {
                // We must have raced with someone; that's okay
            } else {
                Log.w(TAG, "Failed to ensure " + file + ": " + e.getMessage());
            }
        }

        if (xattr != null) {
            try {
                final StructStat stat = Os.stat(file.getAbsolutePath());
                final byte[] value = new byte[8];
                Memory.pokeLong(value, 0, stat.st_ino, ByteOrder.nativeOrder());
                Os.setxattr(file.getParentFile().getAbsolutePath(), xattr, value, 0);
            } catch (ErrnoException e) {
                Log.w(TAG, "Failed to update " + xattr + ": " + e.getMessage());
            }
        }
    }
    return file;
}
```

`core/java/android/app/ContextImpl.java`:861-903。

普通私有目录权限 0771：属主全权、同组可入、其他用户无从访问。缓存目录权限 02771：多 setgid 位，组 id 设为 cache_app gid，便于系统按组做配额统计。EEXIST 错误视作竞态赢家静默放行（另一线程或进程已建好）。xattr 写入：把目录的 inode 号记到父目录的扩展属性（user.inode_cache / user.inode_code_cache），系统清理缓存时直取 inode 不必逐目录扫描。

## 1.5 外部目录：ensureExternalDirsExistOrFilter

```java
private File[] ensureExternalDirsExistOrFilter(File[] dirs, boolean tryCreateInProcess) {
    final StorageManager sm = getSystemService(StorageManager.class);
    final File[] result = new File[dirs.length];
    for (int i = 0; i < dirs.length; i++) {
        File dir = dirs[i];
        if (!dir.exists()) {
            try {
                if (!tryCreateInProcess || !dir.mkdirs()) {
                    // recheck existence in case of cross-process race
                    if (!dir.exists()) {
                        // Failing to mkdir() may be okay, since we might not have
                        // enough permissions; ask vold to create on our behalf.
                        sm.mkdirs(dir);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to ensure " + dir + ": " + e.getMessage());
                dir = null;
            }
        }
        if (dir != null && !dir.canWrite()) {
            // Older versions of the MediaProvider mainline module had a rare early boot race
            // condition where app-private dirs could be created with the wrong permissions;
            // fix this up here.
            sm.fixupAppDir(dir);
        }
        result[i] = dir;
    }
    return result;
}
```

`core/java/android/app/ContextImpl.java`:3815-3845。

进程内建不成（权限不足）则求 StorageManager（vold）代建。不可写则 fixupAppDir 修复权限。仍不成置 null 过滤。getExternalCacheDirs 传 tryCreateInProcess=false：外部缓存目录必须由 StorageManagerService 创建以保证配额统计准确（`core/java/android/app/ContextImpl.java`:1034-1041）。

## 1.6 makeFilename：路径安全

```java
private File makeFilename(File base, String name) {
    if (name.indexOf(File.separatorChar) < 0) {
        final File res = new File(base, name);
        // We report as filesystem access here to give us the best shot at
        // detecting apps that will pass the path down to native code.
        BlockGuard.getVmPolicy().onPathAccess(res.getPath());
        return res;
    }
    throw new IllegalArgumentException(
            "File " + name + " contains a path separator");
}
```

`core/java/android/app/ContextImpl.java`:3796-3806。

名字含路径分隔符即抛 IllegalArgumentException，防路径穿越（如 ../../etc/passwd）。openFileInput、openFileOutput、deleteFile、getFileStreamPath、getSharedPreferencesPath 都经它。BlockGuard.onPathAccess 触发 StrictMode 的文件系统访问检测。

# 2. 文件操作

## 2.1 openFileOutput

```java
@Override
public FileOutputStream openFileOutput(String name, int mode) throws FileNotFoundException {
    checkMode(mode);
    final boolean append = (mode&MODE_APPEND) != 0;
    File f = makeFilename(getFilesDir(), name);
    try {
        FileOutputStream fos = new FileOutputStream(f, append);
        setFilePermissionsFromMode(f.getPath(), mode, 0);
        return fos;
    } catch (FileNotFoundException e) {
    }

    File parent = f.getParentFile();
    parent.mkdir();
    FileUtils.setPermissions(
        parent.getPath(),
        FileUtils.S_IRWXU|FileUtils.S_IRWXG|FileUtils.S_IXOTH,
        -1, -1);
    FileOutputStream fos = new FileOutputStream(f, append);
    setFilePermissionsFromMode(f.getPath(), mode, 0);
    return fos;
}
```

`core/java/android/app/ContextImpl.java`:826-846。

checkMode 拒绝世界可读写模式（见 2.2 节）。makeFilename 拼安全路径。首次打开失败（父目录不存在）则补建父目录重试。setFilePermissionsFromMode 按 mode 落权限位。MODE_APPEND 决定追加还是截断。

## 2.2 checkMode：世界可读写禁令

```java
private void checkMode(int mode) {
    if (getApplicationInfo().targetSdkVersion >= Build.VERSION_CODES.N) {
        if ((mode & MODE_WORLD_READABLE) != 0) {
            throw new SecurityException("MODE_WORLD_READABLE no longer supported");
        }
        if ((mode & MODE_WORLD_WRITEABLE) != 0) {
            throw new SecurityException("MODE_WORLD_WRITEABLE no longer supported");
        }
    }
}
```

`core/java/android/app/ContextImpl.java`:3762-3771。

targetSdk >= N 时，MODE_WORLD_READABLE 与 MODE_WORLD_WRITEABLE 直接抛 SecurityException。共享私有文件的正确方式是 FileProvider 授权 URI，而非放开文件权限。

# 3. SharedPreferences

## 3.1 二级映射缓存

第一跳，name → File：

```java
@Override
public SharedPreferences getSharedPreferences(String name, int mode) {
    // At least one application in the world actually passes in a null
    // name.  This happened to work because when we generated the file name
    // we would stringify it to "null.xml".  Nice.
    if (mPackageInfo.getApplicationInfo().targetSdkVersion <
            Build.VERSION_CODES.KITKAT) {
        if (name == null) {
            name = "null";
        }
    }

    File file;
    synchronized (ContextImpl.class) {
        if (mSharedPrefsPaths == null) {
            mSharedPrefsPaths = new ArrayMap<>();
        }
        file = mSharedPrefsPaths.get(name);
        if (file == null) {
            file = getSharedPreferencesPath(name);
            mSharedPrefsPaths.put(name, file);
        }
    }
    return getSharedPreferences(file, mode);
}
```

`core/java/android/app/ContextImpl.java`:615-640。

mSharedPrefsPaths 缓存 name → File 映射，锁 ContextImpl.class（类级锁，全进程串行）。null name 兼容：targetSdk < KITKAT 时字符串化为 "null"，注释直言世界上真有应用传 null。getSharedPreferencesPath 拼 shared_prefs/name.xml（`core/java/android/app/ContextImpl.java`:1075-1077）。

第二跳，File → SharedPreferencesImpl：

```java
@Override
public SharedPreferences getSharedPreferences(File file, int mode) {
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
        // If somebody else (some other process) changed the prefs
        // file behind our back, we reload it.  This has been the
        // historical (if undocumented) behavior.
        sp.startReloadIfChangedUnexpectedly();
    }
    return sp;
}
```

`core/java/android/app/ContextImpl.java`:645-678。

sSharedPrefsCache 是静态双层 ArrayMap：包名 → File → SharedPreferencesImpl（`core/java/android/app/ContextImpl.java`:233-235）。同一文件全进程只有一个 SP 实例，这是内存即一致的前提。凭证保护存储检查：targetSdk >= O 且用户未解锁时抛 IllegalStateException，Direct Boot 模式下访问凭证加密区被阻断。MODE_MULTI_PROCESS 或 targetSdk < HONEYCOMB 时调 startReloadIfChangedUnexpectedly 探测文件是否被外部改动。

## 3.2 构造即异步加载

```java
SharedPreferencesImpl(File file, int mode) {
    mFile = file;
    mBackupFile = makeBackupFile(file);
    mMode = mode;
    mLoaded = false;
    mMap = null;
    mThrowable = null;
    startLoadFromDisk();
}

private void startLoadFromDisk() {
    synchronized (mLock) {
        mLoaded = false;
    }
    new Thread("SharedPreferencesImpl-load") {
        public void run() {
            loadFromDisk();
        }
    }.start();
}
```

`core/java/android/app/SharedPreferencesImpl.java`:147-175。

构造器起专用线程读 XML，当前线程立刻返回。首次 get/edit 时 awaitLoadedLocked 阻塞等加载完成。所以 getSharedPreferences 本身不阻塞，首次取值才可能阻塞。

## 3.3 loadFromDisk：自愈与基线

```java
private void loadFromDisk() {
    synchronized (mLock) {
        if (mLoaded) {
            return;
        }
        if (mBackupFile.exists()) {
            mFile.delete();
            mBackupFile.renameTo(mFile);
        }
    }
    ...
    Map<String, Object> map = null;
    StructStat stat = null;
    Throwable thrown = null;
    try {
        stat = Os.stat(mFile.getPath());
        if (mFile.canRead()) {
            BufferedInputStream str = null;
            try {
                str = new BufferedInputStream(
                        new FileInputStream(mFile), 16 * 1024);
                map = (Map<String, Object>) XmlUtils.readMapXml(str);
            } catch (Exception e) {
                Log.w(TAG, "Cannot read " + mFile.getAbsolutePath(), e);
            } finally {
                IoUtils.closeQuietly(str);
            }
        }
    } catch (ErrnoException e) {
        // An errno exception means the stat failed. Treat as empty/non-existing by
        // ignoring.
    } catch (Throwable t) {
        thrown = t;
    }

    synchronized (mLock) {
        mLoaded = true;
        mThrowable = thrown;
        try {
            if (thrown == null) {
                if (map != null) {
                    mMap = map;
                    mStatTimestamp = stat.st_mtim;
                    mStatSize = stat.st_size;
                } else {
                    mMap = new HashMap<>();
                }
            }
        } catch (Throwable t) {
            mThrowable = t;
        } finally {
            mLock.notifyAll();
        }
    }
}
```

`core/java/android/app/SharedPreferencesImpl.java`:179-247。

.bak 自愈：写盘端先把主文件改名为 .bak 再写新文件，若写盘中崩溃，.bak 留存；加载端见 .bak 存在即删主文件、用 .bak 顶上。stat 基线：记录 mtime 与 size，供 hasFileChangedUnexpectedly 侦测外部改动。解析失败 mMap 置空表而非抛出（存储损坏表现为数据全丢，静默继续），真正异常记 mThrowable 等首个访问者再抛。notifyAll 唤醒全部等待者。

## 3.4 apply：异步写与 ANR 链

```java
public void apply() {
    final long startTime = System.currentTimeMillis();

    final MemoryCommitResult mcr = commitToMemory();
    final Runnable awaitCommit = new Runnable() {
            @Override
            public void run() {
                try {
                    mcr.writtenToDiskLatch.await();
                } catch (InterruptedException ignored) {
                }
                ...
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

    // Okay to notify the listeners before it's hit disk
    // because the listeners should always get the same
    // SharedPreferences instance back, which has the
    // changes reflected in memory.
    notifyListeners(mcr);
}
```

`core/java/android/app/SharedPreferencesImpl.java`:596-645。

commitToMemory：修改合入内存表，立即生效，此后 get 读到新值。QueuedWork.addFinisher(awaitCommit)：登记一个等本次落盘的任务，awaitCommit 阻塞在 writtenToDiskLatch 倒计数上。enqueueDiskWrite：真写盘任务进 QueuedWork 队列（专用线程）。notifyListeners：立即通知监听者（内存已变，无需等盘）。

ANR 链的源头在 QueuedWork.addFinisher。ActivityThread 调 QueuedWork.waitToFinish 的时机有四处：handleStopActivity（`core/java/android/app/ActivityThread.java`:5816，现代应用即 onStop 后）、handleServiceArgs（`core/java/android/app/ActivityThread.java`:5192，onStartCommand 后）、handleStopService（`core/java/android/app/ActivityThread.java`:5231，onDestroy 后）、handlePauseActivity（`core/java/android/app/ActivityThread.java`:5537，仅 pre-Honeycomb 应用）。waitToFinish 同步跑完排队写盘任务再逐个运行 finisher（每个 finisher 内 await 对应 apply 的落盘 latch，见 `core/java/android/app/QueuedWork.java`:176-225）。若 SP 写盘慢（文件大、IO 拥塞），主线程卡在 waitToFinish，超时即 ANR。所以现代应用的 SP apply ANR 主要发生在 onStop 而非 onPause。Manifest 广播接收器走另一条路：PendingResult.finish 见有积压工作时把 sendFinished 排到 QueuedWork 队尾（`core/java/android/content/BroadcastReceiver.java`:237-276），不阻塞主线程，但 AMS 的广播超时（前台 10 秒）仍在计时，写盘拖太久照样 ANR。apply 并非完全异步：它把同步等待推迟到了生命周期关口。

## 3.5 commit：同步写

```java
public boolean commit() {
    ...
    MemoryCommitResult mcr = commitToMemory();

    SharedPreferencesImpl.this.enqueueDiskWrite(
        mcr, null /* sync write on this thread okay */);
    try {
        mcr.writtenToDiskLatch.await();
    } catch (InterruptedException e) {
        return false;
    } finally {
        ...
    }
    notifyListeners(mcr);
    return mcr.writeToDiskResult;
}
```

`core/java/android/app/SharedPreferencesImpl.java`:736-763。

与 apply 的差异：调用线程同步 await 落盘完成，返回写盘结果布尔值；监听者在落盘后才通知。主线程调 commit 同步阻塞等待磁盘 fsync 完成，耗时可见。

## 3.6 MODE_MULTI_PROCESS：轮询近似

```java
void startReloadIfChangedUnexpectedly() {
    synchronized (mLock) {
        // TODO: wait for any pending writes to disk?
        if (!hasFileChangedUnexpectedly()) {
            return;
        }
        startLoadFromDisk();
    }
}
```

`core/java/android/app/SharedPreferencesImpl.java`:258-266。

hasFileChangedUnexpectedly 比对 mtime/size 与基线，自己在飞的写（mDiskWritesInFlight > 0）不算意外。变了就整文件重载。没有任何跨进程通知机制，一致性只是轮询近似：两次 getSharedPreferences 之间别的进程改了文件，本进程看不到。SP 从来就不是跨进程方案，MODE_MULTI_PROCESS 已废弃，跨进程共享数据应走 ContentProvider。

# 4. 数据库

## 4.1 openOrCreateDatabase

```java
@Override
public SQLiteDatabase openOrCreateDatabase(String name, int mode, CursorFactory factory,
        DatabaseErrorHandler errorHandler) {
    checkMode(mode);
    File f = getDatabasePath(name);
    int flags = SQLiteDatabase.CREATE_IF_NECESSARY;
    if ((mode & MODE_ENABLE_WRITE_AHEAD_LOGGING) != 0) {
        flags |= SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING;
    }
    if ((mode & MODE_NO_LOCALIZED_COLLATORS) != 0) {
        flags |= SQLiteDatabase.NO_LOCALIZED_COLLATORS;
    }
    SQLiteDatabase db = SQLiteDatabase.openDatabase(f.getPath(), factory, flags, errorHandler);
    setFilePermissionsFromMode(f.getPath(), mode, 0);
    return db;
}
```

`core/java/android/app/ContextImpl.java`:1096-1110。

mode 标志逐位翻译成数据库打开标志：WAL（写前日志）与本地化排序器各自映射。CREATE_IF_NECESSARY 保证不存在则创建。

## 4.2 getDatabasePath：绝对路径特判

```java
@Override
public File getDatabasePath(String name) {
    File dir;
    File f;

    if (name.charAt(0) == File.separatorChar) {
        String dirPath = name.substring(0, name.lastIndexOf(File.separatorChar));
        dir = new File(dirPath);
        name = name.substring(name.lastIndexOf(File.separatorChar));
        f = new File(dir, name);

        if (!dir.isDirectory() && dir.mkdir()) {
            FileUtils.setPermissions(dir.getPath(),
                FileUtils.S_IRWXU|FileUtils.S_IRWXG|FileUtils.S_IXOTH,
                -1, -1);
        }
    } else {
        dir = getDatabasesDir();
        f = makeFilename(dir, name);
    }

    return f;
}
```

`core/java/android/app/ContextImpl.java`:1139-1160。

名字以分隔符开头按绝对路径用（补建目录），否则落 databases 目录经 makeFilename 校验。getDatabasesDir 系统包特判：android 包的数据库目录是 /data/system 而非应用私有区（`core/java/android/app/ContextImpl.java`:1170-1181）。

# 5. ContentResolver 与 provider 句柄缓存

## 5.1 ApplicationContentResolver

每个 ContextImpl 构造时各造一份 ApplicationContentResolver（`core/java/android/app/ContextImpl.java`:3669），但底层 provider 句柄缓存共享于 ActivityThread：

```java
private static final class ApplicationContentResolver extends ContentResolver {
    @UnsupportedAppUsage
    private final ActivityThread mMainThread;

    public ApplicationContentResolver(Context context, ActivityThread mainThread) {
        super(context);
        mMainThread = Objects.requireNonNull(mainThread);
    }

    @Override
    protected IContentProvider acquireProvider(Context context, String auth) {
        return mMainThread.acquireProvider(context,
                ContentProvider.getAuthorityWithoutUserId(auth),
                resolveUserIdFromAuthority(auth), true);
    }
    ...
}
```

`core/java/android/app/ContextImpl.java`:3862-3884。

acquireProvider 委托 ActivityThread，stable=true 表示稳定引用（provider 进程死亡时客户端收到通知）。

## 5.2 ActivityThread.acquireProvider：缓存与跨进程

```java
public final IContentProvider acquireProvider(
        Context c, String auth, int userId, boolean stable) {
    final IContentProvider provider = acquireExistingProvider(c, auth, userId, stable);
    if (provider != null) {
        return provider;
    }

    // There is a possible race here.  Another thread may try to acquire
    // the same provider at the same time.  When this happens, we want to ensure
    // that the first one wins.
    ...
    ContentProviderHolder holder = null;
    final ProviderKey key = getGetProviderKey(auth, userId);
    try {
        synchronized (key) {
            holder = ActivityManager.getService().getContentProvider(
                    getApplicationThread(), c.getOpPackageName(), auth, userId, stable);
            // If the returned holder is non-null but its provider is null and it's not
            // local, we'll need to wait for the publishing of the provider.
            if (holder != null && holder.provider == null && !holder.mLocal) {
                ...
            }
        }
    }
    ...
}
```

`core/java/android/app/ActivityThread.java`:7687-7708。

acquireExistingProvider 先查 mProviderMap 缓存（按 (authority, userId) 键），命中直接返回，不跨进程。未命中按 ProviderKey 加锁串行化（防并发重复获取），跨进程向 AMS 索要。对端进程尚未发布完时 wait，由 notifyContentProviderPublishStatus 唤醒。拿到 holder 再走 installProvider 计数入账。同一 authority 首次访问一次 AMS 往返，之后全进程复用。

# 6. 设备保护存储与凭证保护存储

## 6.1 两种存储区

Android N 引入文件级加密（FBE）后，应用数据分两个区：凭证保护存储（credential protected，默认，用户解锁后可访问）与设备保护存储（device protected，开机即可访问，Direct Boot 模式）。

## 6.2 切换上下文

```java
@Override
public Context createDeviceProtectedStorageContext() {
    final int flags = (mFlags & ~Context.CONTEXT_CREDENTIAL_PROTECTED_STORAGE)
            | Context.CONTEXT_DEVICE_PROTECTED_STORAGE;
    return new ContextImpl(this, mMainThread, mPackageInfo, mParams,
            mAttributionSource.getAttributionTag(),
            mAttributionSource.getNext(),
            mSplitName, mToken, mUser, flags, mClassLoader, null);
}

@Override
public Context createCredentialProtectedStorageContext() {
    final int flags = (mFlags & ~Context.CONTEXT_DEVICE_PROTECTED_STORAGE)
            | Context.CONTEXT_CREDENTIAL_PROTECTED_STORAGE;
    return new ContextImpl(this, mMainThread, mPackageInfo, mParams,
            ...);
}
```

`core/java/android/app/ContextImpl.java`:3248-3266。

清一个标志位置另一个，构造器按新 flags 推断数据目录（见 01 篇第 5 节）。getDataDir 随之切到对应存储区。典型用途：Direct Boot 模式下运行的组件（如闹钟、来电）用 createDeviceProtectedStorageContext 访问开机即可用的数据。

## 6.3 构造器的存储标志推断

```java
// If creator didn't specify which storage to use, use the default
// location for application.
if ((flags & (Context.CONTEXT_CREDENTIAL_PROTECTED_STORAGE
        | Context.CONTEXT_DEVICE_PROTECTED_STORAGE)) == 0) {
    final File dataDir = packageInfo.getDataDirFile();
    if (Objects.equals(dataDir, packageInfo.getCredentialProtectedDataDirFile())) {
        flags |= Context.CONTEXT_CREDENTIAL_PROTECTED_STORAGE;
    } else if (Objects.equals(dataDir, packageInfo.getDeviceProtectedDataDirFile())) {
        flags |= Context.CONTEXT_DEVICE_PROTECTED_STORAGE;
    }
}
```

`core/java/android/app/ContextImpl.java`:3613-3623。

未显式指定时，比较默认数据目录与两个加密区目录，相等则补标志。这保证了即使调用方不传存储标志，getDataDir 也能正确分流。

# 7. 实战问题

## 7.1 SP apply 导致 ANR

apply 把落盘等待推迟到 QueuedWork.waitToFinish（3.4 节），现代应用的主线程在 onStop 后同步等盘（pre-Honeycomb 在 onPause）。大文件、频繁写入、IO 拥塞时等待超时即 ANR。缓解：减少 SP 写入频率与文件大小，拆分多个 SP 文件，关键路径用 commit 明确耗时（而非 apply 隐式等待），或改用 DataStore。

## 7.2 SP 跨进程不一致

MODE_MULTI_PROCESS 只是轮询近似（3.6 节），无通知机制。多进程共享配置应走 ContentProvider 或 MMKV 等支持跨进程的方案。

## 7.3 getFilesDir 与 getExternalFilesDir 的选择

getFilesDir 在内部存储，其他应用不可访问，卸载即清。getExternalFilesDir 在外部存储的应用私有目录，其他应用不可访问（Android 11+ 分区存储），卸载即清，但可被用户通过文件管理器看到。需要用户可见的文件（如导出的报告）用外部存储或 MediaStore；纯应用内部数据用内部存储。

## 7.4 getSharedPreferences 首次取值卡顿

构造即异步加载（3.2 节），首次 get 阻塞等加载完成。大 SP 文件（数百 KB）加载耗时可达数十毫秒。启动路径上的 SP 应提前在子线程预热，或拆分小文件。

## 7.5 存储监听器的引用模型与泄漏风险（`WeakHashMap` 与 `ContentObserver`）

```mermaid
flowchart LR
    SP["SharedPreferencesImpl.mListeners"] -->|"WeakHashMap 弱引用 Key"| L1["局部匿名监听器：GC 后回调失效"]
    CR["ContentService (system_server)"] -->|"Binder Transport 强引用"| Obs["ContentObserver：未反注册导致宿主泄漏"]
```

存储与数据观察机制存在两类典型引用问题（详见 [09b 篇第 10 节](09b-高频与现代Context泄漏全景解剖.md)）：
1. **`SharedPreferencesImpl` 的 `WeakHashMap` 引用模型**：`mListeners` 对监听器仅持弱引用。若直接传入匿名局部 Lambda 而不以成员变量保持强引用，GC 后回调将停止触发；若以成员变量持有且涉及跨生命周期缓存，则须在宿主销毁时对称反注册。
2. **`ContentObserver` 跨进程强引用**：`registerContentObserver()` 将 `IContentObserver.Stub`（`Transport`）跨进程传递至 `ContentService` 持久化持有；页面销毁时未调用 `unregisterContentObserver()` 将导致 Binder 内核强引用阻止宿主 `Activity` 回收。

# 8. 本篇小结

Context 的目录体系挂在 getDataDir 下按用途分子目录，mSync 锁内懒建，ensurePrivateDirExists 落 0771 权限（缓存目录 02771 加 gid 与 xattr），外部目录建不成求 vold 代建。makeFilename 禁路径分隔符防穿越，checkMode 在 N 起拒绝世界可读写。SharedPreferences 走二级映射缓存（name→File→SP 实例），全进程同文件单例；构造即异步加载，.bak 自愈，stat 基线侦测外部改动；apply 内存立即生效但 QueuedWork finisher 在 onStop 等关口同步等盘（ANR 链源头），commit 调用线程同步阻塞等待 fsync；MODE_MULTI_PROCESS 只是轮询近似。数据库路径支持绝对路径特判，系统包落 /data/system。ContentResolver 每 ContextImpl 各一份但 provider 句柄缓存共享于 ActivityThread，按 (authority, userId) 缓存，首次跨进程此后复用。设备保护与凭证保护存储经标志位切换，getDataDir 三选一。

---

[← 上一篇：06 Context 与资源系统](06-Context与资源系统.md) | [返回总目录](README.md) | [下一篇：08 Context 与组件启动 IPC →](08-Context与组件启动IPC.md)