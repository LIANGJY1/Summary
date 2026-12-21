# Binder Native 层与 JNI 映射

**Q1: [learning] Java 的 BinderProxy 和 Stub 如何经 JNI 对接原生 Binder？**

JNI（Java Native Interface）负责同一进程中 Java 对象与原生 Binder 对象的衔接。真正跨进程的是驱动路由的事务。

1. **服务端导出**。Java Stub 继承 Binder。ibinderForJavaObject 通过 JavaBBinderHolder 取得原生 JavaBBinder，后者持有 Java 对象的全局引用。
2. **客户端接收**。远端对象在本进程可表示为持有 handle 的 BpBinder，javaObjectForIBinder 为其取得 Java BinderProxy。生成的接口 Proxy 再包装这个 IBinder。
3. **发起调用**。Proxy 写入 Parcel → BinderProxy.transactNative → BpBinder::transact → IPCThreadState 提交事务。驱动按客户端的 handle 定位服务端节点。
4. **分派调用**。服务端 JavaBBinder::onTransact 经 JNI 进入 Binder.execTransact，再交给 Stub.onTransact 解码和调用实现。

依据：Android 13 的 frameworks/base/core/jni/android_util_Binder.cpp、frameworks/native/libs/binder/BpBinder.cpp。

**Q2: [learning] RefBase 报 Double owned 时如何定位所有权冲突？**

Double owned 表示 RefBase 对象进入析构时仍有强引用。应先找出谁触发析构，再判断哪个持有者仍未释放。

1. **定位**。根据 tombstone 的 Abort message 核对对象地址和强引用计数，沿析构堆栈查找显式 delete 或包装层释放逻辑。
2. **核对所有权**。检查对象是否已由 sp 管理，又被裸指针或另一套智能指针销毁。Java 包装对象被回收只是可能的触发时机。
3. **修复**。明确唯一的生命周期管理机制，按持有关系释放强引用。竞态问题可在调试构建启用引用跟踪后复现。
