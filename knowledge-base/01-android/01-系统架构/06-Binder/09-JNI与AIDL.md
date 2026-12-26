# Java、JNI 映射与 AIDL 契约

**Q1: [learning] Java Stub 和 BinderProxy 在原生层分别对应什么对象？**

JNI（Java Native Interface）负责同一进程中 Java 对象与原生 Binder 对象的衔接。真正跨进程的是驱动路由的事务。

1. **服务端导出**：Java Stub 继承 Binder。ibinderForJavaObject 通过 JavaBBinderHolder 取得原生 JavaBBinder，后者持有 Java 对象的全局引用。
2. **客户端接收**：远端对象在本进程可表示为持有 handle 的 BpBinder，javaObjectForIBinder 为其取得 Java BinderProxy。生成的接口 Proxy 再包装这个 IBinder。
3. **发起调用**：Proxy 写入 Parcel → BinderProxy.transactNative → BpBinder::transact → IPCThreadState 提交事务。驱动按客户端的 handle 定位服务端节点。
4. **分派调用**：接收线程先用 target.ptr 对应的弱引用控制块尝试取得强引用，再通过 cookie 找到本进程的 BBinder。JavaBBinder::onTransact 经 JNI 进入 Binder.execTransact，由 Stub.onTransact 解码并调用实现。

下图左侧从上往下跟踪客户端请求，右侧从下往上跟踪服务端分派。图中的 Holder 管理包装对象，实际收到事务并调用 Java 实现的是 JavaBBinder。

![客户端 Proxy 经 BinderProxy 和 BpBinder 发起请求，服务端 JavaBBinder 回到 Stub](assets/09-java-jni-native-bridge.png)

图源：[AndroidBinder 第九章](../../../../docs/others/framework/AndroidBinder/09-Java与JNI映射.md)。

依据：Android 13 的 frameworks/base/core/jni/android_util_Binder.cpp、frameworks/native/libs/binder/BpBinder.cpp。

**Q2: [learning] JavaBBinderHolder 为什么用弱引用保存 JavaBBinder？**

JavaBBinder 已通过全局引用保活 Java Binder。若 Java 对象关联的 Holder 又长期强持有 JavaBBinder，三者会互相保活，即使没有外部使用者也难以释放。

1. 导出时 Holder 在锁内尝试把弱引用提升为强引用。成功就复用原包装对象，失败才根据 Java 对象重新创建。
2. 原生侧仍有强引用时，JavaBBinder 能把请求派发给有效的 Java 实现。最后的强引用释放后，包装对象析构并删除全局引用。
3. Java 业务代码若仍持有 Stub，下一次导出可以重新创建包装对象。弱引用解决这一处持有环，不能自动释放业务注册表保存的监听器。

依据：Android 13 的 frameworks/base/core/jni/android_util_Binder.cpp。

**Q3: [learning] 普通 AIDL、Stable AIDL 与 HIDL 在接口稳定性和传输模型上有什么区别？**

AIDL（Android Interface Definition Language）描述调用契约，Stable AIDL 增加版本和兼容性管理。HIDL（HAL Interface Definition Language）主要用于存量硬件接口。

1. **普通 AIDL**：适合应用或框架内部共同演进的接口。远端调用常走普通 Binder，本地实现也可直接调用。
2. **Stable AIDL**：通过快照和兼容性检查支持独立升级。跨 system/vendor 的 AIDL 硬件抽象层（HAL）还需满足供应商接口（Vendor Interface，VINTF）稳定性要求。普通应用共享一份 .aidl 文件不会自动获得版本检查。
3. **HIDL**：服务化实现常走 hwbinder，直通实现则在调用方进程加载共享库。选型应核对实际设备的接口与传输方式。

依据：AOSP《Stable AIDL》《AIDL for HALs》。

**Q4: [learning] 怎样用同一份 AIDL 验证本地调用和跨进程调用？**

用同一份接口、同一份服务实现和同一个客户端，只改变清单里的进程配置。用服务端进程号、调用线程和返回值验证路径，避免拿本地直调结果推断远程行为。

