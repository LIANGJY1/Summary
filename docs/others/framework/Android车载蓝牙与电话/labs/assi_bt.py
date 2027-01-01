"""第 07、09、10 篇共用的离线源码机制回放模型。

本文件只处理内置合成数据，不访问 Android 设备、蓝牙芯片、网络或紧急服务。
模型按源码审查时核对到的真实常量与分支编写，目的是把文字描述里的边界条件固定成可重复执行的断言。

对应源码位置（审查版本）：
- 128 字节车辆数据编码：Ecall.apk 内 com.adayo.app.ecall.msd.MsdBinaryBuilder / MsdBinaryLayout
- APF 副蓝牙模式机：NsrVehicleService .../bluetooth/AssiBluetoothMode.java、AssiBluetoothInterCon.java
- 前后头盔换位屏障：Hardwarelibs .../bt/anwBt/BtAnwManager.java（executeRoleSwitch / switchRole）
- Telecom 与头盔通话映射：NsrVehicleService .../bluetooth/AssiBluetoothCommand.java、AnwBluetoothAdapter.java
- eCall 拨号回退与拨号门禁：Ecall.apk 内 EcallDialCoordinator、PrdDialConstants、NativeEcallDialClient、TelephonyDialHelper
- BTPhone 静默 PBAP 授权检查：InCallServiceImpl.handleSilentContactsCheckResult
"""
import math
import re
import struct
import unittest

# ---------------------------------------------------------------------------
# 1. 128 字节大端车辆数据包（EcallMsdPayload -> MsdBinaryBuilder.build）
# ---------------------------------------------------------------------------

MSD_SIZE = 128
INVALID_MAS = 0x7FFFFFFF  # toMilliArcSecond 对 NaN / Infinity 返回的 int 常量

# MsdBinaryLayout 中显式声明的偏移常量（已在 dex 字段 value 中核对）
OFF_LONGITUDINAL_SPEED_DELTA = 107
OFF_LATERAL_SPEED_DELTA = 108
OFF_OCCUPANT_COUNT = 109
OFF_ROLLOVER_ACCIDENT = 110
OFF_POST_COLLISION_DANGER_CHECK = 111
OFF_COLLISION_TYPE = 112
OFF_POST_COLLISION_ATTITUDE = 113
OFF_VEHICLE_SPEED = 114
OFF_AIRBAG_STATUS = 115
OFF_ALERT_PHONE_START = 116
ALERT_PHONE_LENGTH = 11
OFF_COORDINATE_SYSTEM_TYPE = 127


def to_milli_arc_second(deg):
    """Java 语义：Math.round(deg * 3.6e6) 后 long-to-int 截断；NaN/Inf 返回 0x7FFFFFFF。"""
    if math.isnan(deg) or math.isinf(deg):
        return INVALID_MAS
    rounded = math.floor(deg * 3_600_000.0 + 0.5)
    # Java long-to-int：取低 32 位有符号表示
    return ((int(rounded) + 2**31) % 2**32) - 2**31


def format_phone_11(raw):
    """formatPhone11：去非数字；超长留末 11 位，不足左补 '0'，返回 11 字节 ASCII。"""
    digits = re.sub(r"\D", "", raw or "")
    if len(digits) > ALERT_PHONE_LENGTH:
        digits = digits[-ALERT_PHONE_LENGTH:]
    digits = digits.rjust(ALERT_PHONE_LENGTH, "0")
    return digits.encode("ascii")


def sample_msd_payload(**overrides):
    p = dict(
        version_info=1,
        identifier=1,
        automatic_trigger=True,
        test_call=False,
        vehicle_type=1,
        vin="LSVAU2180N2000001",  # 17 位合成 VIN，非真实车辆
        power_type=2,
        trigger_time_utc_seconds=1_800_000_000,
        accident_longitude=123.456,
        accident_latitude=41.8,
        previous_nine_points=[(123.0 + i * 0.01, 41.0 + i * 0.01) for i in range(9)],
        longitudinal_speed_delta=15,
        lateral_speed_delta=3,
        occupant_count=2,
        rollover_accident=0,
        post_collision_danger_check=0,
        collision_type=1,
        post_collision_attitude=0,
        vehicle_speed=48,
        airbag_status=1,
        alert_phone_no="400-000-0000",
        coordinate_system_type=0,
    )
    p.update(overrides)
    return p


def build_msd_128(payload):
    vin = payload["vin"]
    if len(vin) != 17:
        raise ValueError("VIN 必须为 17 位")
    try:
        vin_bytes = vin.encode("ascii")
    except UnicodeEncodeError as exc:
        raise ValueError("VIN 必须为 17 位 ASCII") from exc
    if len(vin_bytes) != 17:
        raise ValueError("VIN 必须为 17 位")

    points = payload["previous_nine_points"]
    if len(points) != 9 or any(len(pt) != 2 for pt in points):
        raise ValueError("previousNinePoints 必须为 9 组经纬度")

    buf = bytearray()
    # 前 5 个单字节字段，顺序与字节码中的 iget 顺序一致
    buf.append(payload["version_info"] & 0xFF)
    buf.append(payload["identifier"] & 0xFF)
    buf.append(1 if payload["automatic_trigger"] else 0)
    buf.append(1 if payload["test_call"] else 0)
    buf.append(payload["vehicle_type"] & 0xFF)
    buf.extend(vin_bytes)  # 5..21
    buf.append(payload["power_type"] & 0xFF)  # 22
    # long -> int 截断后按大端有符号 int 写 4 字节
    secs32 = ((int(payload["trigger_time_utc_seconds"]) + 2**31) % 2**32) - 2**31
    buf.extend(struct.pack(">i", secs32))  # 23..26
    # 注意：先写经度 accidentLongitude，再写纬度 accidentLatitude
    buf.extend(struct.pack(">i", to_milli_arc_second(payload["accident_longitude"])))  # 27..30
    buf.extend(struct.pack(">i", to_milli_arc_second(payload["accident_latitude"])))  # 31..34
    for a, b in points:
        buf.extend(struct.pack(">i", to_milli_arc_second(a)))  # 每点下标 0
        buf.extend(struct.pack(">i", to_milli_arc_second(b)))  # 每点下标 1

    for key in (
        "longitudinal_speed_delta",
        "lateral_speed_delta",
        "occupant_count",
        "rollover_accident",
        "post_collision_danger_check",
        "collision_type",
        "post_collision_attitude",
        "vehicle_speed",
        "airbag_status",
    ):
        buf.append(payload[key] & 0xFF)  # 107..115 共 9 字节

    buf.extend(format_phone_11(payload["alert_phone_no"]))  # 116..126
    buf.append(payload["coordinate_system_type"] & 0xFF)  # 127
    assert len(buf) == MSD_SIZE
    return bytes(buf)


