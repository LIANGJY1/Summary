# -*- coding: utf-8 -*-
import sys, io, os, re, csv
sys.path.insert(0, os.path.dirname(__file__))
from kbparse import parse_questions, body_hash
KB = '/home/liang/Project/MyProject/Summary/knowledge-base'
A = KB + '/01-android'
def rd(p): return io.open(p, encoding='utf-8').read()

# 1. hash balance for verbatim moves
ledger = list(csv.DictReader(io.open(os.path.dirname(__file__) + '/question-ledger.tsv', encoding='utf-8'), delimiter='\t'))
newbodies = {}
for f in os.listdir(A + '/18-ART虚拟机'):
    if f.endswith('.md') and f != 'README.md':
        _, blocks = parse_questions(rd(A + '/18-ART虚拟机/' + f))
        for n, t, b in blocks:
            newbodies[(f, n)] = body_hash(b)
ok = 0; bad = []
for row in ledger:
    if row['action'] != 'move': continue
    np = row['new_path']
    if np.startswith('18-ART虚拟机'):
        f = np.split('/', 1)[1]; nq = int(row['new_q'])
        h = newbodies.get((f, nq))
        if h == row['body_sha256']: ok += 1
        else: bad.append((row['old_path'], row['old_q'], np, nq, h))
    else:
        # moved into 17 booklets: find by hash anywhere in that file
        _, blocks = parse_questions(rd(A + '/' + np))
        if any(body_hash(b) == row['body_sha256'] for _, _, b in blocks): ok += 1
        else: bad.append((row['old_path'], row['old_q'], np, 'hash-missing'))
print('verbatim moves verified:', ok, 'bad:', bad)

# 2. stale name references anywhere in KB + docs
stale = ['05-ART运行时', '06-JNI与Native', '07-应用包管理', '08-应用沙箱', '09-权限系统', '10-SELinux']
hits = []
for root in [KB, '/home/liang/Project/MyProject/Summary/docs']:
    for dp, _, fs in os.walk(root):
        if '2026-12-10-art-runtime-restructure' in dp or 'android-kb-restructure' in dp: continue
        for f in fs:
            if not f.endswith('.md'): continue
            fp = os.path.join(dp, f)
            t = rd(fp)
            for s in stale:
                if s in t:
                    for i, line in enumerate(t.split('\n'), 1):
                        if s in line:
                            hits.append((fp.replace('/home/liang/Project/MyProject/Summary/', ''), i, s, line.strip()[:80]))
print('stale refs:', len(hits))
for h in hits[:15]: print('  ', h)

# 3. broken internal md links across KB
LINK = re.compile(r'\[([^\]]*)\]\(([^)\s]+)\)')
broken = []
for dp, _, fs in os.walk(KB):
    for f in fs:
        if not f.endswith('.md'): continue
        fp = os.path.join(dp, f)
        for m in LINK.finditer(rd(fp)):
            tgt = m.group(2)
            if tgt.startswith(('http', '#', 'mailto')): continue
            path = tgt.split('#')[0]
            if not path: continue
            if not os.path.exists(os.path.normpath(os.path.join(dp, path))):
                broken.append((fp.replace(KB + '/', ''), tgt))
print('broken links:', len(broken))
for b in broken[:15]: print('  ', b)