以下代码用于启用 AIDL 的 Android 应用模块。Android Gradle Plugin 8.0 默认关闭 AIDL，使用该版本时在模块的 android.buildFeatures 中设置 `aidl = true`。示例以 Android 13 为目标，客户端和服务在同一个安装包内。

在 `src/main/aidl/lab/ICounter.aidl` 声明同步加法和单向清零。计数初始值为零。

```aidl
package lab;
interface ICounter {
    int add(int delta);
    oneway void reset();
}
```

在 `src/main/java/lab/CounterService.java` 返回同一个 Stub。多个远程请求可能并发执行，AtomicInteger 使一次加法和取新值成为原子操作。

```java
package lab;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;
import java.util.concurrent.atomic.AtomicInteger;

public final class CounterService extends Service {
    private final AtomicInteger value = new AtomicInteger();
    private final ICounter.Stub endpoint = new ICounter.Stub() {
        @Override public int add(int delta) {
            Log.i("Counter", "add pid=" + Process.myPid()
                    + " tid=" + Process.myTid());
            return value.addAndGet(delta);
        }
        @Override public void reset() {
            value.set(0);
        }
    };

    @Override public IBinder onBind(Intent intent) {
        return endpoint;
    }
}
```

在清单的 application 元素内注册服务。完整类名避免依赖模块命名空间，exported 关闭外部应用绑定，冒号前缀使服务运行在应用私有进程。

```xml
<service android:name="lab.CounterService"
    android:exported="false"
    android:process=":counter" />
```

在 `src/main/java/lab/CounterActivity.java` 中绑定。在同一 application 中加入 `<activity android:name="lab.CounterActivity" android:exported="false" />`，从测试应用已有的 Activity 调用 `startActivity(new Intent(this, lab.CounterActivity.class))`。示例只记录返回值，避免旧连接完成后回写界面。

```java
package lab;

import android.app.Activity;
import android.content.*;
import android.os.*;
import android.util.Log;
import java.util.concurrent.*;

public final class CounterActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder b) {
            ICounter counter = ICounter.Stub.asInterface(b);
            worker.execute(() -> {
                try {
                    Log.i("Counter", "call pid=" + android.os.Process.myPid()
                            + " tid=" + android.os.Process.myTid());
                    Log.i("Counter", "value=" + counter.add(2));
                } catch (RemoteException e) {
                    Log.e("Counter", "add failed", e);
                }
            });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            Log.i("Counter", "disconnected");
        }
    };

    @Override protected void onStart() {
        super.onStart();
        if (!bindService(new Intent(this, CounterService.class),
                connection, BIND_AUTO_CREATE)) {
            Log.e("Counter", "bind failed");
        }
    }
    @Override protected void onStop() {
        unbindService(connection);
        super.onStop();
    }
    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
```

1. 全新启动服务，用 `adb logcat -s Counter` 只看示例标签。首次调用应返回 2，call 与 add 的进程号不同。普通绑定回调在客户端主线程，示例把同步调用放到了工作线程。
2. 只移除服务的 process 属性，重新安装运行。假设应用默认进程未另行设置，call 与 add 应有相同的进程号和线程号，首次返回值仍是 2。
3. 重新进入页面前若服务实例仍存活，返回值可能继续累加。解绑不会取消已发出的事务，shutdown 也允许已提交任务执行完。该例验证调用路径，不实现长期订阅恢复。

依据：Android Developers《Android Interface Definition Language》《Bound services》以及 Android 13 的 Context.bindService、LoadedApk.ServiceDispatcher。

**Q5: [learning] AIDL 怎样把 add(2) 编成事务并读回结果？**

先确定 asInterface 是否走 Proxy，再对照 Proxy.add 和 Stub.onTransact 的同一事务码。按写入与读取顺序配对，才能区分接口头、业务值和异常状态。

以包名 lab、首个方法为 int add(int delta) 的 ICounter 为例。以下摘录来自 Android SDK Build Tools 33.0.1 的 Java 后端，最低接口级别设为 33。

客户端 Proxy.add 在 try 内发送参数并读取结果。