def parse_msd_128(data):
    if len(data) != MSD_SIZE:
        raise ValueError("MSD 长度必须为 128 字节")

    def mas_at(offset):
        raw = struct.unpack(">i", data[offset:offset + 4])[0]
        return None if raw == INVALID_MAS else raw / 3_600_000.0

    points = []
    for i in range(9):
        base = 35 + i * 8
        a = struct.unpack(">i", data[base:base + 4])[0]
        b = struct.unpack(">i", data[base + 4:base + 8])[0]
        points.append((None if a == INVALID_MAS else a / 3_600_000.0,
                       None if b == INVALID_MAS else b / 3_600_000.0))

    keys_9 = (
        "longitudinal_speed_delta", "lateral_speed_delta", "occupant_count",
        "rollover_accident", "post_collision_danger_check", "collision_type",
        "post_collision_attitude", "vehicle_speed", "airbag_status",
    )
    out = dict(
        version_info=data[0],
        identifier=data[1],
        automatic_trigger=data[2] != 0,
        test_call=data[3] != 0,
        vehicle_type=data[4],
        vin=data[5:22].decode("ascii"),
        power_type=data[22],
        trigger_time_utc_seconds=struct.unpack(">I", data[23:27])[0],
        accident_longitude=mas_at(27),
        accident_latitude=mas_at(31),
        previous_nine_points=points,
        alert_phone_no=data[116:127].decode("ascii"),
        coordinate_system_type=data[127],
    )
    for idx, key in enumerate(keys_9):
        out[key] = data[107 + idx]
    return out


# ---------------------------------------------------------------------------
# 2. APF 副蓝牙模式机（AssiBluetoothMode）——虚拟时钟、无真实 sleep
# ---------------------------------------------------------------------------

class Mode:
    NONE = 0
    MEDIA = 1
    PHONE = 2
    PHONE_CALL = 3
    INTERCOM = 4
    VOICE = 5
    MEDIA_DEBOUNCE_MS = 300

    # ANW 常量（已在 AnWBT_Service_Adapter.java 核对）
    PROFILE_DISCONNECTED = 0
    PROFILE_CONNECTED = 2
    SCO_CONNECTED = 0
    SCO_DISCONNECTED = 1
    VR_END = 0
    VR_START = 1


