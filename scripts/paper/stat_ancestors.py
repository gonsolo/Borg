"""stat_ancestors.py <base Borg.stat> <changed.txt>: the changed files plus every module above them,
so that each changed module stays reachable from Borg when the others are black boxes."""
import re
import sys

parents, name, subs = {}, None, False
for line in open(sys.argv[1]):
    m = re.match(r"=== (.+) ===", line)
    if m:
        name, subs = m.group(1), False
        continue
    if re.match(r"\s+\d+\s+-\s+submodules", line):
        subs = True
        continue
    m = re.match(r"\s+(\d+)\s+-\s+(\S+)$", line)
    if subs and m and name != "design hierarchy":
        parents.setdefault(m.group(2), set()).add(name)
    elif not line.strip():
        subs = False
todo = [l.strip()[:-3] for l in open(sys.argv[2]) if l.strip()]
seen = set(todo)
while todo:
    for p in parents.get(todo.pop(), ()):
        if p not in seen:
            seen.add(p)
            todo.append(p)
for s in sorted(seen):
    print(s + ".sv")