```java
_data.writeInterfaceToken(DESCRIPTOR);
_data.writeInt(delta);
boolean _status = mRemote.transact(Stub.TRANSACTION_add, _data, _reply, 0);
_reply.readException();
_result = _reply.readInt();
```

服务端先对业务事务执行 enforceInterface，再进入以下分支。

```java
case TRANSACTION_add:
{
  int _arg0;
  _arg0 = data.readInt();
  data.enforceNoDataAvail();
  int _result = this.add(_arg0);
  reply.writeNoException();
  reply.writeInt(_result);
  break;
}
```

- **选择方法**：描述符为 lab.ICounter，事务码为 IBinder.FIRST_CALL_TRANSACTION 加 0。方法名没有作为字符串参数逐次发送。
- **读取请求**：接口头由 writeInterfaceToken 和 enforceInterface 配对，不能用普通 writeString 代替。读完整数后，enforceNoDataAvail 检查剩余未读数据，发现多余字段时实现可能根本没有被调用。
- **读取回复**：若计数原为 5，服务先写成功状态再写 7。客户端先 readException 消费状态结构，才读到 7。直接读第一个整数可能把正常状态码 0 当成结果。
- **判断成功**：transact 的布尔值描述是否处理该事务，不能当成计数结果。该版本这份普通接口生成代码没有显式检查 _status，不能假定旧服务遇到新方法会自动走默认实现。

依据：示例 ICounter.aidl 的 Java 生成物、Android 13 的 Parcel.java 和 system/tools/aidl/generate_java_binder.cpp。

**Q6: [learning] transact 返回 false、方法返回 false 和 readException 抛错有什么区别？**

同步调用中，transact 的布尔值描述事务是否得到处理，readException 负责检查服务端异常。业务布尔值要在确认回复无异常后另行读取。

假设同步方法为 boolean isReady()，分别考虑三种情况。

1. **方法不存在**：旧 Stub 对陌生事务码返回未处理。JavaBBinder 将未处理映射为 UNKNOWN_TRANSACTION，客户端原生桥可使 transact 返回 false。手写协议应在读取 reply 前处理这个结果。
2. **方法正常返回 false**：Stub 写入无异常状态和业务值 false。transact 本身返回 true，客户端 readException 通过后才读到 false。
3. **权限被拒**：如果 Stub 抛出的 SecurityException 被 Binder 编码进同步回复，事务可以被处理，客户端 readException 仍会抛出异常。不要把异常路径解释成业务值 false。

不同版本的 AIDL 生成器对未处理事务的检查不同。对远端 oneway，客户端没有对应的业务回复，不能靠这个布尔值协商目标方法是否存在。

依据：Android 13 的 JavaBBinder::onTransact、android_os_BinderProxy_transact、Binder.execTransactInternal 和 Parcel.readException。

**Q7: [learning] void 方法会阻塞吗？oneway 为什么不能带输出参数？**

void 只表示业务方法没有返回值，普通远程 void 仍等待同步回复。oneway 没有承载返回值、输出参数和服务异常的回复通道。

用同一个 ICounter 分别编译以下声明，每轮只保留表中的一个方法。Android SDK Build Tools 33.0.1 的 Java 后端给出如下结果。

| 方法声明 | 编译结果 | 客户端行为 |
|---|---|---|
| `void reset();` | 通过 | 有回复，读取异常状态 |
| `oneway void reset();` | 通过 | 空回复参数，FLAG_ONEWAY |
| `oneway int add(int delta);` | 拒绝 | 不允许返回值 |
| `oneway void read(out int[] result);` | 拒绝 | 不允许输出参数 |

若调用者需要确认清零已经生效，可以把 reset 设计成同步方法。若耗时长，可让请求携带编号，通过另一个回调对象报告完成。仅把方法改成 void 无法解决主线程等待。

依据：AOSP《AIDL language》与 Android SDK Build Tools 33.0.1 的 aidl 编译诊断。

**Q8: [learning] 同一个 AIDL 接口改成独立进程后，为什么参数修改和线程行为都变了？**