class AssiModeMachine:
    """按 AssiBluetoothMode.java 字段与分支精简建模。

    保留以下关键行为：
    - currMode（焦点推导的目标模式）与 assiMode（已生效模式）分离；
    - 回落 MEDIA 延迟 300ms，非 MEDIA 立即下发并撤掉挂起的 MEDIA 消息；
    - 从非 NONE 切到新模式时先关闭旧模式、写 pendingMode 并停在 NONE，等待触发点执行；
    - executePendingMode 的三个触发点及 SCO=DISCONNECTED(1) / VR=END(0) 双条件；
    - 初值 scoState=-1、voiceState=-1（用于复现“从未上报过 VR 时的 pending 卡住”）；
    - 各模式开启的前置设备条件（电话要前排连接、对讲要前后都连接）。
    """

    def __init__(self):
        self.now_ms = 0
        self.assi_mode = Mode.NONE
        self.curr_mode = -1
        self.pending_mode = Mode.NO_PENDING if hasattr(Mode, "NO_PENDING") else -1
        self.sco_state = -1      # AssiBluetoothAttributes 初值 -1
        self.voice_state = -1    # AssiBluetoothAttributes 初值 -1
        self.mic_state = -100    # AssiBluetoothAttributes 初值 -100
        self.front_connected = False
        self.back_connected = False
        self.front_media_play = False
        self.back_media_play = False
        self.anw_calls = []      # 记录下发给 ANW 适配层的动作
        self._timers = []        # (due_ms, seq, kind, fn)
        self._seq = 0

    def _schedule(self, delay_ms, kind, fn):
        self._seq += 1
        self._timers.append((self.now_ms + delay_ms, self._seq, kind, fn))

    def advance(self, delta_ms):
        target = self.now_ms + delta_ms
        while True:
            due = [t for t in self._timers if t[0] <= target]
            if not due:
                break
            due.sort(key=lambda t: (t[0], t[1]))
            t = due[0]
            self._timers.remove(t)
            self.now_ms = t[0]
            t[3]()
        self.now_ms = target

    # ---- 焦点推导（convertUsageToMode + convertAudioFocusInfosToMode）----
    @staticmethod
    def convert_usage_to_mode(usage, package_name):
        intercom_source = usage == "VOICE_COMMUNICATION" and package_name == "com.yadea.apf.vehicleservice"
        phone_usages = {
            "VOICE_COMMUNICATION", "VOICE_COMMUNICATION_SIGNALLING", "NOTIFICATION_RINGTONE",
            "CP_MAIN_PHONE", "CP_MAIN_ALERT", "EMERGENCY", "ASSISTANT",
            "CP_ENHANCE_SIRI", "CP_MAIN_SIRI",
        }
        voice_active = {
            "VOICE_COMMUNICATION", "ASSISTANT", "CP_ENHANCE_SIRI",
            "CP_MAIN_SIRI", "CP_MAIN_PHONE",
        }
        if intercom_source:
            return Mode.INTERCOM
        if usage in phone_usages:
            return Mode.PHONE_CALL if usage in voice_active else Mode.PHONE
        return Mode.MEDIA

    def on_focus_holders(self, holders):
        """holders: [(usage, package_name), ...]"""
        if not holders:
            self._set_target_mode(Mode.MEDIA)
            return
        mode = Mode.NONE
        for usage, pkg in holders:
            c_mode = self.convert_usage_to_mode(usage, pkg)
            if c_mode >= mode:  # 源码按数值大小取最大 cMode
                mode = c_mode
        self._set_target_mode(mode)

    def _set_target_mode(self, mode):
        if mode == self.curr_mode:
            return
        self.curr_mode = mode
        if mode == Mode.MEDIA:
            self._schedule(Mode.MEDIA_DEBOUNCE_MS, "media_switch", lambda: self.set_mode(mode))
        else:
            self._timers = [t for t in self._timers if t[2] != "media_switch"]
            self.set_mode(mode)

    # ---- 模式切换主链 ----
    def set_mode(self, mode):
        if mode == self.assi_mode:
            return
        if mode == Mode.NONE:
            self._set_mic_state(0)
            self.assi_mode = Mode.NONE
            self.front_media_play = False
            self.back_media_play = False
            return
        if self.assi_mode != Mode.NONE:
            self._apply_mode_impl(self.assi_mode, enable=False)
            self.pending_mode = mode
            return
        self._apply_mode_impl(mode, enable=True)

    def _apply_mode_impl(self, mode, enable):
        self.pending_mode = -1  # setAssiBluetoothModeImpl 首行 clearPendingMode
        if mode == Mode.MEDIA:
            ret = self._set_all_media(enable)
        elif mode in (Mode.PHONE, Mode.PHONE_CALL):
            ret = self._set_phone(enable, mic=enable and mode == Mode.PHONE_CALL)
        elif mode == Mode.INTERCOM:
            ret = self._set_intercom(enable)
        else:
            return
        if ret != 0:
            return
        self.assi_mode = mode if enable else Mode.NONE

    def _set_all_media(self, enable):
        # 与源码 openAllConnectedDeviceMediaMode 的 fRet/bRet 初值与判断保持一致
        f_ret, b_ret = 1, 1
        if self.front_connected:
            f_ret = self._set_media_one(True, enable)
        if self.back_connected:
            b_ret = self._set_media_one(False, enable)
        if not enable:
            self._set_media_one(True, False)
            self._set_media_one(False, False)
            return 0
        return 0 if (f_ret == 0 or b_ret == 0) else -1

    def _set_media_one(self, is_front, enable):
        conn = self.front_connected if is_front else self.back_connected
        mac = "FRONT" if is_front else "BACK"
        if not conn:
            self.anw_calls.append(("media_skip_disconnected", mac))
            return -1
        self.anw_calls.append(("avrcp_control", mac, 0 if enable else 2))
        if is_front:
            self.front_media_play = bool(enable)
        else:
            self.back_media_play = bool(enable)
        return 0

    def _set_phone(self, enable, mic=False):
        if enable and not self.front_connected:
            return -1
        self.anw_calls.append(("hfpag_voice_recognition", 1 if enable else 0))
        if mic:
            self._set_mic_state(1 if enable else 0)
        return 0

    def _set_mic_state(self, state):
        if self.mic_state == state:
            return
        self.mic_state = state
        self.anw_calls.append(("set_mic_enable", state))

    def _set_intercom(self, enable):
        if enable and not (self.front_connected and self.back_connected):
            return -1
        self.anw_calls.append(("intercom_enable", "FRONT", "BACK", 1 if enable else 0))
        return 0

    # ---- 异步状态回调与 executePendingMode 触发条件 ----
    def on_sco_status(self, state):
        if self.sco_state == state:
            return
        self.sco_state = state
        if state == Mode.SCO_DISCONNECTED and self.voice_state == Mode.VR_END:
            self._execute_pending()

    def on_voice_state(self, state):
        if self.voice_state == state:
            return
        self.voice_state = state
        if state == Mode.VR_END and self.sco_state == Mode.SCO_DISCONNECTED:
            self._execute_pending()

    def on_avrcp_play_status(self, is_front, playing):
        conn = self.front_connected if is_front else self.back_connected
        if not conn:
            return  # 源码此处提前 return，走不到后面的 executePendingMode 检查
        if is_front:
            self.front_media_play = playing
        else:
            self.back_media_play = playing
        if not self.front_media_play and not self.back_media_play:
            self._execute_pending()

    def _execute_pending(self):
        pending = self.pending_mode
        self.pending_mode = -1
        if pending != -1:
            self._apply_mode_impl(pending, enable=True)


# ---------------------------------------------------------------------------
# 3. 前后头盔换位屏障（BtAnwManager.executeRoleSwitch / switchRole）
# ---------------------------------------------------------------------------

