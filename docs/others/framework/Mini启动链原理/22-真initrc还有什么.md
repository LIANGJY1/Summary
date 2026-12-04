# 22 真 init.rc 还有什么（边界篇）

> 回答：`on` 段、`import`、属性触发是什么；init 为什么不会被一条命令卡死；Mini 的解析器距离真 init 还差几层。
> 对照：学习记录 04 的「init.rc 语法子集」边界声明。
> 止步线：本篇是边界篇——讲清 Mini 没有的东西长什么样，不实现它。

## 一句话结论

真 init.rc 是一门小型事件驱动语言：`service` 段只是「定义」，`on <触发器>` 段才是「何时做什么」，`import` 把配置拆到各分区，属性变化是最常用的触发源。init 的主循环是队列 + epoll：命令进队、逐条非阻塞执行，事件随时插队。Mini 只实现了「定义 + 开机即启动」，事件那一半整体缺席。

## 类比

Mini 的 init.rc 像 manifest 里写死的 `android:exported` 列表——静态声明；真 init.rc 像 WorkManager + 广播接收器的组合——`on boot` 是开机广播，`on property:xxx=1` 是自定义广播，`import` 是动态注册其他模块的接收器。命令不卡死靠的不是「命令很快」，而是「命令进队列、事件循环统一调度」。

## 机制分步

1. `import <路径>`：递归加载其他 rc 文件（文件或目录）。
2. `on <触发器>`：声明一组命令，等触发器命中才执行。
3. 触发器三类：启动触发器（early-init/init/boot）、属性触发器（`on property:k=v`）、内置动作。
4. init 启动时把触发器按序入队（early-init → init → late-init → …）。
5. late-init 里 `trigger early-fs / fs / post-fs / late-fs / post-fs-data` 串起挂载阶段。
6. 主循环 `epoll.Wait` → 先收尸 → 执行一条队列命令 → 处理 fd 事件 → 循环。
7. 属性变化经 property 服务回写触发器队列——事件源不阻塞主循环。

## 源码作证

init.rc 开头的 import 链——每个 `${ro.xxx}` 都是运行期插值：

```text
import /init.environ.rc
import /system/etc/init/hw/init.usb.rc
import /init.${ro.hardware}.rc
import /vendor/etc/init/hw/init.${ro.hardware}.rc
import /system/etc/init/hw/init.usb.configfs.rc
import /system/etc/init/hw/init.${ro.zygote}.rc

# Cgroups are mounted right before early-init using list from /etc/cgroups.json
on early-init
```

`A:system/core/rootdir/init.rc`:7-15。

late-init 的触发链——挂载阶段由此排程：

```text
on late-init
    trigger early-fs

    # Mount fstab in init.{$device}.rc by mount_all command. Optional parameter
    # '--early' can be specified to skip entries with 'latemount'.
    # /system and /vendor must be mounted by the end of the fs stage,
    # while /data is optional.
    trigger fs
    trigger post-fs

    # Mount fstab in init.{$device}.rc by mount_all with '--late' parameter
    # to only mount entries with 'latemount'. This is needed if '--early' is
    # specified in the previous mount_all command on the fs stage.
    # With /system mounted and properties form /system + /factory available,
    # some services can be started.
    trigger late-fs

    # Now we can mount /data. File encryption requires keymaster to decrypt
    # /data, which in turn can only be loaded when system properties are present.
    trigger post-fs-data
```

`A:system/core/rootdir/init.rc`:516-535。

解析器的注册表：三类段各配一个解析器，`service`、`on`、`import` 平级：

```cpp
Parser CreateParser(ActionManager& action_manager, ServiceList& service_list) {
    Parser parser;

    parser.AddSectionParser("service", std::make_unique<ServiceParser>(
                                               &service_list, GetSubcontext(), std::nullopt));
    parser.AddSectionParser("on", std::make_unique<ActionParser>(&action_manager, GetSubcontext()));
    parser.AddSectionParser("import", std::make_unique<ImportParser>(&parser));
```

`A:system/core/init/init.cpp`:286-292。

启动时按序入队的触发器。`charger` 分支体现「事件驱动」的灵活性——充电模式跳过整个 late-init：