命中本地实现时，调用者直接传 Java 引用并在当前线程执行。跨进程时，普通输入对象从 Parcel 恢复，远端代码由接收进程的事务线程执行。

例如接口接收一个可变的 `in` 配置，方法把音量从 3 改成 5，返回后客户端读取自己的对象。

1. 本地直调时，双方持有同一对象，客户端可能读到 5。即便声明 oneway，当前线程仍须等本地方法执行完。
2. 跨进程同步调用时，服务端修改自己的副本，客户端仍读到 3。需要返回调整结果时应显式返回新值。
3. 验证时分别运行本地和独立进程版本，记录两端进程、线程和返回后的字段。Binder 接口和共享内存具有引用或共享语义，不能套用普通值对象的结论。

依据：Android 13 的 Binder.java、BinderProxy.java 和 IPCThreadState.cpp。

**Q9: [learning] AIDL 的 in、out、inout 到底传什么，为什么 out 数组还要客户端指定长度？**

in 把输入传给服务，out 把服务写入的结果带回客户端，inout 两个方向都传。方向描述编组契约，不等于 Java 的只读限制，也不表示两端共享同一对象。

假设客户端准备了内容为 [4, 5] 的 int 数组，服务方法先读取第一个值，再把第一个值设成 9。以下比较 Java 远程同步调用，数组非空，调用成功。

| 参数声明 | 服务首次读到 | 客户端调用后 | 请求中与数组有关的内容 |
|---|---:|---|---|
| `in int[] x` | 4 | [4, 5] | 长度和元素 |
| `out int[] x` | 0 | [9, 0] | 所需长度 |
| `inout int[] x` | 4 | [9, 5] | 长度和元素 |

out 数组由 Stub 按请求给定的长度新建，初始元素为零。回复写回客户端原有数组，因此服务不能靠给形参重新赋一个更长数组改变客户端容量。可变长度结果更适合作为方法返回值，或定义包含有效数量和状态的结果对象。

原语、String 和接口类型按输入传递。接口参数即便是输入，也能被服务拿来反向调用。对本地直接调用，生成的复制步骤没有执行，服务修改输入数组也可能影响调用方。

依据：Android 13 的 system/tools/aidl/generate_java_binder.cpp、generate_java.cpp 以及 Parcel.readIntArray。

**Q10: [learning] 客户端和服务端都能编译，为什么一次接口重排可能让加法变成查询？**

未显式分配方法编号时，方法在接口中的声明顺序影响事务码。两端包名与接口名相同只能通过接口标识校验，不能保证它们对同一个整数的解释一致。

对同一个 lab.ICounter，分别生成两个版本。旧版依次声明 add(int delta)、reset()，新版在最前面插入 int read()。下表是相对 FIRST_CALL_TRANSACTION 的偏移。

| 偏移 | 旧版 | 新版 |
|---|---|---|
| 0 | add | read |
| 1 | reset | add |
| 2 | 未定义 | reset |

旧客户端调用 add(2)，新版 Stub 按 0 进入 read。Build Tools 33.0.1 在这个无参分支没有生成参数读取检查，read 可能返回一个完全合法的整数。于是客户端能解包、没有崩溃，计数却没变。其他签名组合还可能在解包时失败。

验证时保留旧客户端安装包，只升级服务，核对服务真正进入的方法和计数变化。发布时固定已发布方法的编号，增加能力时追加并协商支持范围。不能只对照两个源码仓库的最新接口。

依据：Android SDK Build Tools 33.0.1 对两个版本的 ICounter.aidl 生成的 TRANSACTION 常量和 Stub.onTransact。

**Q11: [learning] 新增 AIDL 方法和字段后，新旧客户端怎样混用？**

保留既有事务码和字段含义，新增能力必须允许旧端缺失。Stable AIDL 可以根据接口版本选择方法，结构化数据通过尾部追加和默认值兼容。

