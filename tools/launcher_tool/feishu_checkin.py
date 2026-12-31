#!/usr/bin/env python3
"""无线/USB ADB 控制手机完成飞书考勤打卡（或链路测试）。

用法:
  python feishu_checkin.py <手机IP|usb> [端口] [PIN]        完整打卡流程
  python feishu_checkin.py --link-test [usb|手机IP] [PIN]   链路测试（不进考勤页）
  端口省略时自动发现；旧式带 5555 的调用仍然兼容。

用法与故障排查详见同目录 README.md。

2026-12 深度优化版（固化两个月实测故障经验）:
1. 端口自动发现: adb devices → 上次成功端口(状态文件 ~/.local/share/atlas/
   feishu_adb_port) → 显式参数 → 5555，逐个用 connect+echo 快速验证，
   成功端口持久化。无线调试端口漂移（5555→41213）后不再依赖固定值。
2. 链路自修复: shell 无响应(半失联)时依次 断开重连×2 → 重启本地 adb server×2，
   并用 ping 区分「手机不在网」(需物理检查) 与「adb 握手失败」(关开无线调试)。
3. 两种模式结束一律立即熄屏并恢复屏幕超时设置（try/finally 保证失败也熄屏）。
4. 提速: PIN 解锁/启动应用/熄屏收尾合并为单次 adb 调用；UI 查找为
   「rm+dump+cat 单调用」+ 截止时间轮询（替代固定长睡）；截图走 exec-out。
5. 熄屏超时流程内临时调大到 10 分钟（未插电也生效，修复中段黑屏故障），
   唤醒键先查亮屏状态再按（keyevent 26 是开关切换，防止把亮屏切灭）。
6. 「考勤签到」始终不出现时，自动做一次完整重启重试（覆盖点击被吞、
   页面不跳转的历史故障），仍失败才报中断。
"""

import os
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ATLAS_DIR = os.path.expanduser("~/.local/share/atlas")
PORT_STATE_FILE = os.path.join(ATLAS_DIR, "feishu_adb_port")
SCREEN_TIMEOUT_LONG = "600000"  # 流程期间熄屏超时临时调到 10 分钟（未插电也生效）
DUMP_REMOTE = "/sdcard/window_dump.xml"


class CheckinFail(Exception):
    """某个 UI 步骤最终未找到。"""


