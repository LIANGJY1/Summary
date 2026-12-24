# 07 三个 .cpp 怎么变成一个 ELF

> 回答：`build.sh` 的三条 g++ 命令各自产出什么；两个 ELF 里为什么可以各有一个 `main`；漏编一个 `.cpp` 会报什么错。
> 对照：学习记录 02 §1（首阶段 ELF）、`scripts/build.sh`。
> 止步线：讲到符号表与链接为止。重定位类型、C++ 名字修饰的完整规则不讲（用到时点一句）。

## 一句话结论

g++ 对每个 `.cpp` 独立编译成目标文件，链接器再把目标文件拼成一个可执行文件——「编译是分文件、链接是全局配对」。两个 ELF 各有一个 `main` 不冲突，因为链接发生在每个 ELF 内部；漏编一个 `.cpp` 报的 undefined reference，就是链接器全局配对失败的样子。

## 类比

每个 `.cpp` 是一名工人交上来的零件清单（目标文件：函数在哪、引用了谁）；链接器是总装线，拿着清单把「谁引用了谁」逐条配对。配不上对的总装线上会喊出 `undefined reference`——你 02 记录里 `FirstStageMain` 的那次报错就是这么来的（当时根因是 namespace 让名字对不上，本篇实验的根因更简单：压根没交那个零件）。

## 机制分步

1. `build.sh` 三个目标，源文件集互不重叠，所以三个二进制各有自己的 `main`。
2. 编译阶段：每个 `.cpp` → 一个目标文件，导出符号与未解引用都记进符号表。
3. 链接阶段：把目标文件与库的符号表并起来，逐条配对引用。
4. 全配平 → 写出 ELF；有落空 → undefined reference，链接失败。

## 源码作证

```bash
#!/bin/bash
# Build the first-stage init, second-stage init, and logserv.
set -e
cd "$(dirname "$0")/.."

g++ -std=c++17 -Wall -Wextra -g -static \
    src/first_stage_main.cpp \
    src/first_stage_init.cpp \
    src/first_stage_mount.cpp \
    -o build/init-static

echo "build OK: build/init-static"

g++ -std=c++17 -Wall -Wextra -g -static \
    src/main.cpp \
    src/selinux.cpp \
    src/init.cpp \
    src/init_rc.cpp \
    src/service.cpp \
    -o build/init-second-stage

echo "build OK: build/init-second-stage"

g++ -std=c++17 -Wall -Wextra -g -static \
    src/logserv.cpp \
    -o build/logserv

echo "build OK: build/logserv"
```

`M:scripts/build.sh`:1-28。

三个目标共用 `-static`（05 篇讲过为什么），源文件列表互不重叠——这是「两个 ELF 各有一个 main」的直接原因。

## 对照你做过的实验

实验一：两个 ELF 各自的符号表里都有一个 `main`，地址不同：

```bash
cd /home/liang/Project/MyProject/Mini_Android
nm build/init-static | grep -E " (T main|.*FirstStageMain.*"
nm build/init-second-stage | grep " T main"
```

```text
0000000000404605 T main
000000000040462c T _Z14FirstStageMainiPPc
0000000000404795 T main
```

`_Z14FirstStageMainiPPc` 是 C++ 名字修饰后的 `FirstStageMain(int, char**)`——`_Z` 是修饰前缀，`14` 是名字长度，`iPPc` 是参数类型（int、char**）。你 02 记录里那次 undefined reference，根因就是声明与定义一边有 namespace 一边没有，修饰出的名字差了一个前缀，链接器配不上对。符号表里存的是修饰名，`nm -C` 可以还原成人话。

实验二：漏编一个 `.cpp`。拿副本去掉一个源文件重新链接：

```bash
mkdir -p /tmp/article_exp/exp07 && cp -r src /tmp/article_exp/exp07/src
g++ -std=c++17 -Wall -Wextra -g -static \
  /tmp/article_exp/exp07/src/first_stage_main.cpp \
  /tmp/article_exp/exp07/src/first_stage_init.cpp \
  -o /tmp/article_exp/exp07/broken
```

```text
/usr/bin/ld: /tmp/article_exp/exp07/src/first_stage_init.cpp:26: undefined reference to `DoFirstStageMount()'
collect2: error: ld returned 1 exit status
```

`first_stage_init.cpp` 引用了 `DoFirstStageMount()`，而它的定义在没交上来的 `first_stage_mount.cpp` 里。错误只在链接期出现——编译期谁都没觉得缺东西，这就是「独立编译」的直接后果。你记录 02 里那次报错形态一模一样，只是根因是修饰名不一致。

## 反过来会怎样

- 两个 ELF 若误放进同一个链接目标：两个 `main` 重复定义，报 `multiple definition of 'main'`——build.sh 把源文件集划开正是为了避开它。
- 静态库（`.a`）链接时按需取用：只拉「被引用的目标文件」，所以库再大也不会全塞进来；目标文件（`.o`）则全量参与链接。这就是为什么 build.sh 直接列 `.cpp` 而不是先打库。

## 自测

1. 编译和链接各解决什么问题？undefined reference 在哪一阶段报出？
2. 两个 ELF 各有一个 `main` 为什么不冲突？
3. `_Z14FirstStageMainiPPc` 怎么读回 `FirstStageMain(int, char**)`？
4. 把三个目标合成一个会怎样？

## 延伸

AAOS 用 Android.bp 描述同样的「源文件集 → 目标 → 安装路径」——《Android分区与镜像》第 4 章 4.1 节。
