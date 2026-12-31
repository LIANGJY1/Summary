# 系统架构

6 篇、41 章（47 册）、790 题。沿一次跨进程调用，分清应用、运行时、原生库、内核驱动和硬件接口各自承担的工作。

[从第一章开始](01-Android分层/01-Android分层.md) · [章节目录](#章节目录) · [全书目录](../README.md)

## 本卷结构

| 篇 | 章 | 题数 | 索引 |
|---|---:|---:|---|
| [第 1 篇　Android分层](01-Android分层/README.md) | 1–3 | 14 | [逐题目录](01-Android分层/README.md#逐题目录) |
| [第 2 篇　内核与驱动](02-内核与驱动/README.md) | 4–6 | 22 | [逐题目录](02-内核与驱动/README.md#逐题目录) |
| [第 3 篇　HAL](03-HAL/README.md) | 7–8 | 10 | [逐题目录](03-HAL/README.md#逐题目录) |
| [第 4 篇　Native](04-Native/README.md) | 9–16 | 150 | [逐题目录](04-Native/README.md#逐题目录) |
| [第 5 篇　ART](05-ART/README.md) | 17–26 | 110 | [逐题目录](05-ART/README.md#逐题目录) |
| [第 6 篇　Binder](06-Binder/README.md) | 27–41 | 484 | [逐题目录](06-Binder/README.md#逐题目录) |

## 章节目录

### [第 1 篇　Android分层](01-Android分层/README.md)

- [第 1 章　Android分层](01-Android分层/01-Android分层.md)（6 题）
- [第 2 章　AVF](01-Android分层/02-AVF.md)（4 题）
- [第 3 章　端侧AI](01-Android分层/03-端侧AI.md)（4 题）

### [第 2 篇　内核与驱动](02-内核与驱动/README.md)

- [第 4 章　GKI与驱动](02-内核与驱动/01-GKI与驱动.md)（12 题）
- [第 5 章　驱动接入](02-内核与驱动/02-驱动接入.md)（6 题）
- [第 6 章　板级联调](02-内核与驱动/03-板级联调.md)（4 题）

### [第 3 篇　HAL](03-HAL/README.md)

- [第 7 章　HAL](03-HAL/01-HAL.md)（6 题）
- [第 8 章　HAL交付](03-HAL/02-HAL交付.md)（4 题）

### [第 4 篇　Native](04-Native/README.md)

- [第 9 章　ELF](04-Native/01-ELF.md)（18 题）
- [第 10 章　Bionic](04-Native/02-Bionic/README.md)（7 册、36 题）
- [第 11 章　动态链接器与命名空间](04-Native/03-动态链接器与命名空间.md)（24 题）
- [第 12 章　日志服务](04-Native/04-日志服务.md)（5 题）
- [第 13 章　Rust](04-Native/05-Rust.md)（8 题）
- [第 14 章　Native稳定性](04-Native/06-Native稳定性.md)（32 题）
- [第 15 章　共享内存](04-Native/07-共享内存.md)（20 题）
- [第 16 章　BPF与调度](04-Native/08-BPF与调度.md)（7 题）

### [第 5 篇　ART](05-ART/README.md)

- [第 17 章　ART架构](05-ART/01-ART架构.md)（10 题）
- [第 18 章　DEX](05-ART/02-DEX.md)（21 题）
- [第 19 章　ART启动](05-ART/03-ART启动.md)（6 题）
- [第 20 章　类加载](05-ART/04-类加载.md)（18 题）
- [第 21 章　对象与内存](05-ART/05-对象与内存.md)（10 题）
- [第 22 章　GC](05-ART/06-GC.md)（16 题）
- [第 23 章　JIT与AOT](05-ART/07-JIT与AOT.md)（8 题）
- [第 24 章　并发与锁](05-ART/08-并发与锁.md)（4 题）
- [第 25 章　反射与审计](05-ART/09-反射与审计.md)（7 题）
- [第 26 章　JNI](05-ART/10-JNI.md)（10 题）

### [第 6 篇　Binder](06-Binder/README.md)

- [第 27 章　Binder架构](06-Binder/01-Binder架构.md)（21 题）
- [第 28 章　Binder驱动](06-Binder/02-Binder驱动.md)（36 题）
- [第 29 章　Binder对象](06-Binder/03-Binder对象.md)（30 题）
- [第 30 章　Binder内存](06-Binder/04-Binder内存.md)（24 题）
- [第 31 章　Binder事务](06-Binder/05-Binder事务.md)（41 题）
- [第 32 章　libbinder](06-Binder/06-libbinder.md)（37 题）
- [第 33 章　JavaBinder](06-Binder/07-JavaBinder.md)（23 题）
- [第 34 章　Parcel](06-Binder/08-Parcel.md)（26 题）
- [第 35 章　AIDL](06-Binder/09-AIDL.md)（38 题）
- [第 36 章　ServiceManager](06-Binder/10-ServiceManager.md)（46 题）
- [第 37 章　线程调度](06-Binder/11-线程调度.md)（36 题）
- [第 38 章　安全机制](06-Binder/12-安全机制.md)（26 题）
- [第 39 章　跨域通信](06-Binder/13-跨域通信.md)（20 题）
- [第 40 章　稳定性治理](06-Binder/14-稳定性治理.md)（39 题）
- [第 41 章　性能与诊断](06-Binder/15-性能与诊断.md)（41 题）

## 卷末练习

[换板后触摸设备没有事件](02-内核与驱动/03-板级联调.md)

- **面试追问**：从设备枚举开始，画到驱动上报，指出轮询成功仍不能排除的故障。
- **工作验证**：对照板型、驱动绑定和一次中断记录，找出首次差异。