class RoleSwitchBarrier:
    """对应 BtAnwManager.java:508-551 与 :1291-1306。

    字段初值按 Java 成员默认：mFrontScoState=0、mFrontVoiceRecognition=0、
    mFrontIntercomState=0、mRearScoState=0、mRearIntercomState=0。
    """

    def __init__(self, front_mac, rear_mac, front_play, front_call, rear_play, intercom):
        self.front_mac = front_mac
        self.rear_mac = rear_mac
        self.m_front_is_play = front_play
        self.m_front_is_call_mode = front_call
        self.m_rear_is_play = rear_play
        self.m_is_intercom_mode = intercom
        self.m_front_sco_state = 0
        self.m_front_vr = 0
        self.m_front_intercom = 0
        self.m_rear_sco_state = 0
        self.m_rear_intercom = 0
        self.effects = []

    def execute_role_switch(self):
        if (not self.m_front_is_play and not self.m_front_is_call_mode
                and not self.m_rear_is_play and not self.m_is_intercom_mode):
            self.front_mac, self.rear_mac = None, None
            self.effects.append(("SWITCH_ROLE", "direct"))
            return
        if self.m_front_is_call_mode:
            self.m_front_vr = 1
            self.m_front_sco_state = 1
        if self.m_is_intercom_mode:
            self.m_front_sco_state = 1
            self.m_front_intercom = 1
            self.m_rear_sco_state = 1
            self.m_rear_intercom = 1
        if self.m_front_is_play:
            self.effects.append(("AVRCP_PAUSE", "front"))
        if self.m_front_is_call_mode:
            self.effects.append(("VR_OFF",))
        if self.m_rear_is_play:
            self.effects.append(("AVRCP_PAUSE", "rear"))
        if self.m_is_intercom_mode:
            self.effects.append(("INTERCOM_OFF", "front", "rear"))

    def _try_commit(self):
        if self.front_mac is None or self.rear_mac is None:
            return
        call_clear = (not self.m_front_is_call_mode
                      or (self.m_front_sco_state == 0 and self.m_front_vr == 0))
        ic_clear = (not self.m_is_intercom_mode
                    or (self.m_front_sco_state == 0 and self.m_front_intercom == 0
                        and self.m_rear_sco_state == 0 and self.m_rear_intercom == 0))
        if not self.m_front_is_play and call_clear and not self.m_rear_is_play and ic_clear:
            self.effects.append(("SWITCH_ROLE", "after_quiesce"))
            self.m_front_is_call_mode = False
            self.m_is_intercom_mode = False
            self.front_mac = None
            self.rear_mac = None

    def on_avrcp_pause(self, which):
        if self.m_front_is_play or self.m_rear_is_play:
            if which == "front" and self.front_mac is not None:
                self.m_front_is_play = False
                self._try_commit()
            elif which == "rear" and self.rear_mac is not None:
                self.m_rear_is_play = False
                self._try_commit()

    def on_sco_disconnected(self, which):
        if which == "front" and self.front_mac is not None:
            self.m_front_sco_state = 0
            self._try_commit()
        elif which == "rear" and self.rear_mac is not None:
            self.m_rear_sco_state = 0
            self._try_commit()

    def on_voice_recognition_end(self, which, vr_value=0):
        if which == "front" and self.front_mac is not None:
            self.m_front_vr = vr_value
            self._try_commit()

    def on_intercom_end(self, which, value=0):
        if self.m_is_intercom_mode:
            if which == "front" and self.front_mac is not None:
                self.m_front_intercom = value
                self._try_commit()
            elif which == "rear" and self.rear_mac is not None:
                self.m_rear_intercom = value
                self._try_commit()


# ---------------------------------------------------------------------------
# 4. Telecom <-> 头盔通话桥与命令映射（AssiBluetoothCommand / AnwBluetoothAdapter）
# ---------------------------------------------------------------------------

def to_hfp_call_state(telecom_state):
    table = {
        "ACTIVE": "CALL_STATE_ACTIVE",
        "AUDIO_PROCESSING": "CALL_STATE_ACTIVE",
        "PULLING_CALL": "CALL_STATE_ACTIVE",
        "HOLDING": "CALL_STATE_HELD",
        "NEW": "CALL_STATE_DIALING",
        "DIALING": "CALL_STATE_DIALING",
        "CONNECTING": "CALL_STATE_DIALING",
        "SELECT_PHONE_ACCOUNT": "CALL_STATE_DIALING",
        "RINGING": "CALL_STATE_INCOMING",
        "SIMULATED_RINGING": "CALL_STATE_INCOMING",
        "DISCONNECTED": "CALL_STATE_TERMINATED",
        # 注意：DISCONNECTING 不在表中，源码返回 -1 被忽略
    }
    return table.get(telecom_state)


def helmet_hfp_event(event_id, value=0, is_ringing=False):
    """模拟 AnwBluetoothAdapter 分发 + AssiBluetoothCommand.mCallback 执行后的 Telecom 动作。"""
    if event_id == "AG_REC_CHUP":
        cmd = 0
    elif event_id == "AG_REC_REQUEST":
        cmd = value
    else:
        cmd = None

    if cmd is not None:
        if cmd == 1:
            return ("acceptRingingCall",) if is_ringing else ("noop_no_ringing_call",)
        if cmd == 0:
            return ("endCall",)

    if event_id == "AG_REC_BVRA":
        return ("broadcast_TOGGLE_SPEECH",) if value == 1 else ("noop_stop_no_impl",)
    return ("noop_unhandled_event",)


# 当前源码审查事实固化（2026-12-31）：四个页面的 onSosClick 中只有 MainActivity 发 eCall 广播。
# 后续若修复了其余三个页面的占位日志回调，请同步更新本字典与对应测试断言。
SOS_PAGE_BEHAVIOR = {
    "MainActivity": {"broadcast": True, "trigger_type": "bluetooth_sos", "log": "[Call]SOS......"},
    "CallCenterActivity": {"broadcast": False, "log": "[Call]SOS"},
    "CallingActivity": {"broadcast": False, "log": "[Call]SOS###"},
    "ThreeWayCallingActivity": {"broadcast": False, "log": "[Call]SOS~~~"},
}


