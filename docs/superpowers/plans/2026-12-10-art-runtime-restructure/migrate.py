# -*- coding: utf-8 -*-
import sys, io, os, re, csv
sys.path.insert(0, os.path.dirname(__file__))
from kbparse import parse_questions, body_hash, renumber

KB = '/home/liang/Project/MyProject/Summary/knowledge-base'
A = KB + '/01-android'
NEW = A + '/18-ART虚拟机'
PLANS = os.path.dirname(__file__)

def rd(p): return io.open(p, encoding='utf-8').read()
def wr(p, t): io.open(p, 'w', encoding='utf-8').write(t)

# ---- 1. parse sources, verify against ledger ----
art = rd(A + '/01-系统架构/05-ART运行时.md')
jni = rd(A + '/01-系统架构/06-JNI与Native.md')
apre, ablocks = parse_questions(art)
jpre, jblocks = parse_questions(jni)
assert len(ablocks) == 34 and len(jblocks) == 10
ledger = {}
for row in csv.DictReader(io.open(PLANS + '/question-ledger.tsv', encoding='utf-8'), delimiter='\t'):
    if row['old_path'] == '05-ART运行时.md':
        ledger[int(row['old_q'])] = row['body_sha256']
for n, t, b in ablocks:
    assert body_hash(b) == ledger[n], 'body drift ART Q%d' % n
AB = {n: b for n, t, b in ablocks}

# ---- 2. new booklets ----
os.makedirs(NEW, exist_ok=True)
def build(name, preamble, oldqs):
    blocks = renumber([AB[q] for q in oldqs])
    wr(NEW + '/' + name, preamble + '\n\n' + '\n\n'.join(blocks) + '\n')
    return len(blocks)

p1 = '''# ART 运行时概念与形态

> 学习资料（文章模式沉淀）。主线：托管运行时概念与 Android 的选型、ART 的物理形态与进程绑定、故障隔离、Dalvik 历史基线、运行时配置属性。机制按 AAOS13 本地源码与模拟器实测核对。编译管线与 DEX 格式见 [02-编译管线与DEX格式.md](02-编译管线与DEX格式.md)；Zygote 孵化与 boot image 共享见 [../02-系统启动/04-Zygote与进程.md](../02-系统启动/04-Zygote与进程.md)；ART 堆与 GC 见 [../12-内存与存储/01-内存管理.md](../12-内存与存储/01-内存管理.md)。Q 序列即结构，供 atlas 同源直读。'''
p2 = '''# 编译管线与 DEX 格式

> 学习资料（文章模式沉淀）。主线：两段编译管线（构建期 D8/R8 → 设备端 dex2oat）、五类产物、boot image、.dex 格式设计（常量池去重、寄存器指令集）。产物与指令集按本机 javac/javap/d8/dexdump 实测核对。设备端编译调度与产物策略见 [04-dexopt与编译策略.md](04-dexopt与编译策略.md)；包体与 MultiDex 工程边界见 [../16-性能优化/09-应用包体与交付.md](../16-性能优化/09-应用包体与交付.md)；boot image 的孵化共享与 odrefresh 见 [../02-系统启动/04-Zygote与进程.md](../02-系统启动/04-Zygote与进程.md)。Q 序列即结构，供 atlas 同源直读。'''
p3 = '''# 类加载与链接

> 学习资料（文章模式沉淀）。主线：ClassLoader 家族与双亲委派、类加载三步与链接、DEX 类定位与 Startup Profile 布局、跨加载器原生快路径。机制按 AAOS13 libcore/art 源码核对。编译管线与 DEX 格式见 [02-编译管线与DEX格式.md](02-编译管线与DEX格式.md)；JNI 跨语言类查找见 [05-JNI与Native边界.md](05-JNI与Native边界.md)。Q 序列即结构，供 atlas 同源直读。'''
p4 = '''# dexopt 与编译策略

> 学习资料（文章模式沉淀）。主线：compiler filter 与 pm.dexopt 默认值、编译策略演进与 Cloud Profile、AOT 产物失效与反优化、Profile/DM/SDM/SDC 交付产物、车机 preopt。版本边界按 AOSP 文档与 AAOS13 源码逐题核对。编译管线与产物格式见 [02-编译管线与DEX格式.md](02-编译管线与DEX格式.md)；安装期 dexopt 调度（PM 视角）见 [../01-系统架构/05-应用包管理.md](../01-系统架构/05-应用包管理.md)；编译状态验证操作见 [../17-诊断与监控/08-交付与功耗测量.md](../17-诊断与监控/08-交付与功耗测量.md)。Q 序列即结构，供 atlas 同源直读。'''

