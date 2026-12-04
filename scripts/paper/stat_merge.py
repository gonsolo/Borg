"""stat_merge.py <base Borg.stat> <partial stat> <changed.txt>: the base run's sections for the
unchanged modules, the partial run's for the changed ones."""
import re
import sys


def sections(path):
    out, name = {}, None
    for line in open(path):
        m = re.match(r"=== (.+) ===", line)
        if m:
            name = m.group(1)
            out[name] = []
        if name and name != "design hierarchy":
            out[name].append(line)
    out.pop("design hierarchy", None)
    return out


base, part = sections(sys.argv[1]), sections(sys.argv[2])
changed = {l.strip()[:-3] for l in open(sys.argv[3]) if l.strip()}
missing = changed - part.keys()
assert not missing, f"changed modules not synthesized: {missing}"
known = set(base) | set(part)


def with_subs(lines):
    """Black-box instances appear as cell types: list them as submodules, as a full run does."""
    out, done = [], False
    for line in lines:
        m = re.match(r"\s+(\d+)\s+-\s+(\S+)$", line)
        if m and m.group(2) in known and not done:
            out.append("        0        - submodules\n")
            done = True
        out.append(line)
    return out


merged = {k: v for k, v in base.items() if k not in changed}
merged.update({k: with_subs(part[k]) for k in changed})
for k in sorted(merged):
    sys.stdout.write("".join(merged[k]))
