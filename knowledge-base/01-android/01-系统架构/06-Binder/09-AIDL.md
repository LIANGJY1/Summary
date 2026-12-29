# 第 35 章　AIDL

[上一章](08-Parcel.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](10-ServiceManager.md)

从生成代码核对方法码、参数和异常头。版本管理可对照 AOSP 的 Stable AIDL 说明及 Android 13 的 hardware/interfaces/automotive/vehicle/aidl/Android.bp。

## 第1节　生成代码与调用方式

**Q1: [learning] asInterface 如何选择本地或远端实现？**

Java 生成代码先按接口描述符查询本地实现。找到类型匹配的实现就直接返回，否则为传入的 IBinder 创建业务代理。

以 ICounter 为例，下面按生成代码的分支说明返回结果。

1. 参数为 null 时直接返回 null。绑定失败不能靠创建代理补救。
2. Stub 构造时用 attachInterface 把自身和接口描述符关联起来。传入本地 Stub 时，queryLocalInterface 命中并通过类型检查，调用者得到原实现。
3. 传入远端 BinderProxy 时，queryLocalInterface 返回 null。生成的 ICounter.Stub.Proxy 保存这个 IBinder，等客户端真正调用 add 时再发起事务。

asInterface 本身不需要远程查询进程号。反过来，拿到业务 Proxy 也未必证明跨了进程。手写本地 Binder 若未提供匹配的接口对象，也会走代理分支，底层 transact 仍可能在当前线程执行。

依据：Android 13 的 Binder.attachInterface、Binder.queryLocalInterface、BinderProxy.queryLocalInterface 和 AIDL Java 生成器 generate_java_binder.cpp。

**Q2: [learning] AIDL、Stable AIDL 和 HIDL 有何区别？**

AIDL（Android Interface Definition Language）描述调用契约，Stable AIDL 增加版本和兼容性管理。HIDL（HAL Interface Definition Language）主要用于存量硬件接口。

1. **普通 AIDL**：适合应用或框架内部共同演进的接口。远端调用常走普通 Binder，本地实现也可直接调用。
2. **Stable AIDL**：通过快照和兼容性检查支持独立升级。跨 system/vendor 的 AIDL 硬件抽象层（HAL）还需满足供应商接口（Vendor Interface，VINTF）稳定性要求。普通应用共享一份 .aidl 文件不会自动获得版本检查。
3. **HIDL**：服务化实现常走 hwbinder，直通实现则在调用方进程加载共享库。选型应核对实际设备的接口与传输方式。

评审迁移时列出旧客户端、新服务和回滚组合。接口语言改变后，仍要验证服务实例名、版本协商以及旧客户端对新增字段的处理。

依据：AOSP《Stable AIDL》《AIDL for HALs》。

**Q3: [learning] 如何验证 AIDL 是否跨进程？**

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

**Q4: [learning] Proxy 和 Stub 如何完成同步调用？**

以 add(2) 为例，Proxy.add 把接口标识和参数写入 Parcel，Stub.onTransact 按事务码找到 add，读取参数并调用实现。客户端收到回复后先读取异常状态，再读取加法结果。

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

**Q5: [learning] transact 返回 false 表示业务失败吗？**

同步调用中，transact 返回 false 通常表示对端没有处理该事务码。业务方法返回 false 则表示事务已成功执行并返回布尔值。客户端还要先读异常状态，才能按约定读取结果。

假设同步方法为 boolean isReady()，分别考虑三种情况。

1. **方法不存在**：旧 Stub 对陌生事务码返回未处理。JavaBBinder 将未处理映射为 UNKNOWN_TRANSACTION，客户端原生桥可使 transact 返回 false。手写协议应在读取 reply 前处理这个结果。
2. **方法正常返回 false**：Stub 写入无异常状态和业务值 false。transact 本身返回 true，客户端 readException 通过后才读到 false。
3. **权限被拒**：如果 Stub 抛出的 SecurityException 被 Binder 编码进同步回复，事务可以被处理，客户端 readException 仍会抛出异常。不要把异常路径解释成业务值 false。

不同版本的 AIDL 生成器对未处理事务的检查不同。对远端 oneway，客户端没有对应的业务回复，不能靠这个布尔值协商目标方法是否存在。

依据：Android 13 的 JavaBBinder::onTransact、android_os_BinderProxy_transact、Binder.execTransactInternal 和 Parcel.readException。

**Q6: [learning] void 和 oneway 有何区别？**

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