1. 新客户端调用旧服务时，先用 getInterfaceVersion 确认能力，缺失时选旧方法或报告不支持。未知事务无法当成业务返回 false，普通未版本化接口也不能假设有版本查询。
2. 新服务读取旧请求时，新增字段取声明的默认值。旧端读取新结构时，生成代码按结构长度跳过未知尾部。手写 Parcelable 若没有边界信息，直接追加字段可能错读后续参数。
3. 用两组交叉版本分别验证旧方法、缺省字段和新方法降级。服务重连后按新代理重新判断版本，避免沿用上一实例的能力。

依据：AOSP《Stable AIDL》的版本化接口与结构化类型说明。

**Q12: [learning] 为什么 oneway 能取得调用 UID，却拿不到可靠的 PID？**

内核驱动根据发送进程记录有效用户标识（User ID，UID），交付时另行解析发送线程所属的进程号（Process ID，PID）。单向事务不需要保留原线程等待回复，因此接收者不能依赖发送进程号。

1. **发送时**：Linux 5.15 的 binder_transaction 从发送进程任务取得 sender_euid。对于需要回复的同步请求，驱动还保留发起线程关系。普通业务 Parcel 自报的 uid 字段不会覆盖驱动填的身份。
2. **交付时**：binder_thread_read 填 sender_euid，并在能取得发送线程时按目标进程可见的命名空间转换进程号。无法取得时 sender_pid 为 0。即便同步调用，进程号也有生命周期和复用问题。
3. **分派时**：IPCThreadState::executeCommand 暂存当前身份，装入 tr.sender_pid 和 tr.sender_euid。Java 的 Binder.getCallingUid、getCallingPid 通过本地桥读取这些线程状态，处理完后恢复外层身份。

对照验证时，让真正的独立进程分别调用同步和 oneway 方法，在 Stub 入口记录自身及来访 UID、PID。应用私有进程常与主进程共享 UID，不能因为 UID 相同就认定是本地直调。若要验证跨应用身份，使用不同 UID 的测试应用。

依据：Linux 5.15 的 binder_transaction、binder_thread_read，Android 13 的 IPCThreadState.cpp 与 Binder.getCallingPid 文档。

**Q13: [learning] A 调 B 再调 C，C 看到谁的身份？切到后台后呢？**

若两跳都跨进程，C 看到直接调用者 B。若 C 是 B 进程里的本地实现，当前线程可能仍携带 A 的来访身份，切到普通后台线程则通常只看到本进程身份。

1. **远端调用**：调用方传入的包名需要核对与 UID 的归属关系。接口描述符只能协助校验协议，不能证明权限。进程号可复用，oneway 也拿不到可靠的发送进程号。
2. **线程切换**：普通执行器线程没有原事务上下文，此时 getCallingUid 通常读到服务自己的 UID。权限可能变化的延迟操作还需在执行前按原主体复核。
3. **委托调用**：若 C 需要依据最初的 A 做决策，B 应先核验 A，再按双方认可的委托协议传递必要信息。不能让任意调用者填一个整数就代表另一个主体。

依据：Android 13 的 Binder.java、BinderProxy.java 和 IPCThreadState.cpp。

**Q14: [learning] 什么时候需要 clearCallingIdentity，为什么要在原线程恢复？**

服务已完成来访者权限检查，且接下来的本地操作确实应以服务自身身份运行时，才临时清除身份。它修改当前线程的调用上下文，恢复也必须在该线程完成。

例如系统服务要执行一个按调用身份做检查的本地查询，可把已授权且不切换线程的同步操作限定在以下 Java 方法中。

```java
static void runAsService(Runnable operation) {
    long token = android.os.Binder.clearCallingIdentity();
    try {
        operation.run();
    } finally {
        android.os.Binder.restoreCallingIdentity(token);
    }
}
```

在来自其他 UID 的同步事务内，传入记录 Binder.getCallingUid 的操作，应读到服务 UID。操作抛异常时 finally 仍恢复原身份。嵌套使用时按相反顺序恢复，不能把 token 交给另一个线程。

依据：Android 13 的 Binder.java、BinderProxy.java 和 IPCThreadState.cpp。

**Q15: [learning] 只在 onBind 或 onTransact 做鉴权，能覆盖所有敏感调用吗？**

