# 10. JNI 与 Native 边界：Java 和 C/C++ 对话的三大红线

> 在 Android 里，画界面（Skia/OpenGL）、跨进程（Binder）、解码大图（Bitmap Native 像素堆）底层全是 C/C++，它们和你的 Java/Kotlin 代码之间靠 **JNI（Java Native Interface）** 传话。**为什么 C++ 绝对不能直接保存 Java 对象的内存地址？为什么 `JNIEnv*` 跨线程一用就崩？为什么一段 C++ 死循环或慢速 IO 会把整个 App 的 UI 线程一起卡死？**本章以“Java 调 C++ 处理一个 `String`”为主线，讲透跨界开发的三条保命红线。

---

## 10.1 第一条红线：`JNIEnv*` 线程私有，绝对不能存全局跨线程用

当 Java 调用一个 `native` 方法进入 C++ 时，ART 会自动递给你两个指针参数：`JNIEnv* env` 和 `jobject thiz`。

1. **函数怎么找到对应的 C++ 实现？（静态注册 vs 动态注册）**
   - **静态注册**：把 C++ 函数起一个超长名字（如 `Java_com_demo_MainActivity_nativeDecode`），首次调用时靠 `dlsym` 去 `.so` 符号表里现场搜索——慢，且一混淆改名就找不到。
   - **动态注册（Android Framework 标配）**：在 `.so` 加载时的 `JNI_OnLoad()` 里直接调用 `RegisterNatives()`，把 Java 方法名和 C++ 函数指针一次性绑死，启动快且不怕混淆。
2. **为什么严禁把 `JNIEnv*` 存进 C++ 全局变量？**
   - **`JNIEnv*` 是当前线程的专属工作台**（里面挂着本线程的局部引用表、异常状态槽）。
   - **反例**：主线程调用 JNI 时，C++ 把主线程的 `JNIEnv*` 存进了全局变量，等后台 C++ 下载线程完事后拿这个 `JNIEnv*` 回调 Java——直接破坏引用表引发原生段错误崩溃（`SIGSEGV`）！
   - **正例**：全局只缓存整个进程唯一的 **`JavaVM*`**；后台 C++ 线程要回调 Java 前，先调 `vm->AttachCurrentThread(&env, nullptr)` 领一张自己专属的 `JNIEnv*`，回调完调 `DetachCurrentThread()` 归还。

---

## 10.2 第二条红线：C++ 绝不能存 Java 对象的裸指针，且必须防两类引用泄漏

### 为什么不能直接拿 Java 对象的内存地址？

想一想第 07 篇刚讲的 **ART 并发复制 GC**：GC 随时会把堆里的 `User`、`String` 对象从旧房间（From-Space）搬到新房间（To-Space）！如果 C++ 手里攥着的是旧房间的裸内存地址，下一毫秒对象搬走了，C++ 再去读写就会直接野指针崩溃！

因此 JNI 规定：**C++ 只能拿“间接门牌号（引用句柄）”**，对象搬家时由 ART 统一更新门牌背后的真实地址。门牌分三种：

| 引用类型 | 什么时候释放 | 线上高频事故（反例）与正确写法（正例） |
| --- | --- | --- |
| **局部引用（`LocalRef`）** | 本次 JNI 函数返回 Java 时自动批量释放 | **反例**：C++ 在 `for` 循环里处理 1000 帧图像，每次都调 `NewStringUTF()` 却不释放，撑爆局部引用表上限直接崩（**`JNI local reference table overflow`**）；**正例**：每轮循环末尾调 `DeleteLocalRef()` 或用 `PushLocalFrame`/`PopLocalFrame` 批量清理 |
| **全局引用（`GlobalRef`）** | 永远不会自动释放，且作为 **GC Root** 阻止 GC 回收 | **反例**：C++ SDK 或 `WebView` 用 `NewGlobalRef()` 存了 `ActivityCallback`，页面销毁忘了调 `DeleteGlobalRef()`，导致整棵 `Activity` 视图树永久泄漏；**正例**：在 `onDestroy()` 中对称释放 |
| **弱全局引用（`WeakGlobalRef`）** | 允许被 GC 回收 | 使用前必须先转成局部引用或判空 `IsSameObject(wref, nullptr)` |

---

## 10.3 第三条红线：`kRunnable` ↔ `kNative` 状态切换与 `MutatorLock`

![JNI 跨界调用时的 kRunnable 与 kNative 状态切换及 MutatorLock 协同](images/10-jni-mutator-lock.png)

### 场景思考：为什么一个 C++ 后台线程卡住，能把整个 App 的 UI 主线程一起冻死？

ART 用一把全局读写锁 **`MutatorLock`** 协调业务线程和 GC 线程：
- **业务线程跑 Java 代码时**：处于 **`kRunnable`** 状态，拿着 `MutatorLock` 的**共享读锁**（大家可以一起跑，但禁止 GC 翻面搬家）；
- **GC 线程要 STW 翻面时**：必须抢到 `MutatorLock` 的**独占写锁**（必须等所有拿着读锁的线程都松手）。

**正反对比**：
- **正例（正常切到 `kNative`）**：线程跨过 JNI 进入 C++ 执行耗时计算或阻塞 Socket `read()` 前，ART 自动把线程状态切为 **`kNative`** 并**松开 `MutatorLock` 读锁**——此时 GC 随时可以自由干活，完全不互相阻塞。
- **反例（持有 `MutatorLock` 期间干阻塞活）**：如果底层源码或违规 Native 代码在仍处于 `kRunnable`（攥着读锁）时做阻塞 IO 或死循环，只要此时任意另一条线程触发了 GC，GC 线程就会卡在等独占写锁上——而 GC 一排队，**全进程其他所有 Java 线程（包括 UI 主线程）也全部跟着卡死，最终直接 ANR**！

---

> **底层源码映射（可按需深挖）**
> - JNI 引用表：`art/runtime/jni/jni_internal.cc`:882、`:906`；
> - 理解了 JNI 跨界开销后，下一篇我们将看到为什么 **Android ART 的反射每次都必须跨越 JNI 边界进入 `art/runtime/reflection.cc`**，以及这与桌面 JVM 的本质区别。

---

[← 上一篇：09-并发内存模型与Monitor锁](09-并发内存模型与Monitor锁.md) | [返回总目录](README.md) | [下一篇：11-反射机制与性能真相：JVM-Inflation与ART调用链 →](11-反射机制与性能真相：JVM-Inflation与ART调用链.md)
