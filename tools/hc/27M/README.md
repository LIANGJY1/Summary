# hc_log_auto.py — 27HM 车机日志一键解密解压

Linux 原生替代「解压压缩包 → 运行 27HM_Log解密解压工具.exe」的手工流程，无需 wine。

- V5 格式（2026-09 样本，PyInstaller 工具还原，32784 字节分块）：
  已与 V5 工具实际输出 diff 逐字节比对一致（2026-09-24）
- V6 格式（2026-12 新日志，131088 字节分块）：从 `27HM_LogDecryptTool_v6.0.exe`
  （.NET 程序集，dnfile/dncil 反 IL：`Core.DetectChunk` 候选 131088/32784、
  按前两块 PKCS7 填充校验自动识别）还原
- 每个文件独立探测分块大小，新旧格式混装的包也能一次性解完

⚠ 整文件一次性 CBC 解密是错的：分块格式下从第 2 块起密钥流错位，
解出的 lz4 会"解压失败/文本碎片交错/单字符错乱"，且在坏块处截断。

## 用法

```bash
python3 hc_log_auto.py <压缩包或已解压目录> [--key dev|prod]
```

- 压缩包支持 zip / 7z / tar(.gz/.bz2/.xz) / rar（依赖系统 `7z`、`unrar`）
- zip 内中文文件名自动修复 GBK 乱码
- 输出：`<日志目录同级>/解密_解压_<日志目录名>/`，命名与 Windows 工具一致

## 原理

`.enc` 文件 = N 个独立 AES-128-CBC 块（候选密文块长 131088 = 128KiB+PKCS7
整块填充、32784 = 32KiB+填充；每块固定全零 IV 独立解密、各自去 PKCS7；
填充非法的块回写解密原文以容忍源截断）。结果若为 `.lz4` 再用 lz4.frame
解压（支持 linked-blocks 帧，QNX 日志即此格式）。

## 依赖与密钥

- `pip3 install cryptography lz4`
- 密钥配置在脚本顶部 `AES_CONFIGS`：dev（开发秘钥）已内置；prod（量产秘钥）
  待拿到后填入，用 `--key prod` 切换。

## 注意

脚本内硬编码了开发秘钥原文，按本仓 AGENTS.md「密钥不入库」约定，
**git 提交前需先处理**：或将该文件加入 `.gitignore` 保持本地化，
或将密钥外置（env/外部配置）后再入库。
