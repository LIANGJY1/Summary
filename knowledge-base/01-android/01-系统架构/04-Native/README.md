# Native

ELF、Bionic、动态链接器与命名空间、BPF 与日志、Rust、Native 稳定性、共享内存。

> 推荐前置阅读路径：[ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) → [ELF](01-ELF.md) → [Bionic](02-Bionic.md) → [动态链接器与命名空间](03-动态链接器与命名空间.md) → [应用沙箱](../../03-系统服务/05-权限与安全/01-应用沙箱.md)。

1. [ELF](01-ELF.md)（12 题）。Android 可执行文件、ELF 装载、符号表/Name Mangling/可见性与 PLT/GOT/RELRO。
2. [Bionic](02-Bionic.md)（28 题）。按程序生命周期展开：定位与 APEX、启动底座与堆/属性/DNS、系统调用封装与 vDSO、NDK 避坑、内置诊断工具、绕过边界与平台开发。
3. [动态链接器与命名空间](03-动态链接器与命名空间.md)（22 题）。`linker64` 自举与 `soinfo`、`dlopen`/`dlsym`、命名空间隔离、分区/VNDK 演进与加载排障。
4. [BPF 与日志](04-BPF与日志.md)（11 题）。BPF 与日志服务。
5. [Rust](05-Rust.md)（6 题）。平台 Rust 与 FFI。
6. [Native 稳定性](06-Native稳定性.md)（30 题）。稳定性治理：Native 检测、Hook、动态库与 SDK。
7. [共享内存](07-共享内存.md)（14 题）。共享内存：ashmem、ION 与 DMA-BUF。

## 后续主题

1. NDK、libbase 与 libutils、Native 服务。