不能，绑定后引用仍可能转交其他进程，本地直调也可以绕过 onTransact。敏感操作要在实际业务入口核对调用身份与资源归属。

以应用 A 绑定服务 B，再把业务引用传给 C 为例，假设平台策略允许这次引用转交。

1. B 的 Service.onBind 在组件生命周期分派中执行。此时不能靠 Binder.getCallingUid 还原最初请求绑定的 A，更不能把这个值缓存成所有后续调用者。
2. C 直接远程调用 B 时，B 当前看到的是 C。若 A 代 C 发起请求，B 看到 A。两种模型的授权责任不同，不能信任参数里自报的包名或用户号。
3. B 内部直接调用本地实现时，可能没有远程事务，也可能仍处于另一个入站事务中。应把授权判断提取到公共业务入口，内部可信操作走明确的内部路径。

测试时分别覆盖有权限调用者、无权限调用者、同进程直接调用和经中间服务代调。记录拒绝发生在绑定、调用还是资源检查阶段，并验证拒绝后没有业务副作用。

依据：Android 13 的 ActivityThread.handleBindService、Binder.getCallingUid、Binder.queryLocalInterface 与 AIDL 生成的 Stub.asInterface。

**Q16: [learning] Binder 回调为什么不需要客户端注册成系统服务？**

客户端把回调 Stub 当作参数送给服务，服务得到可调用的反向引用。此后服务是这笔回调事务的发起方，原客户端是接收方。

1. 客户端创建监听器并调用 register。生成代码把监听器的 asBinder 结果写入请求，驱动为服务端建立相应引用。
2. 服务端 Stub 读出强 Binder 引用，用回调接口的 asInterface 取得可调用对象。保存这个接口不代表保存了客户端 Java 实现的副本。
3. 状态变化时服务调用监听器。跨进程时客户端线程负责分派，本地调用则可能直接执行。若服务在同步请求中立刻同步回调，还可能重入原调用线程。界面操作应明确指定主线程。

回调是否异步由回调方法自身的契约决定。把注册方法声明为 oneway，不能改变另一个接口上通知方法的同步语义。

依据：Android 13 的 Parcel.writeStrongInterface、readStrongBinder、AIDL Java 生成器与 Linux 5.15 的 binder_translate_binder。

**Q17: [learning] 第一条回调比 register 返回更早，怎样避免丢失初始状态？**

服务在 register 内就可以调用监听器，通知可能重入原线程或由客户端其他线程处理。客户端应在发起注册前准备好接收状态。

假设客户端先调用 register，返回后才给成员 listenerState 赋值。服务保存监听器后立即回调当前状态，此时回调读到的仍可能是空值。

1. 先创建订阅对象和本地代次，安装接收逻辑，再发起注册。调用期间不持有回调入口需要的业务锁。
2. 若注册既返回初始快照又推增量，服务应约定二者的版本关系。客户端可先暂存增量，再应用快照和更新版本的增量。发现版本缺口时重新拉取。
3. 注册失败或页面关闭时撤销对应代次。远端可能已收到请求，仍应按订阅标识清理。旧回调到达时，不能修改新订阅。

验证时令服务在 register 返回前主动回调，再分别延迟同步回复和首个增量。断言最终状态取决于业务版本，而非到达顺序。

依据：AOSP《Handle threads》中的嵌套调用与重入语义。快照版本为示例接口约定。

**Q18: [learning] 多个客户端订阅同一服务时，RemoteCallbackList 能解决哪些竞态？**

RemoteCallbackList 按回调的底层 Binder 管理注册、监听远端死亡并在广播时取得快照。业务仍要处理并发广播、迟到通知和慢客户端。

1. 同一 Binder 重复注册会替换记录。若一个监听器订阅多个主题，应另外维护订阅集合，避免注销一个主题时误删其他主题。
2. 在串行执行器上调用 beginBroadcast，按返回数量用 getBroadcastItem 读取回调，逐个处理 RemoteException，并在 finally 中调用 finishBroadcast。调用外部代码时释放业务锁。
3. 注销无法撤回快照中已取出的回调。客户端可用订阅代次丢弃迟到通知。复现时在取得快照后注销，再观察本轮与下一轮，只有下一轮应排除该注册。

