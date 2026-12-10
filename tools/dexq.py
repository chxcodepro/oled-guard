# 在 dexdump 文本输出里查询类的字段和方法签名
# 用法: python -I dexq.py <dexdump文本目录> <类描述符> [名称过滤...]
import os
import re
import sys


def iter_classes(path):
    cur = None
    kind = None
    item = None
    with open(path, encoding='utf-8', errors='ignore') as f:
        for line in f:
            m = re.match(r"\s+Class descriptor\s+: '(.+)'", line)
            if m:
                if cur:
                    yield cur
                cur = {'name': m.group(1), 'super': '', 'members': []}
                kind = None
                continue
            if cur is None:
                continue
            m = re.match(r"\s+Superclass\s+: '(.+)'", line)
            if m:
                cur['super'] = m.group(1)
                continue
            m = re.match(r"\s{2}(Static fields|Instance fields|Direct methods|Virtual methods)\s+-", line)
            if m:
                kind = m.group(1)
                continue
            m = re.match(r"\s+name\s+: '(.+)'", line)
            if m and kind:
                item = [kind, m.group(1), '']
                continue
            m = re.match(r"\s+type\s+: '(.+)'", line)
            if m and item is not None:
                item[2] = m.group(1)
                cur['members'].append(tuple(item))
                item = None
    if cur:
        yield cur


def main():
    # 每个查询参数形如  Lcom/foo/Bar;=name1,name2   （= 后为空表示列出全部成员）
    d = sys.argv[1]
    queries = {}
    for q in sys.argv[2:]:
        cls, _, flt = q.partition('=')
        queries[cls] = [x for x in flt.split(',') if x]
    found = set()
    for fn in sorted(os.listdir(d)):
        if not fn.endswith('.txt'):
            continue
        for c in iter_classes(os.path.join(d, fn)):
            if c['name'] not in queries:
                continue
            found.add(c['name'])
            filters = queries[c['name']]
            print('==', c['name'], 'extends', c['super'], 'in', fn)
            for kind, name, typ in c['members']:
                if not filters or any(x in name for x in filters):
                    print('  ', kind[:6], name, typ)
    for cls in queries:
        if cls not in found:
            print('!! 未找到', cls)


if __name__ == '__main__':
    main()