def silent_contacts_clears_cache(result, size):
    """result != 0 保留缓存；result == 0 且 size == 0 才清缓存。"""
    return result == 0 and size == 0


# ---------------------------------------------------------------------------
# 5. eCall 拨号调度与 SIM 门禁（EcallDialCoordinator / TelephonyDialHelper）
# ---------------------------------------------------------------------------

REDIAL_DELAY_MS = (10_000, 20_000, 30_000)
MAX_REDIAL_ATTEMPTS = 3
EMERGENCY_NUMBERS = ("120", "110")
ECALL_COUNTDOWN_SEC = {
    "IMU_COLLISION_L1": 10,
    "IMU_COLLISION_L2": 0,
    "IMU_COLLISION_L3": 0,
    "SOS_BLUETOOTH": 0,
}
ECALL_AUTOMATIC_SCENARIO = {
    "IMU_COLLISION_L1": True,
    "IMU_COLLISION_L2": True,
    "IMU_COLLISION_L3": True,
    "SOS_BLUETOOTH": False,
}
SIM_ACCOUNT = "sim_phone_account"
BLUETOOTH_ACCOUNT = "hfp_bluetooth_account"


def ecall_needs_countdown(cause):
    return ECALL_AUTOMATIC_SCENARIO[cause] and ECALL_COUNTDOWN_SEC[cause] > 0


def simulate_ecall_dial(center_results, user_cancel_on_center_attempt=None):
    """模拟中心号首拨 + 最多 3 次重拨（间隔 10s/20s/30s）-> 紧急号 120、110 的顺序回退。

    center_results: 长度为 4 的布尔序列，依次代表首拨与第 1..3 次重拨是否接通。
    返回事件列表 [(相对毫秒, 动作, 参数), ...]。
    """
    timeline = []
    t_ms = 0
    for attempt_idx in range(1, MAX_REDIAL_ATTEMPTS + 2):  # 首拨(1) + 最多 3 次重拨(2..4)
        timeline.append((t_ms, "DIAL_CENTER", attempt_idx))
        if user_cancel_on_center_attempt == attempt_idx:
            timeline.append((t_ms, "USER_CANCELLED_STOP", None))
            return timeline
        if center_results[attempt_idx - 1]:
            timeline.append((t_ms, "CONNECTED_CENTER", attempt_idx))
            return timeline
        # 本次失败
        if attempt_idx <= MAX_REDIAL_ATTEMPTS:
            # 源码先展示 preRedialFailUiMs=1000ms 提示，再按 redialDelaysMs 等待下次重拨
            timeline.append((t_ms + 1_000, "PRE_REDIAL_UI_SHOWN", attempt_idx))
            delay = max(0, REDIAL_DELAY_MS[attempt_idx - 1])
            timeline.append((t_ms + delay, "REDIAL_SCHEDULED", delay))
            t_ms += delay

    # 中心首拨 + 3 次重拨全部失败，进入紧急号回退 120 -> 110
    for num in EMERGENCY_NUMBERS:
        timeline.append((t_ms, "DIAL_EMERGENCY_FALLBACK", num))
        if num == "120" and center_results and len(center_results) >= 4 and center_results[-1] == "connected_120":
            timeline.append((t_ms, "CONNECTED_EMERGENCY", num))
            return timeline
    timeline.append((t_ms, "ALL_ATTEMPTS_FAILED", None))
    return timeline


def telephony_sim_gate(accounts):
    """TelephonyDialHelper.resolveSimOutgoingPhoneAccount：只挑 SIM 账户，拒绝蓝牙默认兜底。"""
    sims = [a for a in accounts if a == SIM_ACCOUNT]
    if sims:
        return ("placeCall_with_sim_account", sims[0])
    return ("refuse_bluetooth_default_fallback", None)


# ---------------------------------------------------------------------------
# 单元测试
# ---------------------------------------------------------------------------