class AdbDevice:
    def __init__(self, ip: str, port: int | None = None, adb_path: str = "adb"):
        self.ip = ip
        self.port = port
        self.adb_path = adb_path
        self.usb_mode = (ip.lower() == "usb")
        self.device_serial = None

    # ---------- 底层 ----------
    def _run(self, args: list, check: bool = False, timeout: int = 30, quiet: bool = False):
        cmd = [self.adb_path]
        if self.device_serial:
            cmd.extend(["-s", self.device_serial])
        cmd.extend(args)
        if not quiet:
            print(f"> {' '.join(cmd)}")
        return subprocess.run(cmd, capture_output=True, text=True, check=check, timeout=timeout)

    def _shell(self, script: str, timeout: int = 25, quiet: bool = False):
        """单次 adb shell 执行一串命令（省无线往返）。"""
        return self._run(["shell", script], timeout=timeout, quiet=quiet)

    def _adb(self, *args, timeout: int = 15):
        return subprocess.run([self.adb_path, *args], capture_output=True, text=True, timeout=timeout)

    def _usb_serial(self) -> str:
        result = self._adb("devices", timeout=10)
        for line in result.stdout.strip().splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 2 and parts[1] == "device" and ":" not in parts[0]:
                return parts[0]
        return ""

    # ---------- 连接与自修复 ----------
    def _echo_ok(self, timeout: int = 6) -> bool:
        try:
            r = self._shell("echo ok", timeout=timeout, quiet=True)
            return r.returncode == 0 and r.stdout.strip() == "ok"
        except subprocess.TimeoutExpired:
            return False

    def _connect_current(self) -> bool:
        if self.usb_mode:
            serial = self._usb_serial()
            if not serial:
                return False
            self.device_serial = serial
            print(f"已选择 USB 设备: {serial}")
            return True
        print(f"> adb connect {self.device_serial}")
        try:
            r = self._adb("connect", self.device_serial, timeout=12)
        except subprocess.TimeoutExpired:
            return False
        out = ((r.stdout or "") + (r.stderr or "")).strip()
        if out:
            print(out)
        return self._echo_ok()

    def _persist_port(self):
        try:
            Path(PORT_STATE_FILE).write_text(str(self.port))
        except OSError:
            pass

    def _candidate_ports(self, explicit: int | None) -> list[int]:
        if self.usb_mode:
            return []
        ports = []
        if explicit:
            ports.append(explicit)
        try:
            out = self._adb("devices", timeout=10).stdout
            for line in out.strip().splitlines()[1:]:
                parts = line.split()
                if len(parts) >= 2 and parts[0].startswith(f"{self.ip}:") and parts[1] == "device":
                    try:
                        ports.append(int(parts[0].rsplit(":", 1)[1]))
                    except ValueError:
                        pass
        except subprocess.TimeoutExpired:
            pass
        try:
            ports.append(int(Path(PORT_STATE_FILE).read_text().strip()))
        except (OSError, ValueError):
            pass
        ports.append(5555)
        seen, ordered = set(), []
        for p in ports:
            if p not in seen:
                seen.add(p)
                ordered.append(p)
        return ordered

    def _try_candidates(self, ports) -> bool:
        for p in ports:
            self.port = p
            self.device_serial = f"{self.ip}:{p}"
            print(f"尝试端口 {p} ...")
            if self._connect_current():
                self._persist_port()
                print(f"通路就绪：{self.device_serial}（端口已记住，下次优先使用）")
                return True
        return False

    def ping_reachable(self) -> bool:
        try:
            r = subprocess.run(["ping", "-c", "2", "-W", "1", self.ip],
                               capture_output=True, text=True, timeout=10)
        except subprocess.TimeoutExpired:
            return False
        return r.returncode == 0

    def ensure_ready(self, explicit_port: int | None = None) -> bool:
        """连接并验证 shell 真正可用；失败按经验梯度自修复。"""
        if self.usb_mode:
            serial = self._usb_serial()
            if not serial:
                print("未找到 USB 连接的设备")
                return False
            self.device_serial = serial
            print(f"已选择 USB 设备: {serial}")
            return True

        ports = self._candidate_ports(explicit_port)
        if self._try_candidates(ports):
            return True

        print("直连失败，进入链路自修复 …")
        for _ in range(2):  # 阶段1: 断开重连（覆盖「连接挂着但 shell 挂起」的半失联）
            self._adb("disconnect", self.device_serial, timeout=10)
            time.sleep(1.5)
            if self._try_candidates(ports):
                return True

        if not self.ping_reachable():  # 阶段2: 区分不在网 vs 握手失败
            print("诊断：ping 手机 IP 不通——手机不在网络（WiFi 断开/休眠、关机或连了别的网），"
                  "远程无解，请物理检查手机 WiFi 与无线调试，或插 USB。")
            return False

        for _ in range(2):  # 阶段3: 重启本地 adb server 强制全新握手
            print("重启本地 adb server …")
            try:
                self._adb("disconnect", timeout=5)  # 先断开全部传输，避免卡死的连接阻塞 kill-server
            except Exception:
                pass
            try:
                self._adb("kill-server", timeout=8)
            except subprocess.TimeoutExpired:
                print("kill-server 超时（server 被卡死传输阻塞），pkill 强杀 adb 进程 …")
                try:
                    subprocess.run(["pkill", "-f", "adb"], capture_output=True, timeout=5)
                except Exception:
                    pass
            time.sleep(1.5)
            try:
                self._adb("start-server", timeout=10)
            except Exception:
                pass
            if self._try_candidates(ports):
                return True

        print("诊断：IP 可达但 adb 始终握手失败——请在手机上关开一次「无线调试」，或插 USB 后用 USB 模式。")
        return False

    # ---------- 屏幕与解锁 ----------
    def _screen_awake(self) -> bool:
        try:
            r = self._shell("dumpsys power | grep -c 'mWakefulness=Awake'", timeout=10)
            return r.stdout.strip().splitlines()[:1] == ["1"]
        except subprocess.TimeoutExpired:
            return True  # 查询不动就别按电源键

    def wake_if_needed(self):
        """keyevent 26 是开关切换：先查亮屏状态，防止把亮着的屏幕切灭。

        唤醒后验证确实点亮，未亮则再按（keyevent 可能被吞——连接刚建立时的已知竞态；
        vivo 息屏显示下尤其常见）。
        """
        for attempt in range(3):
            if self._screen_awake():
                if attempt:
                    print(f"屏幕已亮（第 {attempt + 1} 次唤醒生效）")
                else:
                    print("屏幕已亮，跳过唤醒")
                return
            print(f"唤醒屏幕（第 {attempt + 1} 次）")
            self._run(["shell", "input", "keyevent", "26"], timeout=15)
            time.sleep(1.0)
        if not self._screen_awake():
            print("警告：多次唤醒后屏幕仍未亮，继续流程（后续导航失败会走完整重启兜底）")

    def keep_awake_and_extend(self) -> str:
        """熄屏超时临时调大（未插电也生效，svc stayon 只对插电有效）。返回原值。"""
        try:
            r = self._shell("settings get system screen_off_timeout", timeout=10)
            orig = (r.stdout or "").strip()
        except subprocess.TimeoutExpired:
            orig = ""
        if not orig.isdigit():
            orig = "30000"
        self._shell(
            f"settings put system screen_off_timeout {SCREEN_TIMEOUT_LONG}; svc power stayon true",
            timeout=10,
        )
        print(f"熄屏超时临时调大到 10 分钟（原值 {orig}s），并保持常亮")
        return orig

    def screen_off_restore(self, orig_timeout: str):
        print("恢复熄屏超时并立即熄屏")
        self._shell(
            f"settings put system screen_off_timeout {orig_timeout}; "
            f"svc power stayon false; sleep 0.3; input keyevent 26",
            timeout=15,
        )

    def unlock(self, pin: str = ""):
        parts = ["input swipe 540 1800 540 800 300", "sleep 0.8"]
        if pin:
            print("输入 PIN 解锁（单调用批处理）")
            parts += [f"input keyevent KEYCODE_{d}" for d in pin]
            parts += ["sleep 0.2", "input keyevent 66"]
        else:
            print("未提供 PIN，仅上滑尝试解锁")
        parts.append("sleep 1.2")
        self._shell("; ".join(parts), timeout=25)

    def launch_feishu(self, package: str = "com.ss.android.lark"):
        print(f"启动飞书 {package}")
        self._shell(
            f"am force-stop {package}; sleep 0.5; "
            f"monkey -p {package} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1",
            timeout=25,
        )

    # ---------- UI 查找 ----------
    def wait_feishu_ready(self, deadline: float = 8.0) -> bool:
        """等飞书主界面渲染出内容（修复链路测试拍到冷启动白屏的竞态）。"""
        start = time.time()
        while time.time() - start < deadline:
            xml = self.dump_ui()
            if xml and any(k in xml for k in ("消息", "工作台", "邮箱", "签到")):
                print(f"飞书界面已渲染（{time.time() - start:.1f}s）")
                return True
            time.sleep(1.0)
        print("警告：飞书界面渲染超时，仍按当前状态截图")
        return False

    def dump_ui(self) -> str:
        """rm+dump+cat 单次调用，避免 pull 往返与读到上一次的旧文件。"""
        try:
            r = self._shell(
                f"rm -f {DUMP_REMOTE}; uiautomator dump {DUMP_REMOTE} >/dev/null 2>&1; "
                f"cat {DUMP_REMOTE} 2>/dev/null",
                timeout=25, quiet=True,
            )
        except subprocess.TimeoutExpired:
            return ""
        out = r.stdout or ""
        return out if "<hierarchy" in out else ""

    @staticmethod
    def _parse_root(xml: str):
        try:
            parser = ET.XMLParser(resolve_entities=False)
            return ET.fromstring(xml, parser=parser)
        except TypeError:
            return ET.fromstring(xml)

    def wait_and_tap(self, text: str, deadline: float = 12.0, partial: bool = True,
                     tap: bool = True, exact: bool = False, bottom: bool = False) -> bool:
        """轮询 dump 直到出现 text 并点击；deadline 秒内未出现返回 False。

        WebView 加载中 uiautomator 可能被 kill（137）或页面未渲染，靠轮询兜底。
        exact=True 仅匹配完整文本（避开聊天预览里的 partial 文本）；
        bottom=True 在多个命中里取最靠下的（底部标签栏永远在屏幕最下方）。
        """
        start = time.time()
        attempt = 0
        while time.time() - start < deadline:
            attempt += 1
            xml = self.dump_ui()
            if xml:
                root = self._parse_root(xml)
                # 已知会挡界面的弹窗：识别到标记文本就点「取消」（只取消，绝不点允许/更新）
                # （USB 已连接=插线系统弹窗；智能车载=飞书车载询问；
                #   允许USB调试=USB 调试 RSA 授权询问（非本机密钥，拒绝即可）；
                #   运行异常=飞书崩溃弹窗（「更新」会跳应用商店，只能点取消））
                dismissed = False
                for marker in ("USB 已连接", "智能车载", "允许USB调试", "运行异常"):
                    if any(marker in (n.attrib.get("text") or "") for n in root.iter("node")):
                        if self._find_and_tap(root, "取消", False, True):
                            print(f"已关闭「{marker}」弹窗（点取消）")
                            time.sleep(1.0)
                            dismissed = True
                        break
                if dismissed:
                    continue
                if self._find_and_tap(root, text, partial, tap, exact, bottom):
                    return True
            remain = deadline - (time.time() - start)
            if remain > 0:
                print(f"未找到 '{text}'（第 {attempt} 次，剩 {remain:.0f}s），重试 …")
                time.sleep(min(1.0, max(0.0, remain)))
        print(f"超时：{deadline:.0f}s 内未出现 '{text}'")
        return False

    def _find_and_tap(self, root, text: str, partial: bool, tap: bool,
                      exact: bool = False, bottom: bool = False) -> bool:
        hits = []
        for node in root.iter("node"):
            node_text = node.attrib.get("text", "")
            content_desc = node.attrib.get("content-desc", "")
            bounds = node.attrib.get("bounds", "")
            match = (text == node_text or text == content_desc)
            if not match and partial and not exact:
                match = text in node_text or text in content_desc
            if match and bounds:
                x1, y1, x2, y2 = _parse_bounds(bounds)
                hits.append(((x1 + x2) // 2, (y1 + y2) // 2))
        if not hits:
            return False
        if bottom:
            cx, cy = max(hits, key=lambda h: h[1])
        else:
            cx, cy = hits[0]
        if tap:
            print(f"点击 '{text}' 坐标 ({cx}, {cy})")
            self._run(["shell", "input", "tap", str(cx), str(cy)], timeout=15)
        else:
            print(f"命中 '{text}' 坐标 ({cx}, {cy})（dry-run 不点击）")
        return True

    # ---------- 收尾 ----------
    def screenshot(self, path: str) -> bool:
        print(f"截图保存到 {path}")
        try:
            cmd = [self.adb_path]
            if self.device_serial:
                cmd.extend(["-s", self.device_serial])
            cmd.extend(["exec-out", "screencap", "-p"])
            r = subprocess.run(cmd, capture_output=True, timeout=25)
            if r.returncode == 0 and r.stdout:
                Path(path).write_bytes(r.stdout)
                return True
        except Exception:
            pass
        print("截图失败：屏幕可能已关闭或设备未解锁")
        return False


def _parse_bounds(bounds: str):
    bounds = bounds.replace("][", ",").replace("[", "").replace("]", "")
    x1, y1, x2, y2 = [int(x) for x in bounds.split(",")]
    return x1, y1, x2, y2


def _find_adb() -> str:
    candidates = [
        "/home/liang/Android/Sdk/platform-tools/adb",
        os.path.expanduser("~/Android/Sdk/platform-tools/adb"),
    ]
    for candidate in candidates:
        if os.path.isfile(candidate):
            return candidate
    path = shutil.which("adb")
    if path:
        return path
    for candidate in ["/usr/bin/adb", "/usr/local/bin/adb"]:
        if os.path.isfile(candidate):
            return candidate
    return "adb"


def _navigate_and_punch(device) -> bool:
    """启动飞书并完成三步导航（工作台 → 考勤系统 → 考勤签到）。

    工作台用精确匹配+取最靠下命中：底部标签栏在屏幕最下方，且消息列表的
    聊天预览文本可能包含「工作台」字样，partial+首个匹配会误点进群聊
    （2026-12-24 实测）。
    """
    device.launch_feishu()
    if not device.wait_and_tap("工作台", 15.0, exact=True, bottom=True):
        return False
    if not device.wait_and_tap("考勤系统", 8.0):
        return False
    return device.wait_and_tap("考勤签到", 15.0)


def _wake_and_unlock(device, pin: str):
    """唤醒+解锁合并为单次 shell 调用。

    锁屏时 WindowManager 把熄屏超时压到 7 秒（2026-12-22 实测），分步做会来不及
    输 PIN 就熄屏，全程黑屏。KEYCODE_WAKEUP 只亮不灭，无 keyevent 26 的开关歧义。
    """
    parts = ["input keyevent KEYCODE_WAKEUP", "sleep 0.6",
             "input swipe 540 1800 540 800 300", "sleep 0.8"]
    if pin:
        parts += [f"input keyevent KEYCODE_{d}" for d in pin]
        parts += ["sleep 0.2", "input keyevent 66"]
    parts.append("sleep 1.2")
    print("唤醒并解锁（单调用）")
    device._shell("; ".join(parts), timeout=25, quiet=True)


def run_checkin(device, pin: str):
    start = time.time()
    orig_timeout = "30000"
    try:
        _wake_and_unlock(device, pin)
        orig_timeout = device.keep_awake_and_extend()
        if not _navigate_and_punch(device):
            # 历史故障：唤醒键被吞屏幕没亮（流程全跑在黑屏上）、点击被吞页面不跳转、
            # WebView 会话过期等。完整重启一次：重新唤醒+解锁拿新会话。
            print("导航失败，执行一次完整重启重试（重新唤醒+解锁）…")
            _wake_and_unlock(device, pin)
            if not _navigate_and_punch(device):
                raise CheckinFail("考勤签到（重启后）")
        # 等成功弹窗渲染出来再截图（2026-12-14 实测：立即截图只拍到「正在签到中」加载态）
        device.wait_and_tap("打卡成功", 8.0, tap=False)
        print(f"打卡流程已执行完毕（耗时 {time.time() - start:.1f} 秒）")
        device.screenshot("/tmp/feishu_checkin_result.png")
        print("结果截图 /tmp/feishu_checkin_result.png")
    except CheckinFail as step:
        print(f"无法找到 '{step}'，打卡中断")
        device.screenshot("/tmp/feishu_checkin_failed.png")
        print("已保存失败截图 /tmp/feishu_checkin_failed.png")
    except Exception:
        import traceback
        traceback.print_exc()
        device.screenshot("/tmp/feishu_checkin_failed.png")
        print("已保存失败截图 /tmp/feishu_checkin_failed.png")
    finally:
        # 无论成功失败，任务结束立即熄屏并恢复屏幕超时设置
        device.screen_off_restore(orig_timeout)


def run_link_test(device, pin: str):
    """链路测试：唤醒 →（有 PIN 时）解锁 → 启动应用 → 截图 → 立即熄屏。"""
    start = time.time()
    orig_timeout = "30000"
    try:
        _wake_and_unlock(device, pin)
        if not pin:
            print("未提供 PIN，跳过解锁（锁屏下仅验证到应用拉起）")
        orig_timeout = device.keep_awake_and_extend()
        print("启动应用 com.ss.android.lark")
        device._shell(
            "monkey -p com.ss.android.lark -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1",
            timeout=20,
        )
        device.wait_feishu_ready(8.0)
        device.screenshot("/tmp/feishu_checkin_linktest.png")
        print(f"链路测试完成（耗时 {time.time() - start:.1f} 秒，已熄屏）")
    finally:
        device.screen_off_restore(orig_timeout)


def _usage():
    print("用法: python feishu_checkin.py <手机IP|usb> [端口] [PIN]      # 端口省略=自动发现")
    print("      python feishu_checkin.py --link-test [usb|手机IP] [PIN]")
    print("示例: python feishu_checkin.py 192.168.1.100 1234")
    print("      python feishu_checkin.py 192.168.1.100 5555 1234   # 旧式带端口仍兼容")
    print("      python feishu_checkin.py --link-test 192.168.1.100 1234")


def main():
    args = sys.argv[1:]
    link = bool(args) and args[0] == "--link-test"
    if link:
        args = args[1:]
    if not args or args[0] in ("-h", "--help"):
        _usage()
        sys.exit(0 if args else 1)

    ip = args[0]
    if link:
        port = None
        pin = args[1] if len(args) > 1 else ""
    else:
        # 两种调用格式按参数个数无歧义区分：
        #   IP PIN          （2026-12 新式，端口自动发现）
        #   IP 端口 PIN     （旧式兼容，如 IP 5555 PIN）
        if len(args) >= 3 and args[1].isdigit():
            port = int(args[1])
            pin = args[2]
        else:
            port = None
            pin = args[1] if len(args) > 1 else ""

    adb_path = _find_adb()
    if adb_path == "adb" and not shutil.which("adb"):
        print("错误：未找到 adb，请确认 Android SDK platform-tools 已加入 PATH")
        sys.exit(1)

    print(f"使用 adb: {adb_path}")
    device = AdbDevice(ip, port, adb_path)

    if not device.ensure_ready(port):
        if device.usb_mode:
            print("连接失败，请确认手机已通过 USB 连接并授权调试")
        else:
            print("连接失败（详见上方诊断），无法继续打卡")
        sys.exit(1)

    if link:
        run_link_test(device, pin)
    else:
        run_checkin(device, pin)


if __name__ == "__main__":
    main()