**Q7: [learning] 本地和远程调用的线程与参数有何不同？**

命中本地实现时，调用者直接传 Java 引用并在当前线程执行。跨进程时，普通输入对象从 Parcel 恢复，远端代码由接收进程的事务线程执行。

例如接口接收一个可变的 `in` 配置，方法把音量从 3 改成 5，返回后客户端读取自己的对象。

1. 本地直调时，双方持有同一对象，客户端可能读到 5。即便声明 oneway，当前线程仍须等本地方法执行完。
2. 跨进程同步调用时，服务端修改自己的副本，客户端仍读到 3。需要返回调整结果时应显式返回新值。
3. 验证时分别运行本地和独立进程版本，记录两端进程、线程和返回后的字段。Binder 接口和共享内存具有引用或共享语义，不能套用普通值对象的结论。

依据：Android 13 的 Binder.java、BinderProxy.java 和 IPCThreadState.cpp。

## 第2节　参数方向与集合

**Q8: [learning] in、out 和 inout 有何区别？**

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

若只按学号查询，可以用 int 传入学号并直接返回 Student。oneway 没有业务回复，因此不能采用 out 或 inout。

**Q9: [learning] out 数组为何要传长度？**

Java 代理会写出已有数组的长度，使服务端能创建对应的输出数组。传入的是形状信息，原数组元素不会作为输入传递。

例如 counts 初值为两个 9，服务端收到长度为 2 的新 int 数组，各项初值为 0。服务写入 3 和 4 后，代理从回复填回原数组。若结果大小由服务决定，直接返回数组更合适。

**Q10: [learning] inout 数组为何不能靠重新赋值扩容？**

Java 传递的是引用值的副本。给方法形参重新赋值，只改变实现内部的局部变量，生成的 Stub 仍然持有原来的数组。

修改 data[0] 能改变 Stub 随后序列化的内容，执行 data = new int[8] 不能替换 Stub 的局部引用。需要变长输出时改用返回值。

**Q11: [learning] 跨进程传 List 会保留集合类型吗？**

跨进程传递的是元素序列和类型约定。生成的代码按协议重建容器，不会保留原集合的实现、比较器或同步包装。

例如客户端传不可变列表，生成的 Java 服务端可能拿到 ArrayList。若业务要求去重、排序或只读，需要在服务协议与实现中单独规定。

**Q12: [learning] AIDL 为何不宜用 Map 代替业务对象？**

Map 的键、值类型和缺失字段语义很容易脱离接口声明，不同生成后端对容器及其元素类型的支持也不同。

例如学生年龄若从整数改成字符串，双方代码仍可能编译，运行到读取时才暴露错误。跨语言接口优先声明结构化 Student 或键值条目列表，再用目标后端实际编译。

**Q13: [learning] AIDL 为何找不到自定义 Parcelable？**

AIDL 编译器需要在自己的输入和导入路径中找到类型声明。Java 类已编译只能说明 Java 工具链认识该类型。

对传统手写 Parcelable 核对包名、Student.aidl 的声明、导入路径和 Java 的 CREATOR。若改为结构化 parcelable，让生成器负责类型实现，避免同名类重复定义。

**Q14: [learning] 读取 out 参数前为何先读异常？**

服务可能在生成完整业务结果前失败。代理先解析异常状态，确认正常返回后才有依据去读业务字段。

观察 fetch 的生成代码，成功路径在 readException 后执行 readIntArray。调用失败时客户端数组可能仍保留调用前的值，不能把这些旧值当成这次查询的结果。

**Q15: [learning] 不用 AIDL 如何手写 Binder 调用？**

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

## 第3节　原生接口生成

**Q16: [learning] AIDL 会生成哪些 C++ 文件？**

平台 C++ 后端生成业务接口头文件、客户端代理头文件、服务端基类头文件和实现文件。开发者仍需实现业务、发布服务并安排接收线程。

用下面的最小接口同时观察同步返回值和单向调用。将内容保存为 `lab/ICalculator.aidl`。

```aidl
package lab;
interface ICalculator {
    int sum(int x, int y);
    oneway void reset();
}
```

使用 Android SDK Build Tools 33.0.1 的 aidl，在包含 lab 目录的工作目录执行以下命令。假设该版本的工具已加入 PATH。

```sh
mkdir -p gen/h gen/cpp gen/java
aidl --lang=cpp --min_sdk_version=33 -I. -hgen/h -ogen/cpp lab/ICalculator.aidl
aidl --lang=java --min_sdk_version=33 -I. -ogen/java lab/ICalculator.aidl
```

