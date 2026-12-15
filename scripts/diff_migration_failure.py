import re
import sys

path = sys.argv[1]
with open(path, encoding='utf-8') as f:
    content = f.read()

for m in re.finditer(r'<testcase name="([^"]+)"[^>]*?(/>|>(.*?)</testcase>)', content, re.S):
    name = m.group(1)
    body = m.group(3) or ''
    if '<failure' not in body:
        print('PASS:', name)
        continue
    fm = re.search(r'<failure>(.*?)</failure>', body, re.S)
    text = fm.group(1)
    print('FAIL:', name, '|', text.strip().split('\n')[0])
    exp, _, fnd = text.partition('Found:')

    def cols(t):
        d = {}
        for cm in re.finditer(
            r"Column \{\s*name = '(\w+)',\s*type = '(\w+)',\s*affinity = '\d+',"
            r"\s*notNull = '(\w+)',\s*primaryKeyPosition = '\d+',\s*defaultValue = '([^']*)'",
            t
        ):
            d[cm.group(1)] = (cm.group(2), cm.group(3), cm.group(4))
        return d

    e, f = cols(exp), cols(fnd)
    for k in sorted(set(e) | set(f)):
        if e.get(k) != f.get(k):
            print('   DIFF', k, ': expected', e.get(k), 'found', f.get(k))
