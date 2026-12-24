from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont


ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "docs" / "assets"
OUT.mkdir(parents=True, exist_ok=True)

FONT_REGULAR = "C:/Windows/Fonts/msyh.ttc"
FONT_BOLD = "C:/Windows/Fonts/msyhbd.ttc"


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(FONT_BOLD if bold else FONT_REGULAR, size)


def rounded(
    draw: ImageDraw.ImageDraw,
    box: tuple[int, int, int, int],
    fill: str,
    outline: str | None = None,
    radius: int = 24,
    width: int = 3,
) -> None:
    draw.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)


def centered(
    draw: ImageDraw.ImageDraw,
    text: str,
    box: tuple[int, int, int, int],
    size: int,
    fill: str,
    bold: bool = False,
    spacing: int = 12,
) -> None:
    f = font(size, bold)
    bbox = draw.multiline_textbbox((0, 0), text, font=f, spacing=spacing, align="center")
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    x = (box[0] + box[2]) / 2
    y = (box[1] + box[3]) / 2
    draw.multiline_text((x, y), text, font=f, fill=fill, anchor="mm", align="center", spacing=spacing)


def arrow(
    draw: ImageDraw.ImageDraw,
    start: tuple[int, int],
    end: tuple[int, int],
    fill: str,
    width: int = 8,
    head: int = 22,
    both: bool = False,
) -> None:
    draw.line([start, end], fill=fill, width=width)
    dx, dy = end[0] - start[0], end[1] - start[1]
    length = max((dx * dx + dy * dy) ** 0.5, 1)
    ux, uy = dx / length, dy / length
    px, py = -uy, ux
    tip = end
    base = (int(end[0] - ux * head), int(end[1] - uy * head))
    draw.polygon(
        [tip, (base[0] + px * head * 0.55, base[1] + py * head * 0.55),
         (base[0] - px * head * 0.55, base[1] - py * head * 0.55)],
        fill=fill,
    )
    if both:
        tip2 = start
        base2 = (int(start[0] + ux * head), int(start[1] + uy * head))
        draw.polygon(
            [tip2, (base2[0] + px * head * 0.55, base2[1] + py * head * 0.55),
             (base2[0] - px * head * 0.55, base2[1] - py * head * 0.55)],
            fill=fill,
        )


def label(
    draw: ImageDraw.ImageDraw,
    xy: tuple[int, int],
    text: str,
    size: int = 30,
    fill: str = "#334155",
    bold: bool = False,
    anchor: str = "mm",
) -> None:
    draw.text(xy, text, font=font(size, bold), fill=fill, anchor=anchor)