- `--lang` 选择生成语言，`--min_sdk_version=33` 固定目标接口级别，便于两次对照。
- `-I.` 从当前目录查找导入的接口。`-h` 指定 C++ 头文件目录，`-o` 指定对应语言源码输出目录。
- 在 `gen/h/lab` 可找到 ICalculator.h、BpCalculator.h、BnCalculator.h。在 `gen/cpp/lab` 和 `gen/java/lab` 分别查看 ICalculator.cpp 和 ICalculator.java。

生成文件不等于构建完成。平台 C++ 后端依赖 libbinder 的平台头文件和库。面向普通应用的原生接口应另行评估公开的 NDK 后端。

**Q17: [learning] C++ 求和为何同时返回状态和结果？**

平台 C++ 生成接口使用 binder::Status 表示调用状态，通过输出指针返回业务整数。调用成功时，状态为成功，输出参数才应为 3。

![根据第 014 篇调用参数与生成代码绘制的返回路径，展示状态与业务结果的区别](assets/ahao/14-sum.png)

*按 014 示例绘制，非实测日志。根据第 014 篇调用参数与生成代码绘制的返回路径，展示状态与业务结果的区别。*

1. 客户端准备结果变量，把地址传给本地业务代理。这个地址只在客户端使用。
2. 服务端分派代码创建自己的结果变量，把它的地址传给服务实现。服务完成后先写状态，成功时再写结果。
3. 客户端代理先用 Status::readFromParcel 读取状态，成功时再用 readInt32 写入客户端变量。直接把回复中的第一个 0 当成求和结果会读错。

作者第 014 篇的原始日志图无法访问。上图按源码推导，未把预期输出当作实机记录。可与第 016 篇同一求和业务的运行日志对照。

**Q18: [learning] 生成的 BnCalculator 还缺什么？**

生成的基类负责解析请求并调用接口，具体业务方法仍需由派生类实现。还要创建实例、发布它并让进程处理来件。

检查 sum 实现是否设置输出参数并返回成功状态。若只返回成功而遗漏计算，事务仍可能正常往返，因此测试必须核对非零业务结果。

**Q19: [learning] AIDL 如何统一跨语言编码？**

两端共享 AIDL 定义，由各自的生成代码按同一顺序编码类型、长度、空值和对象引用。语言里的对象布局不参与跨进程约定。

![作者示例中的 Java 与平台 C++ 类型对照，具体类型取决于生成后端](assets/ahao/24-01.png)

*阿豪《学穿 Binder》024 图 1。作者示例中的 Java 与平台 C++ 类型对照，具体类型取决于生成后端。*

例如 String 在平台 C++ 后端通常对应 String16，NDK 后端常用 std::string。跨语言传输还要核对字段顺序与外层存在标记。只对齐字段名无法保证兼容。

新接口优先用结构化 parcelable。跨语言排错时，把一端生成的写入语句与另一端的读取语句逐项配对，尤其要检查空字符串、空对象和空数组。

**Q20: [learning] 两端 Student 字段相同为何仍解码失败？**

按 024 和 025 各自的手写编码不能直接互通。Java 依次写年龄和姓名，C++ 却依次读姓名和年龄，即使对齐接口名与方法码，字段顺序仍然冲突。

假设年龄为 20，C++ 的字符串读取就可能把 20 当作码元数。应统一字段顺序、空值和外层标记，再用空姓名、中文姓名和非零年龄做双向测试。两个示例各自在本语言运行成功无法证明互通。

## 第4节　参数与错误传播

**Q21: [learning] C++ 参数为何用引用或指针？**

生成的本地函数签名用只读引用表达输入，用可写地址交付输出。跨进程传递时仍会把数据编码进 Parcel。

例如字符串列表输入映射到 `const std::vector<android::String16>&`，整数数组输出映射到 `std::vector<int32_t>*`。接收端写入的是自己的容器，代理再把回复解码到调用方容器。

**Q22: [learning] C++ 如何区分空串和 null？**

在接口中明确可空语义，由生成代码编码缺失状态。空字符串表示存在一个长度为零的值，null 表示没有值。

Build Tools 33.0.1 的平台 C++ 后端为示例的可空返回值生成 `std::optional<android::String16>`。测试应分别覆盖无值、空串和中文，不能只看打印后的字符串内容。