class MsdLayoutTests(unittest.TestCase):
    def test_total_128_and_all_boundaries(self):
        data = build_msd_128(sample_msd_payload())
        self.assertEqual(len(data), 128)
        self.assertEqual(data[0], 1)  # version_info
        self.assertEqual(data[2], 1)  # automatic_trigger=True
        self.assertEqual(data[3], 0)  # test_call=False
        self.assertEqual(data[5:22].decode("ascii"), "LSVAU2180N2000001")
        self.assertEqual(data[22], 2)  # power_type
        self.assertEqual(struct.unpack(">I", data[23:27])[0], 1_800_000_000)
        self.assertEqual(struct.unpack(">i", data[27:31])[0], int(round(123.456 * 3_600_000)))
        self.assertEqual(struct.unpack(">i", data[31:35])[0], int(round(41.8 * 3_600_000)))
        self.assertEqual(data[OFF_VEHICLE_SPEED], 48)
        self.assertEqual(data[OFF_AIRBAG_STATUS], 1)
        self.assertEqual(len(data[116:127]), 11)
        self.assertEqual(data[127], 0)
        parsed = parse_msd_128(data)
        self.assertAlmostEqual(parsed["accident_longitude"], 123.456, places=5)
        self.assertAlmostEqual(parsed["accident_latitude"], 41.8, places=5)
        self.assertEqual(len(parsed["previous_nine_points"]), 9)
        self.assertAlmostEqual(parsed["previous_nine_points"][3][0], 123.03, places=5)

    def test_longitude_comes_before_latitude(self):
        data = build_msd_128(sample_msd_payload(accident_longitude=120.0, accident_latitude=40.0))
        # 经度 120*3.6e6 = 432,000,000；纬度 40*3.6e6 = 144,000,000
        self.assertEqual(struct.unpack(">i", data[27:31])[0], 432_000_000)
        self.assertEqual(struct.unpack(">i", data[31:35])[0], 144_000_000)
        # 十进制度直接当整数填进去会得到完全不同的字节（防止误把度当 mAS）
        self.assertNotEqual(struct.unpack(">i", data[31:35])[0], 40)

    def test_validate_vin_and_previous_nine_points(self):
        with self.assertRaisesRegex(ValueError, "VIN 必须为 17 位"):
            build_msd_128(sample_msd_payload(vin="TOO_SHORT_VIN"))
        with self.assertRaisesRegex(ValueError, "VIN 必须为 17 位"):
            build_msd_128(sample_msd_payload(vin="LSVAU2180N中文001"))
        with self.assertRaisesRegex(ValueError, "previousNinePoints 必须为 9 组经纬度"):
            build_msd_128(sample_msd_payload(previous_nine_points=[(1.0, 2.0)] * 8))
        with self.assertRaises(ValueError):
            parse_msd_128(b"\x00" * 127)

    def test_format_phone_11_rules(self):
        self.assertEqual(format_phone_11("138-0013-8000"), b"13800138000")
        # 带 +86 共 13 位数字时，substring(len-11) 保留末 11 位
        self.assertEqual(format_phone_11("+86 13800138000"), b"13800138000")
        self.assertEqual(format_phone_11("123"), b"00000000123")
        self.assertEqual(format_phone_11(""), b"00000000000")

    def test_nan_and_infinity_return_invalid_sentinel(self):
        self.assertEqual(to_milli_arc_second(float("nan")), INVALID_MAS)
        self.assertEqual(to_milli_arc_second(float("inf")), INVALID_MAS)
        data = build_msd_128(sample_msd_payload(accident_longitude=float("nan")))
        self.assertIsNone(parse_msd_128(data)["accident_longitude"])
        self.assertIsNotNone(parse_msd_128(data)["accident_latitude"])


class AssiModeMachineTests(unittest.TestCase):
    def test_media_target_held_as_curr_when_no_headset_connected(self):
        m = AssiModeMachine()
        # 两台耳机都未连接：currMode 经 300ms 变为 MEDIA，但 openAllConnectedDeviceMediaMode 返回 -1，assiMode 仍停 NONE
        m.on_focus_holders([("MUSIC", "com.player")])
        m.advance(300)
        self.assertEqual(m.curr_mode, Mode.MEDIA)
        self.assertEqual(m.assi_mode, Mode.NONE)
        # 头盔随后连上，上层调 setMode(currBluetoothMode) 才真正进入 MEDIA
        m.front_connected = True
        m.set_mode(m.curr_mode)
        self.assertEqual(m.assi_mode, Mode.MEDIA)

    def test_media_fallback_debounced_and_cancelled_by_voice(self):
        m = AssiModeMachine()
        m.front_connected = True  # 有头盔在线才能成功打开媒体模式
        # 初始焦点为媒体，300ms 后进入 MEDIA
        m.on_focus_holders([("MUSIC", "com.player")])
        self.assertEqual(m.assi_mode, Mode.NONE)
        m.advance(299)
        self.assertEqual(m.assi_mode, Mode.NONE)
        m.advance(1)
        self.assertEqual(m.assi_mode, Mode.MEDIA)

        # 焦点持有者清空要回 MEDIA，但在 300ms 内来了电话焦点 -> 撤销 MEDIA 立即走 PHONE_CALL
        m.on_focus_holders([])
        m.advance(100)
        self.assertEqual(m.curr_mode, Mode.MEDIA)
        m.on_focus_holders([("VOICE_COMMUNICATION", "com.android.bluetooth")])
        self.assertEqual(m.assi_mode, Mode.NONE, "先退出 MEDIA，目标 PHONE_CALL 挂入 pendingMode")
        self.assertEqual(m.pending_mode, Mode.PHONE_CALL)
        # ANW 回传 AVRCP 播放状态为非播放后，pending 才真正执行开启 PHONE_CALL
        m.on_avrcp_play_status(True, False)
        self.assertEqual(m.assi_mode, Mode.PHONE_CALL)
        m.advance(1_000)
        self.assertEqual(m.assi_mode, Mode.PHONE_CALL, "挂起的 MEDIA 去抖任务应被取消")

    def test_intercom_requires_both_headsets_and_focus_source(self):
        # 本应用自身的 USAGE_VOICE_COMMUNICATION 才映射为 INTERCOM，普通通话应用映射为 PHONE_CALL
        self.assertEqual(AssiModeMachine.convert_usage_to_mode("VOICE_COMMUNICATION", "com.other.app"), Mode.PHONE_CALL)
        self.assertEqual(
            AssiModeMachine.convert_usage_to_mode("VOICE_COMMUNICATION", "com.yadea.apf.vehicleservice"),
            Mode.INTERCOM,
        )
        m = AssiModeMachine()
        m.front_connected = True
        m.back_connected = False
        m.set_mode(Mode.INTERCOM)
        self.assertEqual(m.assi_mode, Mode.NONE)
        m.back_connected = True
        m.set_mode(Mode.INTERCOM)
        self.assertEqual(m.assi_mode, Mode.INTERCOM)
        self.assertIn(("intercom_enable", "FRONT", "BACK", 1), m.anw_calls)

    def test_phone_call_enables_mic_but_phone_mode_does_not(self):
        m = AssiModeMachine()
        m.front_connected = True
        m.set_mode(Mode.PHONE)
        self.assertNotIn(("set_mic_enable", 1), m.anw_calls)
        # 从 PHONE(2) 直接切 PHONE_CALL(3)：走先关旧 -> pending -> 立即/条件执行路径
        m2 = AssiModeMachine()
        m2.front_connected = True
        m2.set_mode(Mode.PHONE_CALL)
        self.assertEqual(m2.assi_mode, Mode.PHONE_CALL)
        self.assertIn(("set_mic_enable", 1), m2.anw_calls)

    def test_stall_when_voice_state_stays_initial_minus_one(self):
        m = AssiModeMachine()
        m.front_connected = True
        m.back_connected = True  # 保证后续恢复执行对讲时设备在线，隔离验证 voice_state=-1 门条件
        m.sco_state = Mode.SCO_CONNECTED  # 0：通话 SCO 已连，但未走头盔 BVRA，voice_state 一直为初值 -1
        m.set_mode(Mode.PHONE_CALL)
        self.assertEqual(m.assi_mode, Mode.PHONE_CALL)

        # 焦点切到对讲：先关 PHONE_CALL 进入 NONE 并挂起 pendingMode
        m.on_focus_holders([("VOICE_COMMUNICATION", "com.yadea.apf.vehicleservice")])
        self.assertEqual(m.assi_mode, Mode.NONE)
        self.assertEqual(m.pending_mode, Mode.INTERCOM)

        # SCO 断开事件到达，但 voice_state 仍是 -1 != END(0)，executePendingMode 不被调用
        m.on_sco_status(Mode.SCO_DISCONNECTED)
        m.advance(60_000)
        self.assertEqual(m.assi_mode, Mode.NONE, "voice_state=-1 时 pending 应保持挂起（复现源码卡死条件）")
        self.assertEqual(m.pending_mode, Mode.INTERCOM)

        # 若随后意外收到一条 VR END(0)，状态翻转满足双条件，pending 才被顺带释放
        m.on_voice_state(Mode.VR_END)
        self.assertEqual(m.assi_mode, Mode.INTERCOM)
        self.assertEqual(m.pending_mode, -1)

    def test_pending_recovers_normally_when_sco_and_voice_both_settled(self):
        m = AssiModeMachine()
        m.front_connected = True
        m.back_connected = True
        m.sco_state = Mode.SCO_CONNECTED
        m.voice_state = Mode.VR_START
        m.set_mode(Mode.PHONE_CALL)
        m.set_mode(Mode.INTERCOM)
        self.assertEqual(m.assi_mode, Mode.NONE)
        self.assertEqual(m.pending_mode, Mode.INTERCOM)
        m.on_sco_status(Mode.SCO_DISCONNECTED)
        self.assertEqual(m.assi_mode, Mode.NONE, "VR 未 END 前 SCO 断开不应放行对讲")
        m.on_voice_state(Mode.VR_END)
        self.assertEqual(m.assi_mode, Mode.INTERCOM)

    def test_phone_mode_enable_requires_front_device_connected(self):
        m = AssiModeMachine()
        m.front_connected = False
        m.back_connected = True  # 仅后排连接，电话模式按源码要求前排连接
        m.set_mode(Mode.PHONE_CALL)
        self.assertEqual(m.assi_mode, Mode.NONE)