n1 = build('01-运行时概念与形态.md', p1, [3, 4, 1, 2, 13, 29])
n2 = build('02-编译管线与DEX格式.md', p2, [5, 6, 7, 8, 9, 10, 11, 12])
n3 = build('03-类加载与链接.md', p3, [16, 17, 14, 18, 15])
n4 = build('04-dexopt与编译策略.md', p4, [19, 20, 23, 21, 22, 25, 26, 27, 28, 33, 34])
wr(NEW + '/05-JNI与Native边界.md', jni)  # whole file verbatim, numbers unchanged
print('new booklets:', n1, n2, n3, n4, len(jblocks))

readme = '''# ART 虚拟机

> Android 运行时（ART）子系统机制：运行时概念与形态、编译管线与 DEX 格式、类加载与链接、dexopt 与编译策略、JNI 与 Native 边界。机制按 AAOS13 本地源码与模拟器实测核对，版本敏感结论逐题标注。

## 边界（视角分工）

- ART 堆、GC 调度与内存压力 → [12-内存与存储](../12-内存与存储/README.md)
- Zygote/fork 孵化、boot image 共享与 odrefresh → [02-系统启动/04-Zygote与进程](../02-系统启动/04-Zygote与进程.md)
- 性能归因与调优（GC 行为、启动治理、JVMTI）→ [16-性能优化](../16-性能优化/README.md)
- 观测工具操作（编译状态验证、oatdump、Perfetto 与符号化）→ [17-诊断与监控](../17-诊断与监控/README.md)
- JVM 规范与 HotSpot → [04-language/java/09-JVM运行时](../../04-language/java/09-JVM运行时.md)
- 安装期 dexopt 调度（PM 视角）→ [01-系统架构/05-应用包管理](../01-系统架构/05-应用包管理.md)

## 目录

1. [运行时概念与形态](01-运行时概念与形态.md)（6 题）
2. [编译管线与 DEX 格式](02-编译管线与DEX格式.md)（8 题）
3. [类加载与链接](03-类加载与链接.md)（5 题）
4. [dexopt 与编译策略](04-dexopt与编译策略.md)（11 题）
5. [JNI 与 Native 边界](05-JNI与Native边界.md)（10 题）

共 5 册、40 题。执行引擎、JMM 与锁等主题待出题后立新册，不预建空册。
'''
wr(NEW + '/README.md', readme)

# ---- 3. Q24 merge into 12/01 Q11 ----
p = A + '/12-内存与存储/01-内存管理.md'
t = rd(p)
merge_para = '''启用与收益还有进一步边界：分代 CMC 需运行时选项 `generational_gc` 启用且 `ShouldUseGenerationalGC()` 判定设备可用；相关 device-config 属性默认值在对应实现为 true，查询为空只表示未显式设置，不能据此判断功能关闭。该改进可经 Google Play 系统更新提供给 Android 12 及以上设备，不能仅凭系统版本低于 Android 17 断定功能不存在。收益并非所有应用相同：对象存活率高、跨代引用多或堆压力大时效果会变化，不能承诺所有应用都降低暂停时间。验证时观察目标进程 GC 事件，对比 young/full collection 次数、暂停分布、GC CPU 时间与峰值 RSS，不要只检查属性或总 GC 次数。'''
assert '**Q12:' in t and 'ShouldUseGenerationalGC' not in t
t = t.replace('\n**Q12:', '\n' + merge_para + '\n\n**Q12:', 1)
wr(p, t)
print('Q24 merged into 12/01 Q11')

# ---- 4/5. Q30 -> 17/08 after Q2 ; Q31 -> 17/09 after Q3 ----
def insert_after(path, after_q, block):
    t = rd(path)
    pre, blocks = parse_questions(t)
    nums = [n for n, _, _ in blocks]
    assert after_q in nums
    nxt = after_q + 1
    anchor = '**Q%d:' % nxt
    assert t.count(anchor) == 1, (path, anchor)
    t = t.replace(anchor, block.rstrip('\n') + '\n\n' + anchor, 1)
    cnt = [0]
    def repl(m):
        cnt[0] += 1
        return '**Q%d: ' % cnt[0]
    t = re.sub(r'^\*\*Q\d+: ', repl, t, flags=re.M)
    wr(path, t)
    return cnt[0]

