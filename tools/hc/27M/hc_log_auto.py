#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""HC 27HM Logcat 日志一键解密解压（Linux 原生，无需 wine）

替代「解压压缩包 → 运行 27HM_Log解密解压工具.exe」的手工流程。
- V5 格式（2026-09 样本还原，32784 字节分块）：已与 V5 工具实际输出 diff 逐字节一致
- V6 格式（2026-12 新日志，131088 字节分块）：从 27HM_LogDecryptTool_v6.0.exe
  （.NET 程序集，dnfile/dncil 反 IL）还原；整文件一次性 CBC 解密会在块边界后
  产生乱码伪象，必须按块独立解密

用法:
    python3 hc_log_auto.py <压缩包或已解压目录> [--key dev|prod]

支持输入:
    *.zip / *.7z / *.tar[.gz/.bz2/.xz] / *.rar 压缩包，或已解压的文件夹
输出:
    <日志目录同级>/解密_解压_<日志目录名>/   （与 Windows 工具输出命名一致）

依赖: pip3 install cryptography lz4   （7z/rar 需系统装有 7z、unrar）
"""

import argparse
import os
import shutil
import subprocess
import sys
import tarfile
import zipfile
from pathlib import Path

from cryptography.hazmat.backends import default_backend
from cryptography.hazmat.primitives import padding
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
import lz4.frame

# ===== 密钥配置（与工具内 AES_CONFIGS 一致；拿到量产秘钥后填到 prod） =====
AES_CONFIGS = {
    "dev": {
        "name": "27HM 开发秘钥",
        "key": "a5b701df22857a120a03a470d2143a80",
        "iv": "00000000000000000000000000000000",
    },
    "prod": {
        "name": "27HM 量产秘钥",
        "key": "",   # TODO: 填入量产秘钥 hex
        "iv": "",    # TODO: 填入量产 IV hex
    },
}

# 分块大小候选：v6 新格式 128KiB+填充 在前（v6 DetectChunk 同序），v5 旧格式 32KiB+填充 兜底
CHUNK_SIZES = (131088, 32784)  # = 131072/32768 载荷 + 16 字节 PKCS7 填充块


def _pkcs7_valid(data: bytes) -> bool:
    """PKCS7 填充校验（作用于未去填充的解密原文）。"""
    if not data:
        return False
    p = data[-1]
    return 1 <= p <= 16 and data[-p:] == bytes([p]) * p


def _decrypt_raw(chunk: bytes, key: bytes, iv: bytes) -> bytes:
    """单块 AES-CBC 解密，不去填充。"""
    decryptor = Cipher(algorithms.AES(key), modes.CBC(iv),
                       backend=default_backend()).decryptor()
    return decryptor.update(chunk) + decryptor.finalize()


def _decrypt_chunk(chunk: bytes, key: bytes, iv: bytes) -> bytes:
    """单块解密 + PKCS7 unpad；unpad 失败回写未去填充的解密数据（容忍尾部截断）。"""
    decrypted = _decrypt_raw(chunk, key, iv)
    if _pkcs7_valid(decrypted):
        return decrypted[:-decrypted[-1]]
    return decrypted


def detect_chunk_size(path: Path, key: bytes, iv: bytes, filesize: int) -> int:
    """按 v6 DetectChunk 思路探测分块大小：前两块解密原文的 PKCS7 填充均合法才认定。

    探错率：非该格式的文件两探针同时碰上合法填充的概率 ~1e-5，且候选按
    131088 优先排序。探测全部失败时回退整文件单块（兼容非分块格式）。
    """
    probe_len = max(CHUNK_SIZES) * 2
    with open(path, "rb") as fin:
        head = fin.read(min(probe_len, filesize))
    for cs in CHUNK_SIZES:
        if filesize >= 2 * cs:
            if _pkcs7_valid(_decrypt_raw(head[:cs], key, iv)) and \
               _pkcs7_valid(_decrypt_raw(head[cs:2 * cs], key, iv)):
                return cs
        elif filesize > cs:
            if _pkcs7_valid(_decrypt_raw(head[:cs], key, iv)) and \
               _pkcs7_valid(_decrypt_raw(head[cs:], key, iv)):
                return cs
        elif filesize == cs and _pkcs7_valid(_decrypt_raw(head[:cs], key, iv)):
            return cs
    return filesize  # 回退：整文件单块


def decrypt_aes_cbc(input_path: Path, output_path: Path, key: bytes, iv: bytes) -> bool:
    """按探测到的分块大小逐块独立 AES-CBC 解密，每块独立 PKCS7 unpad，固定 IV。"""
    try:
        filesize = input_path.stat().st_size
        if filesize == 0 or filesize % 16 != 0:
            raise ValueError(f"文件大小 {filesize} 不是 16 的倍数")
        chunk_size = detect_chunk_size(input_path, key, iv, filesize)
        with open(input_path, "rb") as fin, open(output_path, "wb") as fout:
            while True:
                chunk = fin.read(chunk_size)
                if not chunk:
                    break
                fout.write(_decrypt_chunk(chunk, key, iv))
        return True
    except Exception as e:
        print(f"  [解密失败] {input_path.name}: {e}")
        if output_path.exists():
            output_path.unlink()
        return False


def decompress_lz4(input_path: Path, output_path: Path) -> bool:
    try:
        with open(input_path, "rb") as fin:
            data = lz4.frame.decompress(fin.read())
        with open(output_path, "wb") as fout:
            fout.write(data)
        return True
    except Exception as e:
        print(f"  [解压失败] {input_path.name}: {e}")
        return False


def extract_archive(archive: Path, dest: Path) -> None:
    """解压压缩包到 dest，zip 中文文件名自动修复 GBK 乱码。"""
    dest.mkdir(parents=True, exist_ok=True)
    ext = archive.suffix.lower()
    if ext == ".zip":
        with zipfile.ZipFile(archive) as zf:
            for zi in zf.infolist():
                name = zi.filename
                if not (zi.flag_bits & 0x800):  # 无 UTF-8 标记 → Windows 下多为 GBK
                    try:
                        name = zi.filename.encode("cp437").decode("gbk")
                    except (UnicodeEncodeError, UnicodeDecodeError):
                        pass
                target = dest / name
                if zi.is_dir():
                    target.mkdir(parents=True, exist_ok=True)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(zi) as src, open(target, "wb") as fout:
                    shutil.copyfileobj(src, fout)
    elif ext == ".7z":
        subprocess.run(["7z", "x", "-y", f"-o{dest}", str(archive)],
                       check=True, stdout=subprocess.DEVNULL)
    elif ext == ".rar":
        subprocess.run(["unrar", "x", "-o+", str(archive), str(dest) + "/"],
                       check=True, stdout=subprocess.DEVNULL)
    elif ext in (".tar", ".gz", ".bz2", ".xz"):
        with tarfile.open(archive) as tf:
            tf.extractall(dest)
    else:
        raise ValueError(f"不支持的压缩格式: {archive.name}")


def find_source_dir(base: Path) -> Path:
    """定位含 .enc 文件的最深公共目录（Logcat 与 log_qnx 的公共父目录）。"""
    encs = [p for p in base.rglob("*.enc") if p.is_file()]
    if not encs:
        raise FileNotFoundError(f"{base} 下未找到任何 .enc 文件")
    parents = [p.parent for p in encs]
    return Path(os.path.commonpath([str(p) for p in parents]))


def process(source_dir: Path, key: bytes, iv: bytes) -> None:
    output_dir = source_dir.parent / f"解密_解压_{source_dir.name}"
    if output_dir.exists():
        print(f"删除旧输出目录: {output_dir}")
        shutil.rmtree(output_dir)
    output_dir.mkdir(parents=True)

    decrypted = decompressed = failed = 0
    for enc in sorted(source_dir.rglob("*.enc")):
        rel = enc.relative_to(source_dir)
        mid = output_dir / rel.with_suffix("")          # 去掉 .enc
        mid.parent.mkdir(parents=True, exist_ok=True)
        if not decrypt_aes_cbc(enc, mid, key, iv):
            failed += 1
            continue
        decrypted += 1
        if mid.suffix.lower() == ".lz4":                 # 再去掉 .lz4
            final = mid.with_suffix("")
            if decompress_lz4(mid, final):
                mid.unlink()
                decompressed += 1
            else:
                failed += 1

    print(f"完成: 解密 {decrypted} 个, 解压 {decompressed} 个 .lz4, 失败 {failed} 个")
    print(f"输出目录: {output_dir}")
    if failed:
        sys.exit(1)


def main() -> None:
    ap = argparse.ArgumentParser(description="27HM Logcat 日志一键解密解压")
    ap.add_argument("input", help="压缩包或已解压目录")
    ap.add_argument("--key", choices=list(AES_CONFIGS), default="dev",
                    help="密钥类型 (默认 dev)")
    args = ap.parse_args()

    cfg = AES_CONFIGS[args.key]
    if not cfg["key"] or not cfg["iv"]:
        sys.exit(f"错误: {cfg['name']} 尚未配置，请在脚本顶部 AES_CONFIGS 中填入 key/iv")
    key, iv = bytes.fromhex(cfg["key"]), bytes.fromhex(cfg["iv"])

    src = Path(args.input).expanduser().resolve()
    if not src.exists():
        sys.exit(f"错误: 输入不存在: {src}")

    if src.is_dir():
        source_dir = find_source_dir(src)
    else:
        extract_dir = src.parent / src.stem
        print(f"解压 {src.name} -> {extract_dir}")
        try:
            extract_archive(src, extract_dir)
        except Exception as e:
            sys.exit(f"解压失败: {e}")
        source_dir = find_source_dir(extract_dir)

    print(f"密钥: {cfg['name']}    日志目录: {source_dir}")
    process(source_dir, key, iv)


if __name__ == "__main__":
    main()