class RoleSwitchBarrierTests(unittest.TestCase):
    def test_idle_switches_immediately(self):
        b = RoleSwitchBarrier("F", "R", False, False, False, False)
        b.execute_role_switch()
        self.assertEqual(b.effects, [("SWITCH_ROLE", "direct")])

    def test_busy_waits_for_all_quiesce_callbacks_and_commits_once(self):
        b = RoleSwitchBarrier("F", "R", True, True, True, True)
        b.execute_role_switch()
        # 忙态不立即换位，只下发释放资源动作
        self.assertNotIn(("SWITCH_ROLE", "after_quiesce"), b.effects)
        self.assertIn(("AVRCP_PAUSE", "front"), b.effects)
        self.assertIn(("AVRCP_PAUSE", "rear"), b.effects)
        self.assertIn(("VR_OFF",), b.effects)
        self.assertIn(("INTERCOM_OFF", "front", "rear"), b.effects)

        b.on_avrcp_pause("front")
        b.on_avrcp_pause("rear")
        self.assertIsNotNone(b.front_mac, "通话与对讲未退出前不能换位")

        b.on_sco_disconnected("front")
        self.assertIsNotNone(b.front_mac)
        b.on_voice_recognition_end("front", 0)
        self.assertIsNotNone(b.front_mac, "对讲 SCO/intercom 状态未清完不能换位")

        b.on_sco_disconnected("front")  # 前 SCO 已为 0，本调用不改变其他标志
        b.on_intercom_end("front", 0)
        self.assertIsNotNone(b.front_mac)
        # 清齐对讲侧最后两个状态（front_sco 需保持 0，rear_sco/rear_intercom 需回 0）
        b.m_rear_sco_state = 0
        b.on_intercom_end("rear", 0)
        switches = [e for e in b.effects if e[0] == "SWITCH_ROLE"]
        self.assertEqual(switches, [("SWITCH_ROLE", "after_quiesce")])
        # 迟到回调不能重复触发第二次换位
        b.on_avrcp_pause("front")
        self.assertEqual(len([e for e in b.effects if e[0] == "SWITCH_ROLE"]), 1)


