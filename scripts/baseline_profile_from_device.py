#!/usr/bin/env python3
"""把真机 `pm dump-profiles` 的文本转成 baseline-prof.txt。

## 为什么需要这个脚本

官方路径 `./gradlew :app:generateBaselineProfile`（androidx.baselineprofile +
macrobenchmark）要求**未 debuggable 的包 + 设备 API 33+ 或 root**：它靠
`pm dump-profiles --dump-classes-and-methods` 从设备里取 ART profile，这个参数
和 `/data/misc/profiles/cur/0/<pkg>/primary.prof` 的可读权限都是 API 33 才放开的。

本机真机 vivo V2057A 是 API 29、未 root，于是绕开录制工具、直接用设备自己的能力：

    adb shell pm dump-profiles com.lecturepal.app          # API 29 也支持，无 -- 参数
    #   → /data/misc/profman/com.lecturepal.app-primary.prof.txt（root:root 0644，shell 可读）
    adb shell cat /data/misc/profman/com.lecturepal.app-primary.prof.txt > raw.txt

那个文件的格式是 `[返回类型] [类.方法(参数类型, ...)]`，与构建期要的
`HSPL[类描述符]->[方法名]([参数描述符])[返回描述符]` 一一对应，本脚本做转换。
产物对**所有 API 版本**通用：baseline profile 只是一份「哪些方法该 AOT 编译」的
名单，API 29 上由 androidx.profileinstaller 在启动时安装。

设备 dump 按 dex 分块，每块四段，本脚本只取前三段 + 类清单：

| 段 | 含义 | 是否收 |
|---|---|---|
| `startup methods:` | 应用启动窗口内执行过的方法 | ✅ 正是 baseline profile 要的 |
| `hot methods:` | 反复执行过的方法 | ✅ |
| `classes:` | 启动窗口内加载过的类（整类标记，ART 会预校验并编译其全部方法） | ✅ |
| `post startup methods:` | 只在启动之后执行的方法 | ❌ 与冷启动无关，白占 dexopt 预算 |

## 用法

    python scripts/baseline_profile_from_device.py raw.txt out/baseline-prof.txt

## 注意

- 设备 dump 是**累计** profile（装过之后跑过的所有代码），不是「冷启动」范围。
  API 29 没有重置 profile 的手段（`pm compile --reset` 不存在），所以只能接受
  这份超集：多出来的是真机真实跑过的代码，不算错，只是 dexopt 预算用得更多。
- dump 里的 `[{...}]` 是 inline cache 的 dex 寄存器信息，绑死当时那个 APK 的
  dex 布局，换构建就失效，必须丢掉（不丢会让构建期 profgen 解析失败）。
- 类名前面偶尔带 `-`（`okio.-SegmentedByteString`）：ART 文本格式里那是「非公开
  成员」的标记，不是名字的一部分，要剥掉。
- 名字在构建期由 R8 按 mapping 重写，因此 debug 包上录的 profile 也能对上
  混淆后的 release 产物；对不上的条目会被 R8 静默丢弃。
"""

import re
import sys
from collections import Counter

PRIMITIVES = {
    "void": "V", "boolean": "Z", "byte": "B", "char": "C",
    "short": "S", "int": "I", "long": "J", "float": "F", "double": "D",
}

# 取「返回类型 包.类.方法(参数类型, ...)」这一段；方法名可能带 Kotlin 值类的混淆后缀
# （如 trySend-JP2dKIU），类名也可能带 ART 的 `-` 非公开标记
ENTRY = re.compile(r"^(.+?)\s+([\w$.\-]+)\.([\w$<>\-]+)\((.*)\)$")
CLASS = re.compile(r"^[\w$.\-]+$")

# 生成的 baseline-prof.txt 统一写 HSP：与官方录制工具产出的前缀一致
FLAGS = "HSP"
WANTED = {"startup methods", "hot methods", "classes"}


def descriptor(java_type):
    """java.lang.String[] -> [Ljava/lang/String;，int -> I。"""
    t = java_type.strip()
    dims = 0
    while t.endswith("[]"):
        t = t[:-2]
        dims += 1
    base = PRIMITIVES.get(t) or "L" + t.replace(".", "/") + ";"
    return "[" * dims + base


def strip_marker(name):
    """剥掉 ART 文本格式里的 `-`（非公开成员标记），只认每段开头的那个。"""
    return ".".join(part[1:] if part.startswith("-") else part for part in name.split("."))


def convert(raw_text):
    lines = raw_text.splitlines()
    # 文件分两段：`=== Dex files ===`（各 dex 的 checksum）与 `=== profile ===`（方法表）
    try:
        body = lines[lines.index("=== profile ===") + 1:]
    except ValueError:
        body = lines  # 已经是纯方法表（或别人手工整理过的）就直接用

    methods, classes, skipped = set(), set(), []
    section = "hot methods"  # 纯方法表没有分段头时按 hot 处理
    for line in body:
        if not line.startswith("\t\t"):
            # 分段头（`\thot methods:` 等）或 `ProfileInfo:` / `<dex> [index=..]`
            stripped = line.strip()
            if stripped.endswith(":") and line.startswith("\t"):
                section = stripped[:-1]
            continue
        if section not in WANTED:
            continue

        text = line.strip().rstrip(",").strip()
        if section == "classes":
            # ⚠️ 类级规则不能带 H/S/P 前缀（AGP 报 "Class rules don't support flags"），
            # 方法级才带
            if CLASS.match(text):
                classes.add(f"L{strip_marker(text).replace('.', '/')};")
            else:
                skipped.append(text)
            continue

        # 去掉行尾的 `[]` / `[{...}]`：inline cache 绑死录制时的 dex 布局。
        # 🔴 必须锚在 `)[` 上而不是 `rfind(")")` —— 花括号里自己也有括号
        # （`getOrDefault(int, int)[{0:(2,3480)}]`），从最后一个 `)` 往回切会把
        # 半个签名切出来，构建期报 `Illegal token '('`。
        text = re.sub(r"\)\s*\[.*$", ")", text)
        match = ENTRY.match(text)
        if not match:
            skipped.append(text)
            continue
        ret, cls, method, args = match.groups()
        arg_desc = "".join(descriptor(a) for a in args.split(",") if a.strip())
        owner = strip_marker(cls).replace(".", "/")
        methods.add(f"{FLAGS}L{owner};->{method}({arg_desc}){descriptor(ret)}")
    return methods | classes, skipped


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        return 1
    raw = open(sys.argv[1], encoding="utf-8", errors="replace").read()
    methods, skipped = convert(raw)

    out = sorted(methods)
    with open(sys.argv[2], "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(out) + "\n")

    owners = Counter(
        # 方法行 `HSPL<owner>;->…`、类行 `L<owner>;`
        (m.split("->")[0][len(FLAGS) + 1:] if "->" in m else m[1:]).rstrip(";")
        for m in out
    )
    packages = Counter("/".join(o.split("/")[:3]) for o in owners.elements())
    print(f"条目: {len(out)}  跳过: {len(skipped)}")
    for pkg, count in packages.most_common(12):
        print(f"  {count:7d}  {pkg}")
    for text in skipped[:5]:
        print(f"  跳过样例: {text[:120]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