**Q23: [learning] C++ 如何区分 out 和 inout 指针？**

看代理在发请求前是否写出元素，再看 Stub 在调用实现前是否读入元素。单看指针类型不能区分方向。

同为整数数组，inout 的 change 要先序列化原数组，out 的 fetch 主要传目标长度。两者成功返回时都要从回复读取新内容，二者的请求成本不同。

**Q24: [learning] Java 调 C++ 的 void 方法为何读到 0？**

示例的同步 AIDL 方法没有业务返回值。正常回复开头的 0 表示没有异常，直接 readInt 读到的是回复头。

![Java 客户端调用 Native 服务后打印的 0](assets/ahao/26-01.png)

*阿豪《学穿 Binder》026 图 1。Java 客户端调用 Native 服务后打印的 0。*

调用方先判断 transact 是否受理该事务码，再用 readException 处理 Java 约定的回复头。若改成返回 int 的 sum，成功后才继续 readInt 读取和。直接读第一个整数会把正常返回的所有求和结果都误报为 0。

**Q25: [learning] C++ 如何区分通信状态、异常和返回值？**

先检查远程 transact 返回的 status_t，再用平台 C++ 的 binder::Status 解析 Java AIDL 回复头，确认成功后才读取业务字段。这三步分别回答通信是否成功、方法是否正常返回、结果是什么。

![Native 客户端打印从 Java 服务回复中读取的整数](assets/ahao/27-01.png)

*阿豪《学穿 Binder》027 图 1。Native 客户端打印从 Java 服务回复中读取的整数。*

示例中 readInt32 读取的是 Parcel 数据，不能用它代替 transact 自身的返回值。若 Java 服务拒绝访问，通信可能成功而回复携带 SecurityException。若方法声明为 void，解析成功后已经没有业务字段可读。

## 第5节　方法标识与互操作

**Q26: [learning] 如何确定首个方法的事务码？**

应检查实际接口的生成常量和对端分派分支。未显式指定编号的普通接口，首个方法通常从 FIRST_CALL_TRANSACTION 开始。

作者两个跨语言例子都选了首个无参方法。若切换到第二个带姓名的方法，除更新编号外还要按对应签名写入字符串，核对是否另有返回字段。

**Q27: [learning] 普通字符串能代替接口令牌吗？**

接口令牌除了描述符，还可能带有平台约定的请求头。普通字符串写法无法保证对端 enforceInterface 从正确的位置读取。

先比对双方描述符，再核对生成代理写头和 Stub 读头的代码。通过令牌校验只能确认协议匹配，业务访问仍要按调用身份鉴权。

**Q28: [learning] 如何定位服务名、令牌和事务码错误？**

服务名错误通常在查找阶段暴露，描述符错误通常在接口校验时暴露，事务码错误则可能进入未知方法分支或另一个已存在的方法。

按顺序记录查找结果、transact 状态、异常头和业务值。若换错编号后仍有正常回复，应在服务端记录实际进入的方法，避免把能读到一个整数当作互调成功。

**Q29: [learning] Java 和 C++ 互调必须手写事务吗？**

不需要。两端能从同一份 AIDL 生成匹配的接口时，各自使用本语言代理即可。手写方式适合对照协议或适配已有的非标准接口。

验证时先让生成的代理完成非零求和，再只替换一端为手写版本。这样能把问题限定在请求头、编号、参数编码和回复解析中的一侧。

**Q30: [learning] 如何验证双端 AIDL 生成代码？**

把同一个文件分别交给 Java 和平台 C++ 后端，逐个配对代理写入与 Stub 读取。测试时只改变一个参数方向，观察哪一段生成代码随之变化。

下例使用 Android SDK Build Tools 33.0.1，生成命令与文件位置见本题示例。

将下列接口保存为 `lab/IProbe.aidl`。

```aidl
package lab;
interface IProbe {
 void fetch(in List<String> names, out int[] counts);
 void change(inout int[] data);
 @nullable String find(String key);
 oneway void clear();
}
```

在文件所在的 lab 目录的上一级运行。假设上述版本的 aidl 已加入 PATH。

```sh
mkdir -p java h cpp
aidl --lang=java --min_sdk_version=33 -I. -ojava lab/IProbe.aidl
aidl --lang=cpp --min_sdk_version=33 -I. -hh -ocpp lab/IProbe.aidl
```

