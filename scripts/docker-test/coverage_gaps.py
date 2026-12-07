"""
Reads the JaCoCo XML report of run.sh (COVERAGE=1) and writes every line and branch no test reached,
per source file, most missed first. Lines: "12-15" = not run at all, "20b" = run, but a branch of it
never taken (an if/when/?:/?. side no test took). Prints the totals.

    python3 coverage_gaps.py report.xml uncovered.txt
"""
import sys
import xml.etree.ElementTree as ET

report, out_path = sys.argv[1], sys.argv[2]
root = ET.parse(report).getroot()


def counters(node):
    return {c.get('type'): (int(c.get('missed')), int(c.get('covered'))) for c in node.findall('counter')}


def ranges(numbers):
    out, start, prev = [], None, None
    for n in numbers:
        if start is None:
            start = prev = n
        elif n == prev + 1:
            prev = n
        else:
            out.append(f'{start}-{prev}' if prev > start else f'{start}')
            start = prev = n
    if start is not None:
        out.append(f'{start}-{prev}' if prev > start else f'{start}')
    return out


files = []
for package in root.findall('package'):
    for source in package.findall('sourcefile'):
        missed_lines, partial = [], []
        for line in source.findall('line'):
            nr, mi, ci, mb = int(line.get('nr')), int(line.get('mi')), int(line.get('ci')), int(line.get('mb'))
            if mi and not ci:
                missed_lines.append(nr)
            elif mb:
                partial.append(nr)
        c = counters(source)
        if missed_lines or partial:
            files.append((len(missed_lines), len(partial), f"{package.get('name')}/{source.get('name')}", missed_lines, partial, c))

total = counters(root)
lines = []
for kind in ('LINE', 'BRANCH', 'METHOD', 'CLASS'):
    missed, covered = total.get(kind, (0, 0))
    lines.append(f'{kind:<7} {covered}/{missed + covered} covered ({100 * covered / max(1, missed + covered):.1f} %)')
lines.append('')
for n_missed, n_partial, path, missed_lines, partial, c in sorted(files, key=lambda f: (-f[0], -f[1], f[2])):
    lm, lc = c.get('LINE', (0, 0))
    lines.append(f'{path}: {n_missed} lines not run, {n_partial} with a branch never taken (lines {lc}/{lm + lc})')
    if missed_lines:
        lines.append('  not run: ' + ', '.join(ranges(missed_lines)))
    if partial:
        lines.append('  branch:  ' + ', '.join(f'{n}b' for n in partial))
open(out_path, 'w').write('\n'.join(lines) + '\n')
print('\n'.join(lines[:4]))
print(f'{len(files)} files with gaps, list in {out_path}')
