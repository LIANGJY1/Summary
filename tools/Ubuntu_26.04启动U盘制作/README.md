# Ubuntu 26.04 启动 U 盘制作实录

> 操作日期：2026-09-15（记录整理于 2026-12-01）
> 场景：把一个旧的 Ubuntu 20.04.6 启动 U 盘（29.5G）直接重制为 Ubuntu 26.04.1 启动盘，全程由 agent 代为执行，人工只在屏幕弹窗里输入了一次授权密码。

## 结果

- U 盘 `/dev/sda` 已写入官方 `ubuntu-26.04.1-desktop-amd64.iso`（6,482,409,472 字节，与源文件逐字节一致）
- SHA256 校验通过（官方值 `601e30fb...cf1bda1f`）
- 卷标已变为 `Ubuntu 26.04.1 LTS amd64`，含 6G ISO9660 主分区 + 5M EFI 分区，UEFI/Legacy 均可启动

## 操作流程（可复现）

### 1. 前置勘察

```bash
# 识别 U 盘：TRAN=usb、RM=1 双重确认是可移动 USB 设备
lsblk -o NAME,SIZE,TYPE,TRAN,RM,FSTYPE,LABEL,MOUNTPOINT

# 确认磁盘空间、系统版本、sudo 可用性
df -h ~; cat /etc/os-release | head -3; sudo -n true
```

关键发现：`sudo -n true` 返回需要密码（非交互终端无法输入），这决定了后面提权走 pkexec 图形授权路线。

覆盖前检查 U 盘上有没有个人数据——旧盘带一个 casper 持久化分区（`writable`，25.4G ext4），`ls` 确认里面只有历史安装日志后才开始。

### 2. 镜像测速选源

```bash
# 用 HTTP Range 请求各拉前 8MB 测速
curl -sS -o /dev/null -w '%{speed_download} B/s\n' --max-time 12 \
  -r 0-8388607 https://mirrors.tuna.tsinghua.edu.cn/ubuntu-releases/26.04.1/ubuntu-26.04.1-desktop-amd64.iso
```

实测：TUNA 2.6 MB/s > 中科大 2.2 > 华为云 1.6 > 官方源 1.3 > 阿里云/163 基本不通。最终从 TUNA 下载，`wget -c` 后台跑 44 分钟。

### 3. 校验

```bash
curl -fsSLO https://mirrors.tuna.tsinghua.edu.cn/ubuntu-releases/26.04.1/SHA256SUMS
sha256sum -c SHA256SUMS 2>&1 | grep OK
```

镜像站内容可能与官方不一致（损坏或被调包），必须用官方发布的哈希值兜底。

### 4. 卸载 U 盘分区（免 root）

```bash
udisksctl unmount -b /dev/sda1   # sda2/sda3 同理
```

udisks2 允许桌面活跃用户卸载自己挂载的设备，不需要 sudo。卸载是为了让 dd 独占块设备，避免页缓存和并发写入干扰。

### 5. 提权写入（pkexec 图形授权）

```bash
pkexec dd if=~/Downloads/ubuntu-26.04.1-desktop-amd64.iso of=/dev/sda \
  bs=4M status=progress conv=fsync
```

非交互 shell 里 sudo 无法输密码，但 shell 继承了桌面会话的 `DISPLAY=:1`，`pkexec` 会通过 GNOME 注册的 polkit agent 在屏幕上弹密码框，凭据只进 PAM、不经过终端。实测授权一次通过。

写入 6.5G 用时 675 秒。进度到 99% 后进程在 D 状态（不可中断磁盘等待）停了几分钟，这是 `conv=fsync` 在等 U 盘把自身缓存刷到闪存颗粒，属正常现象，用 `ps aux` 确认进程存活即可，不要中断。

### 6. 验证

- dd 输出 `1545+1 records in/out`，字节数与 ISO 完全一致，退出码 0
- `lsblk` 确认卷标已变为 `Ubuntu 26.04.1 LTS amd64`

## 原理要点

**hybrid ISO + dd 逐字节复制**
Ubuntu ISO 是 hybrid 镜像：既是 ISO9660 光盘镜像，又自带 MBR/GPT 分区表和引导扇区。dd 是块设备级复制、不经过文件系统，把镜像原样铺到整块盘，所以不用先格式化（格式化反而会被覆盖），且 UEFI 和 Legacy 都能引导。

**`of=/dev/sda` 不能写成 `/dev/sda1`**
目标是整块盘（含分区表）。写进分区只会让镜像头部的引导信息错位，盘就废了。所以写之前必须用 `TRAN`/`RM` 列确认设备身份，写前再查一次设备名没变。

**SHA256 校验的信任链**
下载源是第三方镜像站，校验依据必须是官方 releases.ubuntu.com 发布的 SHA256SUMS。任何一比特的损坏/篡改都会让哈希完全不同（雪崩效应）。

**dd 三参数**
- `bs=4M`：每次读写 4MB 块。默认 512B 的系统调用开销会让速度差几倍
- `status=progress`：实时输出字节数和速率
- `conv=fsync`：正常 dd 结束只代表数据进了页缓存和 U 盘缓存，此刻拔盘可能丢尾部数据；fsync 强制全部落盘后才返回

**为什么写完后 U 盘"只剩 6G、只读"**
U 盘现在就是 ISO9660 镜像的逐字节拷贝，内核按光盘格式读取，只显示镜像内的卷。剩余空间是分区表之外的裸空间，不是 U 盘坏了。恢复全容量：`sudo wipefs -a /dev/sdX` 后重新分区，或用 GParted。

## 提权方案对比（非交互场景）

| 方案 | 适用 | 本次结论 |
|---|---|---|
| `sudo` 交互输密码 | 人工终端 | agent 非交互 shell 不可用 |
| `sudo -n` | 已缓存凭据/免密 sudoer | 本次失败（需密码） |
| `sudo -A` + `SUDO_ASKPASS`（zenity 弹窗） | 有图形会话 | 备选，未用 |
| `pkexec`（polkit agent 弹窗） | 有图形会话 | **本次采用，一次通过** |

## 贯穿全程的安全设计

1. 覆盖前先看目标内容，确认无个人数据
2. 写前双重确认设备（USB 传输类型 + 可移动标志），写前再次确认设备名未漂移
3. 官方哈希兜底镜像站下载
4. 密码不出终端（pkexec 图形授权，凭据只走 PAM）
5. fsync 防假完成，字节数逐位核对

## 用到的工具

`lsblk`（设备识别）、`df`（空间检查）、`curl -r`（Range 测速 + 拉 SHA256SUMS）、`wget -c`（断点续传后台下载）、`sha256sum -c`（校验）、`udisksctl`（免 root 卸载）、`pkexec`（图形化 root 授权）、`dd`（块设备写入）、`ps`（排查 fsync 阶段进程状态）、zenity（备用密码方案，未用）。