```cpp
    am.QueueBuiltinAction(ConnectEarlyStageSnapuserdAction, "ConnectEarlyStageSnapuserd");
    am.QueueEventTrigger("early-init");

    // Queue an action that waits for coldboot done so we know ueventd has set up all of /dev...
    am.QueueBuiltinAction(wait_for_coldboot_done_action, "wait_for_coldboot_done");
    // ... so that we can start queuing up actions that require stuff from /dev.
    am.QueueBuiltinAction(SetMmapRndBitsAction, "SetMmapRndBits");
    Keychords keychords;
    am.QueueBuiltinAction(
            [&epoll, &keychords](const BuiltinArguments& args) -> Result<void> {
                for (const auto& svc : ServiceList::GetInstance()) {
                    keychords.Register(svc->keycodes());
                }
                keychords.Start(&epoll, HandleKeychord);
                return {};
            },
            "KeychordInit");

    // Trigger all the boot actions to get us started.
    am.QueueEventTrigger("init");

    // Don't mount filesystems or start core system services in charger mode.
    std::string bootmode = GetProperty("ro.bootmode", "");
    if (bootmode == "charger") {
        am.QueueEventTrigger("charger");
    } else {
        am.QueueEventTrigger("late-init");
    }
```

`A:system/core/init/init.cpp`:956-983。

按分区加载 rc 的清单——`late_import_paths` 处理跨分区依赖：

```cpp
static void LoadBootScripts(ActionManager& action_manager, ServiceList& service_list) {
    Parser parser = CreateParser(action_manager, service_list);

    std::string bootscript = GetProperty("ro.boot.init_rc", "");
    if (bootscript.empty()) {
        parser.ParseConfig("/system/etc/init/hw/init.rc");
        if (!parser.ParseConfig("/system/etc/init")) {
            late_import_paths.emplace_back("/system/etc/init");
        }
        // late_import is available only in Q and earlier release. As we don't
        // have system_ext in those versions, skip late_import for system_ext.
        parser.ParseConfig("/system_ext/etc/init");
        if (!parser.ParseConfig("/vendor/etc/init")) {
            late_import_paths.emplace_back("/vendor/etc/init");
        }
        if (!parser.ParseConfig("/odm/etc/init")) {
            late_import_paths.emplace_back("/odm/etc/init");
        }
        if (!parser.ParseConfig("/product/etc/init")) {
            late_import_paths.emplace_back("/product/etc/init");
        }
```

`A:system/core/init/init.cpp`:307-327。

## 对照你做过的实验

让 Mini 解析器读一行真 rc 的 `on` 段：

```bash
cd /tmp/article_exp/exp17
printf 'trigger boot\n    start foo\n' > bad4.rc
./harness bad4.rc
```

```text
Unknown rc line: trigger boot
Unknown rc line:     start foo
```

两行都落进 `Unknown rc line`——Mini 没有 `trigger`、`start` 这些命令的概念。这不是 bug，是边界：Mini 的 rc 只有 `service/oneshot/socket` 三个词，行为固定为「解析完就全启动」。

## 对照 Mini

「真 init 多了什么」的三层对照：

| 层 | Mini | 真 init |
| --- | --- | --- |
| 语言 | service+3 个选项 | service 段 20+ 选项、on 段、命令 30+ 条 |
| 调度 | 解析完立即全部启动 | 触发器队列 + epoll 事件驱动 |
| 配置组织 | 单文件 | import + 按分区目录 + 属性插值 |

不实现它们的原因（架构设计 §1 的边界）：这三层各自牵动属性服务、分区挂载、加密状态——把「关键机制保真」留给 service/监管/socket 三件事，事件层的复杂度用 20 篇的对照表讲清楚即可。

## 反过来会怎样

- 假如 Mini 支持 `on boot` 但没有属性服务：触发器只有「开机」一个源，事件层退化成「延迟列表」——可见事件驱动的价值在于「事件源的数量」，而属性服务正是 Android 最大的事件源。
- 假如 init 的命令阻塞执行（比如 `mount_all` 慢）：整个用户态停摆——所有后续命令、服务请求、属性写入排队。这正是真 init 把 mount_all 拆 early/late 两遍、每条命令非阻塞执行的原因。
- import 无限递归：真 init 的 import 有次数与深度防护；Mini 没有 import，天然免疫。

## 自测

1. `service` 段与 `on` 段的关系是什么？「定义」与「何时做」怎么分工？
2. late-init 的触发链把哪些挂载阶段串了起来？（引用 516-535 行）
3. init 主循环处理事件的顺序是什么？为什么收尸排第一？
4. Mini 解析器读 `on boot` 报什么？为什么这是边界而不是 bug？
5. `import` 与「按分区目录加载」是什么关系？

## 延伸

触发链与 `mount_all` 的关系见《Android 分区与镜像》的[第 12 章 12.12 节与第 13 章](../Android分区与镜像/04-开机与挂载篇/12-init第二阶段与SELinux触发链.md)。属性服务可在 Mini 05 阶段实装时对照。
