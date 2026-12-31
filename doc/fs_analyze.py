#!/usr/bin/env python3
"""解析 dumpsys gfxinfo <pkg> framestats 的指定窗口块。

用法: fs_analyze.py <file> [label] [window_substring]
- 以 `\t<Name>/android.view.ViewRootImpl@` 作为块归属标记（最近的在前）。
- 取该块 `---PROFILEDATA---` 后的 `^Flags,` 表头，按列名索引 IntendedVsync / FrameCompleted。
- 输出：帧数、帧耗时分布、帧间隔分布、>8.33/16.7/33ms 计数、最大间隔位置列表。
"""
import sys, statistics

path = sys.argv[1] if len(sys.argv) > 1 else "/tmp/run.txt"
label = sys.argv[2] if len(sys.argv) > 2 else path
target = sys.argv[3] if len(sys.argv) > 3 else "NotificationShade"

lines = open(path, encoding="utf-8", errors="replace").read().splitlines()

# 找目标窗口块
blocks = []  # (window_name, start_idx)
for i, ln in enumerate(lines):
    if "/android.view.ViewRootImpl@" in ln:
        name = ln.strip().split("/android.view.ViewRootImpl@")[0]
        blocks.append((name, i))

chosen = None
for name, i in blocks:
    if target in name:
        chosen = (name, i)
        break
if chosen is None:
    print(f"[{label}] 未找到窗口块 {target}")
    sys.exit(1)
name, start = chosen
# 块的结束 = 下一个窗口名之前
end = len(lines)
for n2, i2 in blocks:
    if i2 > start:
        end = i2
        break
seg = lines[start:end]

hdr = None
rows = []
in_data = False
for ln in seg:
    s = ln.strip()
    if s.startswith("Flags,"):
        hdr = [c.strip() for c in s.split(",") if c.strip()]
        in_data = True
        continue
    if in_data:
        if not s or s.startswith("---"):
            if rows:
                break
            continue
        parts = s.split(",")
        if len(parts) >= len(hdr):
            rows.append(parts)

if not rows or hdr is None:
    print(f"[{label}] 窗口 {name} 无帧数据")
    sys.exit(0)

i_iv = hdr.index("IntendedVsync")
i_fc = hdr.index("FrameCompleted")


def num(x):
    try:
        return float(x)
    except Exception:
        return None


frames = []
for r in rows:
    iv, fc = num(r[i_iv]), num(r[i_fc])
    if iv is None or fc is None:
        continue
    frames.append((iv, fc))

if len(frames) < 2:
    print(f"[{label}] 帧数不足: {len(frames)}")
    sys.exit(0)

frames.sort()
t0 = frames[0][0]
dur = [ (fc - iv) / 1e6 for iv, fc in frames ]           # ms
gaps = [ (frames[i+1][0] - frames[i][0]) / 1e6 for i in range(len(frames)-1) ]  # ms
ts = [ (iv - t0) / 1e6 for iv, fc in frames ]
span = (frames[-1][1] - t0) / 1e6


def pct(v, p):
    if not v:
        return 0.0
    sv = sorted(v)
    k = min(len(sv) - 1, max(0, int(round((p / 100.0) * (len(sv) - 1)))))
    return sv[k]


print(f"[{label}] 窗口 {name}")
print(f"帧数 {len(frames)}   总时长 {span:.0f} ms")
print(f"帧耗时  p50 {pct(dur,50):5.1f}  p95 {pct(dur,95):5.1f}  最大 {max(dur):6.1f} ms")
print(f"帧间隔  平均 {statistics.mean(gaps):5.1f}  p50 {pct(gaps,50):5.1f}  最大 {max(gaps):6.1f} ms")
big = [g for g in gaps if g > 8.33]
print(f"  >8.33ms  {len(big):3d} 次   >16.7ms(掉帧)  {sum(1 for g in gaps if g>16.7):3d} 次   >33ms(严重)  {sum(1 for g in gaps if g>33):3d} 次")
top = sorted(range(len(gaps)), key=lambda i: -gaps[i])[:8]
for i in top:
    print(f"    t+{ts[i]:8.1f}ms  {gaps[i]:8.1f} ms")
