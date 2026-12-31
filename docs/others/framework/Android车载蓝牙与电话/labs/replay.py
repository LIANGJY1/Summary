"""仅处理内置合成事件，演示状态归并，不连接设备或网络。"""
from dataclasses import dataclass, field
import unittest


@dataclass
class Calls:
    # 每个实例属于一台设备的一次 SLC。假设查询已经串行并有可靠的结束边界。
    current: dict = field(default_factory=dict)
    pending: dict | None = None
    valid: bool = False

    def begin(self):
        if self.pending is not None:
            raise RuntimeError("上一轮查询未结束")
        self.pending = {}

    def row(self, index, state):
        if self.pending is None:
            raise RuntimeError("没有进行中的查询")
        if index < 1 or state not in range(7) or index in self.pending:
            self.pending = None
            self.valid = False
            raise ValueError("本轮数据有歧义，须在协议边界重新同步")
        self.pending[index] = state

    def finish(self, result):
        if self.pending is None:
            raise RuntimeError("没有进行中的查询")
        snapshot, self.pending = self.pending, None
        self.valid = result == "OK"
        if not self.valid:
            return None
        old, self.current = self.current, snapshot
        return {
            "added": sorted(snapshot.keys() - old.keys()),
            "removed": sorted(old.keys() - snapshot.keys()),
            "changed": sorted(i for i in old.keys() & snapshot.keys()
                              if old[i] != snapshot[i]),
        }


def query(calls, rows, result="OK"):
    calls.begin()
    for index, state in rows:
        calls.row(index, state)
    return calls.finish(result)


@dataclass
class Route:
    # 只读入权威端已经确认的归属，不执行抢占策略。
    owner: str | None = None
    revision: int = -1

    def confirmed(self, owner, revision):
        if revision <= self.revision:
            return False
        self.owner, self.revision = owner, revision
        return True

    def release_if_current(self, owner, revision):
        if not owner or (owner, revision) != (self.owner, self.revision):
            return False
        self.owner = None
        return True


def advertising(raw):
    """拆分单个广告数据区，不含链路头。"""
    fields = []
    i = 0
    while i < len(raw):
        size = raw[i]
        if not size:
            break
        end = i + 1 + size
        if end > len(raw):
            raise ValueError("广播项被截断")
        fields.append((raw[i + 1], raw[i + 2:end]))
        i = end
    return fields


class Replay(unittest.TestCase):
    def test_three_rounds(self):
        a = Calls()
        self.assertEqual(query(a, [(1, 4)])["added"], [1])
        self.assertEqual(query(a, [(1, 0), (2, 5)]),
                         {"added": [2], "removed": [], "changed": [1]})
        self.assertEqual(query(a, [(2, 0), (1, 1)])["changed"], [1, 2])

    def test_failure_then_empty(self):
        a = Calls({1: 4})
        self.assertIsNone(query(a, [], "ERROR"))
        self.assertFalse(a.valid)
        self.assertEqual(a.current, {1: 4})
        self.assertEqual(query(a, [])["removed"], [1])
        self.assertTrue(a.valid)

    def test_partial(self):
        a = Calls({1: 1, 2: 0})
        a.begin()
        a.row(2, 1)
        self.assertEqual(a.current, {1: 1, 2: 0})
        self.assertIsNone(a.finish("ERROR"))
        self.assertEqual(a.current, {1: 1, 2: 0})

    def test_two_devices(self):
        a, b = Calls(), Calls()
        query(a, [(1, 0)])
        query(b, [(1, 4)])
        query(b, [])
        self.assertEqual(a.current, {1: 0})

    def test_overlap(self):
        a = Calls()
        a.begin()
        with self.assertRaises(RuntimeError):
            a.begin()

    def test_duplicate(self):
        a = Calls({1: 0})
        with self.assertRaises(ValueError):
            query(a, [(1, 0), (1, 1)])
        self.assertEqual(a.current, {1: 0})

    def test_stale_release(self):
        r = Route()
        r.confirmed("A1", 1)
        r.confirmed("E7", 2)
        self.assertFalse(r.release_if_current("A1", 1))
        self.assertFalse(r.confirmed("A1", 1))
        self.assertEqual(r.owner, "E7")
        self.assertTrue(r.release_if_current("E7", 2))
        self.assertFalse(r.confirmed("E7", 2))

    def test_reused_owner(self):
        r = Route("A1", 3)
        self.assertFalse(r.release_if_current("A1", 1))
        self.assertEqual(r.owner, "A1")

    def test_advertising(self):
        raw = bytes.fromhex("02 01 06 03 03 0F 18 05 09 43 41 52 31")
        fields = advertising(raw)
        self.assertEqual(int.from_bytes(fields[1][1], "little"), 0x180F)
        self.assertEqual(fields[2], (9, b"CAR1"))
        with self.assertRaises(ValueError):
            advertising(raw[:-1])


def contact_batches(operation_counts, limit=250):
    """模拟 PhonebookPullRequest 的非空提交批次，输入为每张卡生成的操作数。"""
    batches, dropped, pending = [], [], 0
    for index, count in enumerate(operation_counts):
        if count < 0:
            raise ValueError("负操作数")
        if pending + count >= limit:
            if pending:
                batches.append(pending)
            pending = 0
        if count >= limit:
            dropped.append(index)
        else:
            pending += count
    if pending:
        batches.append(pending)
    return batches, dropped


def data_results(sent, receipts):
    """已发送对象和回执均按会话及对象引用关联。只模拟每个对象一种最终结果。"""
    result = {key: None for key in sent}
    for key, ok in receipts:
        if key not in result:
            continue
        if result[key] is not None and result[key] != ok:
            raise ValueError("同一对象的确认冲突，需要核查事件来源")
        result[key] = ok
    return result


class Boundaries(unittest.TestCase):
    def test_batch_boundary(self):
        self.assertEqual(contact_batches([247, 5]), ([247, 5], []))
        self.assertEqual(contact_batches([249, 1, 2]), ([249, 3], []))

    def test_oversized_contact(self):
        self.assertEqual(contact_batches([1, 250, 2]), ([1, 2], [1]))

    def test_receipt_order(self):
        old, new = ("E7", "D1"), ("E7", "D2")
        sent = [old, new]
        acks = [(old, True), (new, False)]
        self.assertIsNone(data_results(sent, acks[:1])[new])
        for stream in (acks, reversed(acks)):
            self.assertEqual(data_results(sent, stream), {old: True, new: False})

    def test_receipt_scope(self):
        key = ("E7", "D1")
        self.assertIsNone(data_results([key], [(("E6", "D1"), True)])[key])
        self.assertTrue(data_results([key], [(key, True), (key, True)])[key])
        with self.assertRaises(ValueError):
            data_results([key], [(key, False), (key, True)])



if __name__ == "__main__":
    unittest.main(verbosity=2)
