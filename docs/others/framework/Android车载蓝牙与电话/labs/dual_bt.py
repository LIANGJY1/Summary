"""第 10 篇的内存实验。仅处理构造的 ASCII 事件。"""
import unittest
from dataclasses import dataclass


def lines(chunks):
    pending = bytearray()
    for chunk in chunks:
        pending.extend(chunk)
        while b"\r\n" in pending:
            row, _, pending = pending.partition(b"\r\n")
            yield row.decode("ascii")
    if pending:
        raise ValueError("incomplete line at end of capture")


@dataclass
class Link:
    session: str = "7"
    request: str = "31"
    peer: str = "R"
    role: str = "SRC"
    state: str = "pending"

    def on_line(self, line):
        fields = line.split(",")
        if fields[1:3] != [self.session, self.request]:
            return
        if fields[0] == "+ACK" and fields[3:] == ["OK"]:
            if self.state == "pending":
                self.state = "accepted"
        elif fields[0] == "+LINK" and fields[3:] == [self.peer, self.role, "UP"]:
            self.state = "up"


@dataclass
class Slot:
    """只接收同一会话中按顺序确认过的连接表快照。"""
    connected: str = "F"
    desired: str = "F"
    pending: tuple = ()

    def reconcile(self):
        if self.pending or self.connected == self.desired:
            return None
        if self.connected:
            self.pending = ("disconnect", self.connected)
        else:
            self.pending = ("connect", self.desired)
        return self.pending

    def observe(self, actual):
        self.connected = actual
        if self.pending:
            action, peer = self.pending
            if (action == "disconnect" and peer != actual) or (
                    action == "connect" and peer == actual):
                self.pending = ()
        return self.reconcile()


def release(current, token):
    return None if current == token else current


ACK = "+ACK,7,31,OK"
UP = "+LINK,7,31,R,SRC,UP"


class Replay(unittest.TestCase):
    def test_each_split(self):
        wire = (ACK + "\r\n" + UP + "\r\n").encode("ascii")
        for i in range(len(wire) + 1):
            self.assertEqual(list(lines([wire[:i], wire[i:]])), [ACK, UP])

    def test_truncated(self):
        with self.assertRaises(ValueError):
            list(lines([b"+ACK,7,31,OK\r"]))

    def test_ack_is_not_connected(self):
        link = Link()
        link.on_line(ACK)
        self.assertEqual(link.state, "accepted")
        link.on_line(UP)
        self.assertEqual(link.state, "up")

    def test_late_ack(self):
        link = Link()
        link.on_line(UP)
        link.on_line(ACK)
        self.assertEqual(link.state, "up")

    def test_wrong_identity(self):
        for field, wrong in enumerate(["+OTHER", "6", "30", "F", "SNK", "DOWN"]):
            link = Link()
            parts = UP.split(",")
            parts[field] = wrong
            link.on_line(",".join(parts))
            self.assertEqual(link.state, "pending")

    def test_quick_reselection(self):
        slot = Slot(desired="R")
        self.assertEqual(slot.reconcile(), ("disconnect", "F"))
        slot.desired = "F"
        self.assertIsNone(slot.reconcile())
        self.assertEqual(slot.observe(""), ("connect", "F"))
        self.assertIsNone(slot.observe("F"))
        self.assertFalse(slot.pending)

    def test_normal_switch(self):
        slot = Slot(desired="R")
        slot.reconcile()
        self.assertIsNone(slot.observe("F"))
        self.assertEqual(slot.observe(""), ("connect", "R"))
        self.assertIsNone(slot.observe("R"))
        self.assertFalse(slot.pending)

    def test_stale_release(self):
        current = ("T", "E7", 42)
        self.assertEqual(release(current, ("P", "call", 41)), current)
        self.assertIsNone(release(current, current))


if __name__ == "__main__":
    unittest.main()