依据：Android 13 的 frameworks/base/core/java/android/os/RemoteCallbackList.java。

**Q19: [learning] 不同进程各有一个单例，为什么服务端注册的监听器在应用里查不到？**

Java 静态字段和单例属于各自进程内的运行环境。相同包名、相同类名甚至相同用户标识都不会让两个进程共享同一张 Java 注册表。

1. 主进程调用 ListenerRegistry.getInstance().register，把对象存进主进程的集合。独立进程执行同一句 getInstance 时，会从自己的类状态取得集合。应用的 Application 初始化也可能在两个进程各执行一次。
2. 让服务进程拥有权威注册表，客户端通过 AIDL 把回调 Binder 交给服务。按需把状态作为不可变快照返回，避免用客户端本地对象地址表示远端订阅。
3. 分别在构造单例、写入集合和读取集合时记录进程号、注册编号与集合大小。只比较对象哈希值不能跨进程证明相同或不同。杀掉服务进程后还要验证客户端能重建订阅。

若两个入口确实在同一进程，再检查类加载器和注册时序。移除 process 属性会改变隔离和崩溃边界，不能把一次本地复现成功当作跨进程修复。

依据：Android Developers《Processes and threads overview》《Android Interface Definition Language》。

**Q20: [learning] 不依赖 AIDL，如何手写一个能调用 add(2) 的最小 Java Binder 协议？**

双方要约定接口标识、方法编号、字段顺序和回复格式。客户端向 IBinder 提交数据，服务端按 code 分派，未知事务留给父类。

以 Android 13 为例，在 `lab/ManualCounter.java` 中定义服务端和调用函数。该例用于应用内部测试，未增加跨应用授权策略。

```java
package lab;

import android.os.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class ManualCounter extends Binder {
    private static final String NAME = "lab.ManualCounter";
    private static final int ADD = IBinder.FIRST_CALL_TRANSACTION;
    private final AtomicInteger value = new AtomicInteger();

    public ManualCounter() {
        attachInterface(null, NAME);
    }

    @Override protected boolean onTransact(int code, Parcel in,
            Parcel out, int flags) throws RemoteException {
        if (code != ADD) return super.onTransact(code, in, out, flags);
        if ((flags & IBinder.FLAG_ONEWAY) != 0 || out == null) return false;
        in.enforceInterface(NAME);
        int delta = in.readInt();
        in.enforceNoDataAvail();
        int result = value.addAndGet(delta);
        out.writeNoException();
        out.writeInt(result);
        return true;
    }

    public static int add(IBinder target, int delta) throws RemoteException {
        Parcel in = Parcel.obtain();
        Parcel out = Parcel.obtain();
        try {
            in.writeInterfaceToken(NAME);
            in.writeInt(delta);
            if (!target.transact(ADD, in, out, 0)) {
                throw new RemoteException("Unknown ADD transaction");
            }
            out.readException();
            return out.readInt();
        } finally {
            out.recycle();
            in.recycle();
        }
    }
}
```

1. 本地执行 `ManualCounter.add(new ManualCounter(), 2)`，新实例初值为 0，预期结果为 2。这里也经过 onTransact，但仍在当前线程。
2. 在独立进程的 Service 中保存一个 ManualCounter 实例，由 onBind 返回它。客户端在工作线程对收到的同一 IBinder 连续调用两次 add(2)，无其他写入时结果应为 2 和 4。
3. 把客户端描述符改错，服务在 enforceInterface 拒绝。写完 delta 后额外写一个整数，服务在 enforceNoDataAvail 拒绝。两种情况下都应验证计数没有增长。

示例通过 attachInterface 注册描述符，没有提供本地业务接口对象，因而不演示 asInterface 的直调优化。正式接口还需要维护编号兼容、权限、死亡与并发契约。

依据：Android 13 的 IBinder.transact、Binder.onTransact、Parcel.enforceInterface、enforceNoDataAvail 和 readException。
