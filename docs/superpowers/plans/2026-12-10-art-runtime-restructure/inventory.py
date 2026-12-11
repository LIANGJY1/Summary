import sys, io, csv, os
sys.path.insert(0, os.path.dirname(__file__))
from kbparse import parse_questions, body_hash, TAG

KB = '/home/liang/Project/MyProject/Summary/knowledge-base'
ART = KB + '/01-android/01-系统架构/05-ART运行时.md'
JNI = KB + '/01-android/01-系统架构/06-JNI与Native.md'

expect = {
 1:'Android 中的 ART 如何理解',2:'故障隔离是什么',3:'托管运行时是什么',4:'Android 为什么选择托管运行时',
 5:'Android 构建产物有什么',6:'D8 是什么',7:'dex2oat 是什么',8:'boot.art 是什么',
 9:'Android 为什么用 .dex 替代 .class',10:'常量池怎么理解',11:'字面量与符号引用是什么',12:'栈式与虚拟寄存器指令集是什么',
 13:'Dalvik 与 JVM 有什么区别',14:'类加载的 define、verify、initialize',15:'ART 怎么加速跨 ClassLoader',16:'Android 的系统 ClassLoader',
 17:'双亲委派模型怎样工作',18:'DEX 文件里如何定位一个类',19:'应用侧可用哪几种编译过滤器',20:'pm.dexopt.* 各场景',
 21:'AOT 编译产物何时失效',22:'ART 的反优化',23:'云端下发 profile',24:'Android 17 ART 的分代',
 25:'Profile、DM、SDM、SDC',26:'安装一个带 SDM',27:'运行时怎么使用 SDM',28:'SDM 能省掉',
 29:'常用的 dalvik.vm.*',30:'怎么在设备上验证/触发 AOT',31:'oatdump 和 dexlist',32:'ART 的崩溃在 tombstone',
 33:'发现旧 oat 或 vdex',34:'车机 Launcher 目录中的 oat'}

# action map: old_q -> (action, new_path, new_q)
M = {}
for old, new in [(3,1),(4,2),(1,3),(2,4),(13,5),(29,6)]: M[old] = ('move','18-ART虚拟机/01-运行时概念与形态.md',new)
for old, new in [(5,1),(6,2),(7,3),(8,4),(9,5),(10,6),(11,7),(12,8)]: M[old] = ('move','18-ART虚拟机/02-编译管线与DEX格式.md',new)
for old, new in [(16,1),(17,2),(14,3),(18,4),(15,5)]: M[old] = ('move','18-ART虚拟机/03-类加载与链接.md',new)
for old, new in [(19,1),(20,2),(23,3),(21,4),(22,5),(25,6),(26,7),(27,8),(28,9),(33,10),(34,11)]: M[old] = ('move','18-ART虚拟机/04-dexopt与编译策略.md',new)
M[24] = ('merge','12-内存与存储/01-内存管理.md','Q7/Q11')
M[30] = ('move','17-诊断与监控/08-交付与功耗测量.md','after-Q2')
M[31] = ('move','17-诊断与监控/09-ADB与常规调试.md','after-Q3')
M[32] = ('split','17-诊断与监控/05-原生内存与符号化.md + 02-Perfetto分析实战.md','tombstone/track')

rows = []
text = io.open(ART, encoding='utf-8').read()
pre, blocks = parse_questions(text)
assert len(blocks) == 34, 'ART live count %d != 34' % len(blocks)
for n, title, block in blocks:
    assert expect[n] in title, 'title drift Q%d: %s' % (n, title)
    tag = TAG.match(title.split(':',1)[1].strip())
    a, np, nq = M[n]
    rows.append(['05-ART运行时.md', n, tag.group(1) if tag else '?', body_hash(block), a, np, nq, expect[n]])
jtext = io.open(JNI, encoding='utf-8').read()
jpre, jblocks = parse_questions(jtext)
assert len(jblocks) == 10, 'JNI live count %d != 10' % len(jblocks)
for n, title, block in jblocks:
    tag = TAG.match(title.split(':',1)[1].strip())
    rows.append(['06-JNI与Native.md', n, tag.group(1) if tag else '?', body_hash(block), 'move', '18-ART虚拟机/05-JNI与Native边界.md', n, title.split(']',1)[-1].strip()[:40]])

out = os.path.join(os.path.dirname(__file__), 'question-ledger.tsv')
with io.open(out, 'w', encoding='utf-8', newline='') as f:
    w = csv.writer(f, delimiter='\t')
    w.writerow(['old_path','old_q','tag','body_sha256','action','new_path','new_q','title'])
    w.writerows(rows)
print('ledger rows:', len(rows), '-> ', out)
print('ART preamble len:', len(pre), 'JNI preamble len:', len(jpre))
