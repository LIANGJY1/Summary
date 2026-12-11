# -*- coding: utf-8 -*-
import io, os, re
KB = '/home/liang/Project/MyProject/Summary/knowledge-base'
A = KB + '/01-android'
def rd(p): return io.open(p, encoding='utf-8').read()
def wr(p, t): io.open(p, 'w', encoding='utf-8').write(t)
def count(p): return len(re.findall(r'^\*\*Q\d+:', rd(p), flags=re.M))

# ---- 01-系统架构 README ----
d = A + '/01-系统架构'
books = [('01-分层与演进.md', '平台分层与演进'), ('02-Binder.md', 'Binder'), ('03-SystemServer.md', 'SystemServer'),
         ('04-HAL.md', 'HAL'), ('05-应用包管理.md', '应用包管理：安装、校验与归档'), ('06-应用沙箱.md', '应用沙箱'),
         ('07-权限系统.md', 'Android 权限系统'), ('08-SELinux.md', 'Android SELinux')]
counts = [(f, count(d + '/' + f)) for f, _ in books]
total = sum(c for _, c in counts)
lines = ['# 系统架构', '',
 '> 围绕 Android 与 AAOS 平台核心骨架组织为 8 册正交专题：分层与演进（含 AAOS 扩展）、通信与服务宿主（Binder / SystemServer / HAL）、交付底座（应用包管理）、安全与隔离体系（应用沙箱 / 权限系统 / SELinux）。ART 运行时与 JNI 机制见 [18-ART虚拟机](../18-ART虚拟机/README.md)；AAOS 车机专题深挖见 [AAOS 集成](../15-AAOS集成/README.md)。', '',
 '## 目录', '']
for i, ((f, label), (_, c)) in enumerate(zip(books, counts), 1):
    lines.append('%d. [%s](%s)（%d 题）' % (i, label, f, c))
lines += ['', '共 8 册、%d 题。' % total, '']
wr(d + '/README.md', '\n'.join(lines))
print('01-系统架构 README:', total)

# ---- cross-link intros ----
p = A + '/02-系统启动/04-Zygote与进程.md'
t = rd(p)
old = '> Zygote 创建、预加载、进程派生、USAP 与特殊进程。 各题的平台版本与证据范围以题内说明为准。'
assert t.count(old) == 1
t = t.replace(old, old[:-1] + ' boot image 产物格式与编译管线见 [../18-ART虚拟机/02-编译管线与DEX格式.md](../18-ART虚拟机/02-编译管线与DEX格式.md)。')
wr(p, t)

p = A + '/16-性能优化/11-系统启动与ART.md'
t = rd(p)
anchor = 'ART profile 产物由'
assert t.count(anchor) == 1
t = t.replace(anchor, 'ART 运行时机制总览见 [ART 虚拟机](../18-ART虚拟机/README.md)。ART profile 产物由', 1)
wr(p, t)

p = A + '/01-系统架构/05-应用包管理.md'
t = rd(p)
anchor = 'Q 序列即结构，供 atlas 同源直读。'
assert t.count(anchor) == 1
t = t.replace(anchor, 'dexopt 编译策略与产物生命周期见 [../18-ART虚拟机/04-dexopt与编译策略.md](../18-ART虚拟机/04-dexopt与编译策略.md)。' + anchor, 1)
wr(p, t)
print('cross-link intros added')

# ---- ROUTING.md ----
p = KB + '/ROUTING.md'
t = rd(p)
old = '子系统功能与机制进入 `01`–`15` 对应目录（如系统启动入 [02-系统启动/](01-android/02-系统启动/README.md)，分区镜像与 OTA 入 [03-分区与镜像/](01-android/03-分区与镜像/README.md)）'
assert t.count(old) == 1
new = '子系统功能与机制进入 `01`–`15`、`18` 对应目录（如系统启动入 [02-系统启动/](01-android/02-系统启动/README.md)，分区镜像与 OTA 入 [03-分区与镜像/](01-android/03-分区与镜像/README.md)，ART 运行时与编译入 [18-ART虚拟机/](01-android/18-ART虚拟机/README.md)）'
wr(p, t.replace(old, new))
print('ROUTING updated')

# ---- 01-android README: measure all dirs, rewrite entry lines + total ----
per = {}
for dn in sorted(os.listdir(A)):
    dp = os.path.join(A, dn)
    if not os.path.isdir(dp) or dn == 'assets': continue
    b = 0; s = 0
    for f in sorted(os.listdir(dp)):
        if f.endswith('.md') and f != 'README.md':
            b += 1; s += count(os.path.join(dp, f))
    per[dn] = (b, s)
p = A + '/README.md'
t = rd(p)
# update 系统架构 line
t = re.sub(r'1\. \[系统架构\]\(01-系统架构/README\.md\)（10 册、\d+ 题）。[^\n]*',
           '1. [系统架构](01-系统架构/README.md)（%d 册、%d 题）。平台分层与 AAOS 演进、Binder、SystemServer、HAL、包管理、沙箱、权限与 SELinux。' % per['01-系统架构'], t)
# add 18 entry after 17 line
m = re.search(r'17\. \[诊断与监控\][^\n]*\n', t)
assert m
entry18 = '18. [ART 虚拟机](18-ART虚拟机/README.md)（%d 册、%d 题）。运行时概念与形态、编译管线与 DEX 格式、类加载与链接、dexopt 与编译策略、JNI 与 Native 边界。\n' % per['18-ART虚拟机']
if '18. [ART 虚拟机]' not in t:
    t = t[:m.end()] + entry18 + t[m.end():]
t = t.replace('### 第四板块：车机集成、性能优化与诊断工具', '### 第四板块：车机集成、运行时、性能与诊断')
tb = sum(b for b, _ in per.values()); ts = sum(s for _, s in per.values())
t = re.sub(r'共 17 个专题、148 册、\d+ 题。', '共 %d 个专题、%d 册、%d 题。' % (len(per), tb, ts), t)
wr(p, t)
print('01-android total:', len(per), tb, ts)
for dn, (b, s) in per.items(): print(' ', dn, b, s)
