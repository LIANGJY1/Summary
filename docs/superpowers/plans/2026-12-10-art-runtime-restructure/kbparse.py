"""Fence-aware Q-block parser, pattern reused from android-kb-restructure/verify.py."""
import re, hashlib

QSTART = re.compile(r'^\*\*Q(\d+):\s*(.*?)\*\*\s*$')
TAG = re.compile(r'^\[([A-Za-z][A-Za-z0-9_-]*)\]\s*')

def parse_questions(text):
    """Return (preamble, [(qnum, titleline, block_text)]). Block includes title line, ends before next Q start."""
    lines = text.split('\n')
    fenced = False
    starts = []
    for i, line in enumerate(lines):
        t = line.lstrip()
        if t.startswith('```') or t.startswith('~~~'):
            fenced = not fenced
            continue
        if fenced:
            continue
        m = QSTART.match(line)
        if m:
            starts.append((i, int(m.group(1))))
    blocks = []
    for j, (i, n) in enumerate(starts):
        end = starts[j+1][0] if j+1 < len(starts) else len(lines)
        block = '\n'.join(lines[i:end]).rstrip('\n')
        blocks.append((n, lines[i], block))
    preamble = '\n'.join(lines[:starts[0][0]]) if starts else text
    return preamble, blocks

def body_hash(block):
    body = block.split('\n', 1)[1] if '\n' in block else ''
    return hashlib.sha256(body.strip().encode('utf-8')).hexdigest()[:16]

def renumber(blocks):
    out = []
    for newq, block in enumerate(blocks, 1):
        title = block.split('\n', 1)[0]
        newtitle = re.sub(r'^\*\*Q\d+:', '**Q%d:' % newq, title)
        newblock = newtitle + block[len(title):]
        out.append(newblock)
    return out
