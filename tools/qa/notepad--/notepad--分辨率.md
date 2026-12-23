# notepad-- 高分屏分辨率与 UI 布局问题排查

## 现象

在 Ubuntu 高分屏（2x 缩放，`Xft.dpi=192`）下运行 `notepad--`（AppImage / Qt 5.15）：
- 工具栏图标过小，菜单栏/状态栏字号与界面比例失衡
- 查找对话框过小，且右侧按钮（如 `Find All in Current Document`）文字被裁切

## 根因

1. **Qt5 未开启高分屏缩放**：未设置 `QT_AUTO_SCREEN_SCALE_FACTOR=1` 时，Qt5 会按 `Xft.dpi=192` 把字体放大 2x，但按钮固定宽度、图标、复选框等控件仍按 1x 像素渲染，导致文字撑爆按钮、图标偏小。
2. **界面字体配置不当**：`~/.config/notepad/nddsets.ini` 中 `appfont` 若为等宽字体（如 `Courier 10 Pitch`）会破坏 UI 布局，字号过小（如 9pt）在高分屏上观感偏小。
3. **查找弹窗尺寸过小**：`~/.config/notepad/delayset.ini` 中的 `findwinsize` 为标准 Qt `QWidget::saveGeometry()` v3 格式，保存的逻辑尺寸过小时会造成底部或标签页内容裁切。

## 解决方案

> **注意**：修改配置文件前必须先完全退出应用（关闭窗口后若进程残留需执行 `pkill -TERM -x Notepad--`），否则应用退出时会把内存中的旧配置写回覆盖。

### 1. 开启 Qt 高分屏自动缩放（最关键）

编辑桌面启动项 `~/.local/share/applications/notepad--.desktop`：

```ini
Exec=env QT_AUTO_SCREEN_SCALE_FACTOR=1 /home/liang/Tools/ndd-3.6-x86_64.AppImage
```

命令行启动同理：

```bash
QT_AUTO_SCREEN_SCALE_FACTOR=1 /home/liang/Tools/ndd-3.6-x86_64.AppImage
```

### 2. 调整界面语言与字体

编辑 `~/.config/notepad/nddsets.ini`：

```ini
langs=0
appfont="Ubuntu,11,-1,5,50,0,0,0,0,0,Regular"
```

- `langs=0`：英文界面（`1` 为中文）
- `appfont`：常规无衬线字体（如 `Ubuntu` 10~11pt），避免等宽字体；也可在应用内 `Settings` 微调

### 3. 调整查找对话框尺寸

在 `~/.config/notepad/delayset.ini` 中设置 `findwinsize`（Qt `saveGeometry()` v3 二进制转义串），或在 2x HiDPI 下直接拖拽放大窗口：
- 逻辑尺寸 `780×520` 在 2x 缩放下对应物理尺寸 **`1560×1040`**，`find / Replace / Dir Find / Mark / Settings` 5 个标签页均完整显示无裁切。

## 相关路径与备份

- 配置文件：`~/.config/notepad/nddsets.ini`、`~/.config/notepad/delayset.ini`
- 启动项：`~/.local/share/applications/notepad--.desktop`
- 备份：`~/.config/notepad/notepad--.desktop.bak-20261222`、`~/.config/notepad/nddsets.ini.bak-20261221`