c8 = insert_after(A + '/17-诊断与监控/08-交付与功耗测量.md', 2, AB[30])
c9 = insert_after(A + '/17-诊断与监控/09-ADB与常规调试.md', 3, AB[31])
print('17/08 now', c8, 'questions; 17/09 now', c9)

# ---- 6. Q32 split ----
assert 'Abort message' in AB[32] and 'HeapTaskDaemon' in AB[32]
tomb = '''**Q9: [learning] ART 的崩溃在 tombstone 里长什么样？**

ART 的主动 fatal 检查可能经 Runtime::Abort 留下 `Abort message: 'Check failed: …'`。其他原生故障也可能直接产生信号，例如 `SIGSEGV in art::…`，不能一概归为主动 abort。排查时区分 CheckJNI 误用、boot 镜像或 oat 不匹配，以及编译器/JIT 等原生崩溃，再结合实际栈确认。'''
track = '''**Q18: [learning] Perfetto 里 ART 的 GC/JIT 线程轨道怎么读？**

ART 的后台维护线程在 Perfetto 里各有专属轨道，slice 语义不同：HeapTaskDaemon 的每个 slice 是一次 GC 任务，Jit thread pool 的长 slice 才是在编译热点方法。

1. **HeapTaskDaemon**：线程上每个 slice 是一次 GC 任务，slice 密集 = 频繁 GC/内存抖动。
2. **Jit thread pool**：空闲时长期睡在任务队列是正常态，长 slice 才是在编译热点方法。
3. **因果纪律**：判“GC 导致掉帧”要看 GC slice 与主线程 SuspendAll/慢帧是否重叠。时间相近本身不能证明因果。'''
c5 = insert_after(A + '/17-诊断与监控/05-原生内存与符号化.md', 8, tomb)
c2 = insert_after(A + '/17-诊断与监控/02-Perfetto分析实战.md', 17, track)
print('17/05 now', c5, '; 17/02 now', c2)

# ---- 7. delete old, rename 07-10 ----
os.remove(A + '/01-系统架构/05-ART运行时.md')
os.remove(A + '/01-系统架构/06-JNI与Native.md')
REN = [('07-应用包管理.md', '05-应用包管理.md'), ('08-应用沙箱.md', '06-应用沙箱.md'),
       ('09-权限系统.md', '07-权限系统.md'), ('10-SELinux.md', '08-SELinux.md')]
for old, new in REN:
    os.rename(A + '/01-系统架构/' + old, A + '/01-系统架构/' + new)
print('renamed 4 booklets')

# ---- 8. link rewrite across knowledge-base + docs ----
MAP = {
    A + '/01-系统架构/05-ART运行时.md': NEW + '/01-运行时概念与形态.md',
    A + '/01-系统架构/06-JNI与Native.md': NEW + '/05-JNI与Native边界.md',
}
for old, new in REN:
    MAP[A + '/01-系统架构/' + old] = A + '/01-系统架构/' + new
LINK = re.compile(r'\[([^\]]*)\]\(([^)\s]+)\)')
fixed = []
for root_dir in [KB, '/home/liang/Project/MyProject/Summary/docs']:
    for dirpath, _, files in os.walk(root_dir):
        for f in files:
            if not f.endswith('.md'): continue
            fp = os.path.join(dirpath, f)
            t = rd(fp)
            changed = False
            def fix(m):
                global changed
                text, target = m.group(1), m.group(2)
                if target.startswith(('http', '#')): return m.group(0)
                path_part = target.split('#')[0]
                if not path_part.endswith('.md'): return m.group(0)
                abs_target = os.path.normpath(os.path.join(dirpath, path_part))
                if abs_target in MAP:
                    new_rel = os.path.relpath(MAP[abs_target], dirpath)
                    anchor = target[len(path_part):]
                    changed = True
                    return '[%s](%s%s)' % (text, new_rel, anchor)
                return m.group(0)
            nt = LINK.sub(fix, t)
            if changed:
                wr(fp, nt)
                fixed.append(fp)
print('link-fixed files:', len(fixed))
for fp in fixed: print('  ', fp.replace('/home/liang/Project/MyProject/Summary/', ''))