class BridgeAndECallTests(unittest.TestCase):
    def test_to_hfp_call_state_mapping(self):
        self.assertEqual(to_hfp_call_state("RINGING"), "CALL_STATE_INCOMING")
        self.assertEqual(to_hfp_call_state("SIMULATED_RINGING"), "CALL_STATE_INCOMING")
        self.assertEqual(to_hfp_call_state("HOLDING"), "CALL_STATE_HELD")
        self.assertEqual(to_hfp_call_state("SELECT_PHONE_ACCOUNT"), "CALL_STATE_DIALING")
        self.assertEqual(to_hfp_call_state("ACTIVE"), "CALL_STATE_ACTIVE")
        self.assertEqual(to_hfp_call_state("DISCONNECTED"), "CALL_STATE_TERMINATED")
        self.assertIsNone(to_hfp_call_state("DISCONNECTING"), "源码未映射 DISCONNECTING，返回 -1 被忽略")

    def test_helmet_hfp_and_bvra_events(self):
        self.assertEqual(helmet_hfp_event("AG_REC_CHUP"), ("endCall",))
        self.assertEqual(helmet_hfp_event("AG_REC_REQUEST", value=1, is_ringing=True), ("acceptRingingCall",))
        self.assertEqual(helmet_hfp_event("AG_REC_REQUEST", value=1, is_ringing=False), ("noop_no_ringing_call",))
        self.assertEqual(helmet_hfp_event("AG_REC_REQUEST", value=0, is_ringing=True), ("endCall",))
        self.assertEqual(helmet_hfp_event("AG_REC_BVRA", value=1), ("broadcast_TOGGLE_SPEECH",))
        self.assertEqual(helmet_hfp_event("AG_REC_BVRA", value=0), ("noop_stop_no_impl",))

    def test_sos_click_only_main_activity_broadcasts_current_code(self):
        broadcasting_pages = [k for k, v in SOS_PAGE_BEHAVIOR.items() if v["broadcast"]]
        self.assertEqual(broadcasting_pages, ["MainActivity"])
        for page in ("CallCenterActivity", "CallingActivity", "ThreeWayCallingActivity"):
            self.assertFalse(SOS_PAGE_BEHAVIOR[page]["broadcast"])
        self.assertEqual(SOS_PAGE_BEHAVIOR["MainActivity"]["trigger_type"], "bluetooth_sos")

    def test_silent_contacts_check_keeps_cache_on_failure(self):
        self.assertFalse(silent_contacts_clears_cache(result=-1, size=0), "查询失败保留缓存")
        self.assertFalse(silent_contacts_clears_cache(result=1, size=0))
        self.assertTrue(silent_contacts_clears_cache(result=0, size=0), "成功返回 0 条才清缓存")
        self.assertFalse(silent_contacts_clears_cache(result=0, size=120))

    def test_ecall_countdown_only_for_l1_collision(self):
        self.assertTrue(ecall_needs_countdown("IMU_COLLISION_L1"))
        self.assertEqual(ECALL_COUNTDOWN_SEC["IMU_COLLISION_L1"], 10)
        self.assertFalse(ecall_needs_countdown("IMU_COLLISION_L2"))
        self.assertFalse(ecall_needs_countdown("IMU_COLLISION_L3"))
        self.assertFalse(ecall_needs_countdown("SOS_BLUETOOTH"))

    def test_ecall_center_redials_then_120_and_110_fallback(self):
        # 中心首拨 + 3 次重拨全部失败
        timeline = simulate_ecall_dial([False, False, False, False])
        center_dials = [ev for ev in timeline if ev[1] == "DIAL_CENTER"]
        self.assertEqual([ev[2] for ev in center_dials], [1, 2, 3, 4], "首拨 1 次 + 重拨最多 3 次 = 共 4 次中心呼叫")
        self.assertEqual([ev[0] for ev in center_dials], [0, 10_000, 30_000, 60_000])
        emergencies = [ev[2] for ev in timeline if ev[1] == "DIAL_EMERGENCY_FALLBACK"]
        self.assertEqual(emergencies, ["120", "110"])
        self.assertEqual(timeline[-1][1], "ALL_ATTEMPTS_FAILED")

        # 第 1 次重拨即接通：不再拨 120/110
        ok_timeline = simulate_ecall_dial([False, True, False, False])
        self.assertFalse(any(ev[1] == "DIAL_EMERGENCY_FALLBACK" for ev in ok_timeline))
        self.assertEqual(ok_timeline[-1][1], "CONNECTED_CENTER")

    def test_ecall_user_cancel_never_redials_or_falls_back(self):
        timeline = simulate_ecall_dial([False, True, True, True], user_cancel_on_center_attempt=2)
        self.assertEqual(timeline[-1][1], "USER_CANCELLED_STOP")
        stop_idx = [i for i, ev in enumerate(timeline) if ev[1] == "USER_CANCELLED_STOP"][0]
        # 取消点之后不得再发起任何重拨调度、中心呼叫或紧急号兜底
        self.assertEqual(timeline[stop_idx:], [timeline[stop_idx]])
        after_stop = timeline[stop_idx + 1:]
        self.assertEqual(after_stop, [])
        self.assertEqual([ev[2] for ev in timeline if ev[1] == "DIAL_CENTER"], [1, 2])
        self.assertFalse(any(ev[1] == "DIAL_EMERGENCY_FALLBACK" for ev in timeline))

    def test_ecall_telephony_gate_refuses_bluetooth_fallback(self):
        self.assertEqual(telephony_sim_gate([BLUETOOTH_ACCOUNT])[0], "refuse_bluetooth_default_fallback")
        self.assertEqual(telephony_sim_gate([])[0], "refuse_bluetooth_default_fallback")
        self.assertEqual(telephony_sim_gate([BLUETOOTH_ACCOUNT, SIM_ACCOUNT]), ("placeCall_with_sim_account", SIM_ACCOUNT))


if __name__ == "__main__":
    unittest.main(verbosity=2)