def draw_process() -> None:
    img = Image.new("RGB", (1800, 850), "#FFFFFF")
    d = ImageDraw.Draw(img)
    teal, navy, orange, purple = "#0F766E", "#17324D", "#C2410C", "#6D28D9"

    # Input and the three normal stages.
    boxes = [
        ((75, 150, 450, 390), "#E6F7F4", teal, "1  挂号取号", "生成患者本次就诊\n号码 + 自动资格", "状态：待签到"),
        ((565, 150, 1065, 390), "#E0F2FE", "#0369A1", "2  签到后参与排队", "进入四类来源池\n系统排出最终队列", "就诊中 / 准备 / 等候"),
        ((1260, 150, 1725, 390), "#ECFDF5", "#15803D", "3  点“完成当前”", "第一位办结离开\n队伍向前滑动", "状态：已完成"),
    ]
    for box, fill, outline, title, body, foot in boxes:
        rounded(d, box, fill, outline, radius=30, width=4)
        x1, y1, x2, y2 = box
        centered(d, title, (x1 + 10, y1 + 22, x2 - 10, y1 + 95), 42, outline, True)
        centered(d, body, (x1 + 10, y1 + 90, x2 - 10, y1 + 186), 31, "#334155", False, 16)
        label(d, ((x1 + x2) // 2, y2 - 35), foot, 27, outline, True)

    arrow(d, (455, 270), (557, 270), teal)
    arrow(d, (1072, 270), (1252, 270), teal)
    label(d, (506, 232), "签到", 27, teal, True)
    label(d, (1162, 232), "第 1 位", 27, teal, True)

    # Manual operations that only change queue while still active.
    rounded(d, (355, 520, 1210, 650), "#FFF7ED", orange, radius=26, width=4)
    centered(d, "等候者的人工操作：升级 / 降级 / 恢复自动", (375, 535, 1190, 590), 33, orange, True)
    centered(d, "只改优先，不改回诊；改级进目标类别队尾；必填原因并留痕", (375, 580, 1190, 635), 24, "#7C2D12")
    d.line([(815, 398), (815, 512)], fill=orange, width=6)
    arrow(d, (815, 472), (815, 512), orange)
    label(d, (975, 455), "仅“等候”可改", 27, orange, True)

    # Suspend / recall is a separate side loop.
    rounded(d, (1240, 505, 1745, 665), "#F5F3FF", purple, radius=26, width=4)
    centered(d, "暂时不看了：挂起 / 召回", (1255, 520, 1730, 580), 35, purple, True)
    centered(d, "挂起：仅“等候”可做，保留号码\n召回：不保留原位，重新参加排序", (1255, 578, 1730, 652), 27, "#4C1D95", False, 7)
    d.line([(1330, 398), (1330, 497)], fill=purple, width=6)
    arrow(d, (1330, 455), (1330, 497), purple)
    label(d, (1180, 444), "挂起", 28, purple, True)
    d.line([(1640, 497), (1640, 398)], fill=purple, width=6)
    arrow(d, (1640, 450), (1640, 398), purple)
    label(d, (1710, 444), "召回", 28, purple, True)

    # Bottom note.
    rounded(d, (75, 748, 1745, 818), "#F1F5F9", "#CBD5E1", radius=18, width=2)
    centered(
        d,
        "所有业务时间取“虚拟时钟”；所有成功操作自动记录操作员、时间、对象和变更前后值。",
        (95, 758, 1725, 808),
        29,
        "#334155",
    )
    img.save(OUT / "fig_process.png", optimize=True)


def draw_architecture() -> None:
    img = Image.new("RGB", (1800, 1200), "#FFFFFF")
    d = ImageDraw.Draw(img)
    navy, teal, orange, slate = "#17324D", "#0F766E", "#C2410C", "#475569"

    # User + browser.
    rounded(d, (450, 35, 1350, 125), "#E0F2FE", "#0369A1", radius=28, width=4)
    centered(d, "演示者：在浏览器里点按钮、填表单、看队列", (470, 50, 1330, 112), 38, "#075985", True)
    rounded(d, (120, 185, 1680, 370), "#F0FDFA", teal, radius=28, width=4)
    centered(d, "浏览器工作台｜显示与交互层（HTML / CSS / JavaScript）", (140, 200, 1660, 255), 39, teal, True)
    centered(d, "挂号表单 · 待签到 · 四类来源池 · 最终队列 · 挂起与召回 · 已完成 · 操作流水 · 时钟与提示", (150, 267, 1650, 345), 29, "#134E4A")
    arrow(d, (900, 128), (900, 181), "#0369A1", head=20)

    # Request / response arrows at sides.
    arrow(d, (255, 378), (255, 470), orange, head=22)
    label(d, (372, 421), "① 发送操作请求", 29, orange, True)
    arrow(d, (1545, 472), (1545, 378), teal, head=22)
    label(d, (1310, 421), "⑤ 返回新状态并重画", 29, teal, True)

    # Java container.
    rounded(d, (120, 475, 1680, 1020), "#F8FAFC", navy, radius=30, width=5)
    centered(d, "Java 17 本地服务（只监听本机，不连互联网）", (150, 490, 1650, 550), 41, navy, True)

    rounded(d, (175, 570, 1625, 668), "#E0F2FE", "#0369A1", radius=22, width=3)
    centered(d, "HTTP 接口层｜接收请求、校验请求形状、返回页面和 JSON 数据", (195, 587, 1605, 650), 34, "#075985", True)

    rounded(d, (175, 700, 1625, 812), "#FFF7ED", orange, radius=22, width=3)
    centered(d, "应用服务层｜一次完整动作的事务", (195, 711, 1605, 758), 36, orange, True)
    centered(d, "校验“现在是什么状态、这个人能不能做这件事”→ 调规则 → 写留痕 → 保存 → 成功或明确拒绝", (195, 759, 1605, 805), 28, "#7C2D12")

    rounded(d, (175, 845, 1075, 983), "#E6F7F4", teal, radius=22, width=3)
    centered(d, "规则内核（Java）", (195, 856, 1055, 910), 35, teal, True)
    centered(d, "发号器 · 年龄／24 小时判定 · 四类池分拣\n交替合并 · 前两位冻结 · 尾部重算 · 滑动完成", (190, 909, 1060, 979), 28, "#134E4A", False, 7)

    rounded(d, (1105, 845, 1625, 983), "#F5F3FF", "#6D28D9", radius=22, width=3)
    centered(d, "虚拟时钟", (1125, 856, 1605, 910), 35, "#6D28D9", True)
    centered(d, "日期时间可设置、可快进\n业务时间统一从这里取", (1125, 910, 1605, 978), 28, "#4C1D95", False, 6)

    # Storage.
    arrow(d, (900, 987), (900, 1066), "#0369A1", head=24)
    label(d, (1190, 1042), "② 校验全部通过后，原子保存", 28, "#0369A1", True)
    rounded(d, (260, 1070, 1540, 1176), "#F1F5F9", slate, radius=24, width=4)
    centered(d, "本机数据文件｜虚拟时钟 · 患者 · 就诊 · 最终队列顺序 · 已挂起名单 · 审计流水", (280, 1086, 1520, 1160), 30, slate, True)
    img.save(OUT / "fig_architecture.png", optimize=True)


def draw_wireframe() -> None:
    img = Image.new("RGB", (1800, 1170), "#FFFFFF")
    d = ImageDraw.Draw(img)
    navy, teal, amber, violet = "#17324D", "#0F766E", "#B45309", "#6D28D9"

    # Browser frame.
    rounded(d, (35, 25, 1765, 1135), "#FFFFFF", "#94A3B8", radius=24, width=4)
    d.rounded_rectangle((35, 25, 1765, 100), radius=24, fill="#E2E8F0")
    d.rectangle((35, 64, 1765, 100), fill="#E2E8F0")
    for i, color in enumerate(["#EF4444", "#F59E0B", "#22C55E"]):
        d.ellipse((65 + i * 38, 50, 85 + i * 38, 70), fill=color)
    rounded(d, (225, 42, 1575, 83), "#FFFFFF", None, radius=15)
    label(d, (250, 63), "本地演示页面  ·  http://127.0.0.1:端口  ·  只在您的电脑上运行", 26, "#475569", anchor="lm")

    # App header.
    rounded(d, (60, 118, 1740, 235), navy, None, radius=20)
    label(d, (90, 153), "门诊排队演示台", 39, "#FFFFFF", True, "lm")
    label(d, (90, 201), "单诊室 · 四条来源分类 · 一条最终队列", 25, "#CBD5E1", False, "lm")
    # Header controls as pills.
    labels = [("虚拟时间  2026-12-21 08:30", 855, 250), ("快进 +1 小时", 1120, 182), ("设置时间", 1317, 158), ("载入图中示例", 1490, 236)]
    for text, x, w in labels:
        rounded(d, (x, 147, x + w, 203), "#2D4A66", "#94A3B8", radius=15, width=2)
        label(d, (x + w // 2, 175), text, 24, "#FFFFFF", True)
    label(d, (90, 221), "操作员：[ 演示操作员 ]     重置演示数据在页面右上角", 23, "#E2E8F0")

    # Three columns.
    # Pending sign-in.
    rounded(d, (65, 260, 465, 1110), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (90, 298), "待签到", 34, navy, True, "lm")
    label(d, (90, 340), "已挂号但还没到，不参与排队", 23, "#64748B", False, "lm")
    for i, (name, ticket, sub) in enumerate([("示例患者 A", "3005", "普通初诊 · 08:10 挂号"), ("示例患者 B", "1014", "优先初诊 · 08:12 挂号"), ("示例患者 C", "4003", "回诊 · 08:15 挂号")]):
        y = 380 + i * 125
        rounded(d, (86, y, 444, y + 103), "#FFFFFF", "#CBD5E1", radius=15, width=2)
        label(d, (106, y + 30), name, 28, navy, True, "lm")
        label(d, (422, y + 30), ticket, 30, teal, True, "rm")
        label(d, (106, y + 70), sub, 23, "#64748B", False, "lm")
        rounded(d, (324, y + 52, 422, y + 91), "#D1FAE5", "#10B981", radius=11, width=2)
        label(d, (373, y + 71), "签到", 24, "#065F46", True)
    rounded(d, (86, 770, 444, 850), "#ECFDF5", "#10B981", radius=15, width=2)
    label(d, (265, 810), "＋ 新患者挂号", 29, "#065F46", True)
    label(d, (265, 898), "想再试一次？", 28, navy, True)
    label(d, (265, 939), "可从“已挂号”里选一位\n已经完成的人再次挂号，\n系统会自动判断是否回诊。", 24, "#475569")

    # Final queue.
    rounded(d, (490, 260, 1320, 1110), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (520, 298), "最终队列", 37, navy, True, "lm")
    label(d, (520, 342), "前两位受保护；第 3 位起每次按当前各池重算", 25, "#64748B", False, "lm")
    headers = [("位次", 535), ("类别 / 完整号码", 650), ("姓名", 885), ("状态", 1040), ("可用操作", 1170)]
    rounded(d, (515, 372, 1294, 425), "#E2E8F0", None, radius=12)
    for text, x in headers:
        label(d, (x, 399), text, 25, "#334155", True, "lm")
    rows = [
        ("1", "优", "1013", "示例患者甲", "就诊中", "#E6F7F4", "#0F766E", "【完成当前】", "#0F766E"),
        ("2", "普", "3005", "示例患者乙", "准备", "#E0F2FE", "#0369A1", "（位置已保护）", "#64748B"),
        ("3", "优回", "2009", "示例患者丙", "等候", "#F3E8FF", "#6D28D9", "挂起｜降为普通", "#475569"),
        ("4", "回", "4001", "示例患者丁", "等候", "#FEF3C7", "#B45309", "挂起｜升为优先", "#475569"),
        ("5", "优", "1014", "示例患者戊", "等候", "#E6F7F4", "#0F766E", "挂起｜降为普通", "#475569"),
        ("6", "普", "3006", "示例患者己", "等候", "#E0F2FE", "#0369A1", "挂起｜升为优先", "#475569"),
        ("…", "…", "…", "…", "等候", "#F1F5F9", "#64748B", "", "#64748B"),
    ]
    for i, (rank, cat, no, name, state, cfill, ctext, action, atext) in enumerate(rows):
        y = 440 + i * 86
        fill = "#FFFFFF" if i % 2 == 0 else "#F8FAFC"
        if i <= 1:
            fill = "#FFF7ED" if i == 0 else "#F0F9FF"
        rounded(d, (515, y, 1294, y + 72), fill, "#E2E8F0", radius=13, width=2)
        label(d, (560, y + 36), rank, 30, navy, True)
        rounded(d, (625, y + 14, 675, y + 58), cfill, None, radius=11)
        label(d, (650, y + 36), cat, 24, ctext, True)
        label(d, (695, y + 36), no, 32, ctext, True, "lm")
        label(d, (885, y + 36), name, 28, navy, False, "lm")
        rounded(d, (1018, y + 14, 1115, y + 58), cfill, None, radius=13)
        label(d, (1066, y + 36), state, 25, ctext, True)
        label(d, (1172, y + 36), action, 24, atext, True, "lm")

    # Suspended + audit.
    rounded(d, (1345, 260, 1735, 600), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (1370, 298), "已挂起", 34, violet, True, "lm")
    label(d, (1370, 340), "保留原号码，暂不参与排队", 23, "#64748B", False, "lm")
    rounded(d, (1365, 378, 1715, 485), "#FFFFFF", "#CBD5E1", radius=14, width=2)
    label(d, (1385, 410), "优回 2011  ·  示例患者庚", 27, violet, True, "lm")
    label(d, (1385, 449), "原就诊资格保留，位置不保留", 23, "#64748B", False, "lm")
    rounded(d, (1535, 426, 1690, 470), "#EDE9FE", violet, radius=12, width=2)
    label(d, (1612, 448), "召回", 24, violet, True)
    label(d, (1540, 534), "如果活动队列不足两人，\n召回者也可能直接成为前两位。", 24, "#475569")

    rounded(d, (1345, 630, 1735, 1110), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (1370, 668), "操作流水", 34, navy, True, "lm")
    label(d, (1370, 708), "成功改变状态才写入；失败不写", 23, "#64748B", False, "lm")
    lines = [
        ("08:20", "签到", "患者乙 3005"),
        ("08:22", "升级为优先", "3007→1007"),
        ("", "原因：现场协调", "#B45309"),
        ("08:25", "完成当前", "1013 就诊结束"),
        ("08:26", "降为普通", "2010→4010"),
        ("", "原因：已过号回队协调", "#B45309"),
        ("08:28", "挂起", "2011 暂时离开"),
        ("08:29", "召回", "2011 重新排队"),
    ]
    y = 758
    for a, b, c in lines:
        if not a:
            label(d, (1410, y + 10), b + "  " + c, 23, "#B45309")
        else:
            label(d, (1370, y + 10), a, 24, "#64748B", False, "lm")
            label(d, (1450, y + 10), b, 25, navy, True, "lm")
            label(d, (1370, y + 41), c, 23, "#475569", False, "lm")
            y += 33
        y += 35

    # Footer note.
    rounded(d, (65, 1142, 1735, 1182), "#FFFFFF", None, radius=0)
    label(d, (900, 1160), "界面示意图 · 用于说明信息布局和操作入口，实际排版与示例数值由实现阶段确定", 24, "#64748B")
    img.save(OUT / "fig_wireframe.png", optimize=True)


def draw_wireframe_v2() -> None:
    img = Image.new("RGB", (1800, 1190), "#FFFFFF")
    d = ImageDraw.Draw(img)
    navy, teal, amber, violet = "#17324D", "#0F766E", "#B45309", "#6D28D9"

    rounded(d, (35, 24, 1765, 1148), "#FFFFFF", "#94A3B8", radius=24, width=4)
    d.rounded_rectangle((35, 24, 1765, 98), radius=24, fill="#E2E8F0")
    d.rectangle((35, 62, 1765, 98), fill="#E2E8F0")
    for i, color in enumerate(["#EF4444", "#F59E0B", "#22C55E"]):
        d.ellipse((64 + i * 36, 49, 83 + i * 36, 68), fill=color)
    rounded(d, (210, 40, 1575, 80), "#FFFFFF", None, radius=15)
    label(d, (235, 60), "本地演示页面  ·  http://127.0.0.1:端口  ·  只在您的电脑上运行", 25, "#475569", anchor="lm")

    # Header: two rows, controls spaced so text does not collide.
    rounded(d, (60, 114, 1740, 253), navy, None, radius=20)
    label(d, (90, 151), "门诊排队演示台", 36, "#FFFFFF", True, "lm")
    label(d, (90, 201), "单诊室 · 四类来源 · 一条最终队列", 24, "#CBD5E1", False, "lm")
    label(d, (90, 235), "当前操作员：演示操作员（可修改）", 20, "#CBD5E1", False, "lm")
    controls = [("虚拟时间 2026-12-21 08:30", 700, 304), ("快进 +1 小时", 1016, 184), ("设置时间", 1212, 158), ("载入图中示例", 1382, 245), ("重置数据", 1639, 0)]
    for text, x, w in controls:
        if w == 0:
            continue
        rounded(d, (x, 148, x + w, 203), "#2D4A66", "#94A3B8", radius=15, width=2)
        label(d, (x + w // 2, 175), text, 23, "#FFFFFF", True)

    # Left: participants waiting to check in.
    rounded(d, (65, 280, 455, 1122), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (92, 318), "待签到", 33, navy, True, "lm")
    label(d, (92, 356), "已挂号但还没到，不参与排队", 22, "#64748B", False, "lm")
    for i, (name, ticket, sub) in enumerate([
        ("示例患者 A", "3005", "普通初诊 · 08:10"),
        ("示例患者 B", "1014", "优先初诊 · 08:12"),
        ("示例患者 C", "4003", "回诊 · 08:15"),
    ]):
        y = 390 + i * 108
        rounded(d, (84, y, 436, y + 92), "#FFFFFF", "#CBD5E1", radius=15, width=2)
        label(d, (104, y + 28), name, 26, navy, True, "lm")
        label(d, (416, y + 28), ticket, 28, teal, True, "rm")
        label(d, (104, y + 67), sub, 22, "#64748B", False, "lm")
        rounded(d, (325, y + 49, 418, y + 85), "#D1FAE5", "#10B981", radius=11, width=2)
        label(d, (371, y + 66), "签到", 23, "#065F46", True)
    rounded(d, (84, 742, 436, 810), "#ECFDF5", "#10B981", radius=15, width=2)
    label(d, (260, 776), "＋ 新患者挂号", 28, "#065F46", True)
    rounded(d, (84, 856, 436, 1030), "#EFF6FF", "#93C5FD", radius=15, width=2)
    label(d, (260, 891), "怎么试自动回诊？", 25, "#1D4ED8", True)
    centered(d, "从“已完成”中选同一位患者\n在 24 小时内再次挂号，\n新号码会自动带回诊标记。", (102, 918, 420, 1016), 23, "#1E3A8A", False, 6)

    # Center: final queue.
    rounded(d, (480, 280, 1320, 1122), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (510, 318), "最终队列", 35, navy, True, "lm")
    label(d, (510, 359), "前两位受保护；第 3 位起每次按当前各池重算", 24, "#64748B", False, "lm")
    rounded(d, (505, 384, 1295, 430), "#E2E8F0", None, radius=12)
    for text, x in [("位次", 530), ("类别与号码", 628), ("姓名", 815), ("状态", 988), ("可用操作", 1108)]:
        label(d, (x, 407), text, 23, "#334155", True, "lm")
    rows = [
        ("1", "优", "1013", "示例患者甲", "就诊中", "#E6F7F4", "#0F766E", "完成当前", "#0F766E"),
        ("2", "普", "3005", "示例患者乙", "准备", "#E0F2FE", "#0369A1", "位置已保护", "#64748B"),
        ("3", "优回", "2009", "示例患者丙", "等候", "#F3E8FF", "#6D28D9", "挂起｜降为普通", "#475569"),
        ("4", "回", "4001", "示例患者丁", "等候", "#FEF3C7", "#B45309", "挂起｜升为优先", "#475569"),
        ("5", "优", "1014", "示例患者戊", "等候", "#E6F7F4", "#0F766E", "挂起｜降为普通", "#475569"),
        ("6", "普", "3006", "示例患者己", "等候", "#E0F2FE", "#0369A1", "挂起｜升为优先", "#475569"),
        ("…", "…", "…", "…", "等候", "#F1F5F9", "#64748B", "", "#64748B"),
    ]
    for i, (rank, cat, no, name, state, cfill, ctext, action, atext) in enumerate(rows):
        y = 445 + i * 82
        fill = "#FFFFFF" if i % 2 == 0 else "#F8FAFC"
        if i == 0:
            fill = "#FFF7ED"
        elif i == 1:
            fill = "#F0F9FF"
        rounded(d, (505, y, 1295, y + 68), fill, "#E2E8F0", radius=13, width=2)
        label(d, (548, y + 34), rank, 28, navy, True)
        rounded(d, (625, y + 14, 678, y + 54), cfill, None, radius=10)
        label(d, (651, y + 34), cat, 22, ctext, True)
        label(d, (695, y + 34), no, 29, ctext, True, "lm")
        label(d, (815, y + 34), name, 24, navy, False, "lm")
        rounded(d, (978, y + 14, 1070, y + 54), cfill, None, radius=12)
        label(d, (1024, y + 34), state, 23, ctext, True)
        label(d, (1108, y + 34), action, 22, atext, True, "lm")
    rounded(d, (505, 1028, 1295, 1090), "#FFF7ED", "#FDBA74", radius=14, width=2)
    centered(d, "前两位冻结｜优→普→优回→回循环取人｜人工改级移目标队尾", (516, 1035, 1284, 1083), 22, "#9A3412", True)

    # Right top: suspended list.
    rounded(d, (1340, 280, 1740, 615), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (1368, 318), "已挂起", 33, violet, True, "lm")
    label(d, (1368, 357), "保留原号码，暂不参与排队", 22, "#64748B", False, "lm")
    rounded(d, (1360, 389, 1720, 493), "#FFFFFF", "#CBD5E1", radius=14, width=2)
    label(d, (1380, 420), "优回 2011 · 示例患者庚", 25, violet, True, "lm")
    label(d, (1380, 459), "原位不保留", 21, "#64748B", False, "lm")
    rounded(d, (1593, 444, 1705, 482), "#EDE9FE", violet, radius=11, width=2)
    label(d, (1649, 463), "召回", 23, violet, True)
    label(d, (1368, 535), "召回后重新排队；若队伍不足两人，", 22, "#475569", False, "lm")
    label(d, (1368, 567), "也可能直接进入前两位。", 22, "#475569", False, "lm")

    # Right bottom: audit trail.
    rounded(d, (1340, 640, 1740, 1122), "#F8FAFC", "#CBD5E1", radius=20, width=3)
    label(d, (1368, 678), "操作流水", 33, navy, True, "lm")
    label(d, (1368, 715), "成功改变状态才写入；失败不写", 22, "#64748B", False, "lm")
    entries = [
        ("08:20  签到", "示例患者乙 · 3005"),
        ("08:22  升级为优先", "1007（原 3007）· 原因：现场协调"),
        ("08:25  完成当前", "1013 办结，队伍前移"),
        ("08:28  降为普通", "4010（原 2010）· 原因：协调回队"),
    ]
    for i, (action, detail) in enumerate(entries):
        y = 758 + i * 83
        label(d, (1368, y), action, 24, navy, True, "lm")
        label(d, (1368, y + 34), detail, 21, "#475569", False, "lm")
        if i != len(entries) - 1:
            d.line([(1368, y + 56), (1712, y + 56)], fill="#E2E8F0", width=2)

    label(d, (900, 1173), "界面示意图 · 用于说明信息布局和操作入口，实际排版与示例数值由实现阶段确定", 23, "#64748B")
    img.save(OUT / "fig_wireframe.png", optimize=True)


if __name__ == "__main__":
    draw_process()
    draw_architecture()
    draw_wireframe_v2()
    for name in ("fig_process.png", "fig_architecture.png", "fig_wireframe.png"):
        p = OUT / name
        print(p, p.stat().st_size)