两次生成使用相同的最低接口级别 33 和当前目录导入路径。-o 后面是实现输出目录，-h 后面的 h 是 C++ 头文件目录。比较 java/lab/IProbe.java、h/lab/IProbe.h 和 cpp/lab/IProbe.cpp。

| 方法 | Java 端观察点 | 平台 C++ 端观察点 |
|---|---|---|
| fetch | 写名称列表和目标数组长度，返回后读入原数组 | 名称用只读向量引用，计数用向量指针 |
| change | 请求写入原数组，回复再读回 | 同一参数既读取初值又承接输出 |
| find | null 和空字符串分别测试 | optional 的有值状态和字符串长度分别判断 |
| clear | FLAG_ONEWAY，不读业务回复 | 检查提交状态，不等待业务返回值 |

编译只能验证签名和编组代码。实际互调还需要平台构建、可用的服务端实现及两个进程间的运行验证。

**Q31: [learning] 无参调用成功能证明类型兼容吗？**

无参调用只覆盖目标查找、请求头、方法分派和状态回复，没有实际验证字段顺序、数组长度、空值和返回对象。

逐步加入非零求和、含中文的可空字符串、空数组和带引用的对象，每次比较发送值与接收值。若只有自定义对象失败，优先比较两端手写序列化及外层存在标记。

## 第6节　接口演进与版本兼容

**Q32: [learning] 调整方法顺序为何会调错接口？**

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

**Q33: [learning] 新增方法和字段如何兼容旧版？**

保留既有事务码和字段含义，新增能力必须允许旧端缺失。Stable AIDL 可以根据接口版本选择方法，结构化数据通过尾部追加和默认值兼容。

1. 新客户端调用旧服务时，先用 getInterfaceVersion 确认能力，缺失时选旧方法或报告不支持。未知事务无法当成业务返回 false，普通未版本化接口也不能假设有版本查询。
2. 新服务读取旧请求时，新增字段取声明的默认值。旧端读取新结构时，生成代码按结构长度跳过未知尾部。手写 Parcelable 若没有边界信息，直接追加字段可能错读后续参数。
3. 用两组交叉版本分别验证旧方法、缺省字段和新方法降级。服务重连后按新代理重新判断版本，避免沿用上一实例的能力。

依据：AOSP《Stable AIDL》的版本化接口与结构化类型说明。

**Q34: [learning] Stable AIDL 如何冻结接口？**

用 aidl_interface 保存接口快照。更新开发快照供审查，冻结时再生成编号版本。以 Android 13 的平台模块 foo 为例，在已选定产品的构建环境中执行以下步骤。

1. 运行 `m foo-update-api`，核对 `aidl_api/foo/current/` 中的接口差异和兼容性检查结果。
2. 确认本次接口可以发布后运行 `m foo-freeze-api`，检查新编号目录、哈希和模块版本记录。
3. 重新构建依赖该接口的模块，确认选用预期版本。后续变更从开发快照继续，保留已发布版本。

依据为 AOSP《Stable AIDL》。

**Q35: [learning] 接口版本和哈希分别验证什么？**

getInterfaceVersion 用于判断对端具备哪个版本的契约，getInterfaceHash 用于核对接口定义的指纹。哈希不能按大小判断版本先后。

新客户端调用新增能力前，先按版本判断并准备降级路径。指纹与预期不符时对照两侧构建产物、冻结快照和实际连接实例，不要用设备系统版本猜接口版本。

**Q36: [learning] Stable AIDL 如何升级枚举？**

新增枚举值时，应让旧消费者对未知值有明确处理策略。字段能被读取不代表旧业务理解新增状态。

假设空调模式新增自动除雾，旧界面应显示未知或不支持，并保留已有可用状态。不能把未知数值默认为关闭，更不能据此自动发出关闭指令。

**Q37: [learning] AIDL 如何表达互斥的数据类型？**

union 通过标签标识当前有效成员，适合表达多种结果中只出现一种的情形。读取时先按标签分支，再访问对应字段。

若要在已部署的接口增加新成员，先确认旧端能否理解新标签。能力未协商前避免发送新变体，不能把结构化对象追加字段的规则直接套到 union 上。

**Q38: [learning] AIDL 默认实现能替代版本协商吗？**

不能。生成后端及配置可能允许未知事务走已设置的默认实现，但该分支不能证明远端实际执行了新能力。

例如旧版服务不支持新车控指令，客户端默认实现不应直接返回执行成功。先按能力选择接口，再区分不支持、传输失败与业务拒绝。
