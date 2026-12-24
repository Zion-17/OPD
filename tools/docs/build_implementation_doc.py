from __future__ import annotations

import re
from pathlib import Path

from docx import Document
from docx.enum.table import WD_ALIGN_VERTICAL, WD_ROW_HEIGHT_RULE, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor


ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "docs" / "assets"
OUT_DIR = ROOT / "docs"
OUTPUT = OUT_DIR / "门诊排队系统-项目实施文档-v1.1.docx"

NAVY = "17324D"
TEAL = "0F766E"
SKY = "0369A1"
ORANGE = "C2410C"
VIOLET = "6D28D9"
BODY = "263445"
MUTED = "64748B"
LINE = "CBD5E1"
PALE_TEAL = "E6F7F4"
PALE_SKY = "E0F2FE"
PALE_AMBER = "FFF7ED"
PALE_VIOLET = "F5F3FF"
PALE_SLATE = "F1F5F9"
WHITE = "FFFFFF"

CN_FONT = "Microsoft YaHei"
CODE_FONT = "Consolas"
CONTENT_WIDTH_CM = 16.4


def rgb(hex_value: str) -> RGBColor:
    return RGBColor.from_string(hex_value)


def set_run_font(run, name: str = CN_FONT, size: float | None = None, bold: bool | None = None,
                 color: str | None = None, italic: bool | None = None) -> None:
    run.font.name = name
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.rFonts
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.insert(0, rfonts)
    rfonts.set(qn("w:ascii"), name)
    rfonts.set(qn("w:hAnsi"), name)
    rfonts.set(qn("w:eastAsia"), name)
    rfonts.set(qn("w:cs"), name)
    if size is not None:
        run.font.size = Pt(size)
    if bold is not None:
        run.bold = bold
    if color is not None:
        run.font.color.rgb = rgb(color)
    if italic is not None:
        run.italic = italic


def set_style_font(style, name: str, size: float, bold: bool, color: str) -> None:
    style.font.name = name
    style.font.size = Pt(size)
    style.font.bold = bold
    style.font.color.rgb = rgb(color)
    rpr = style.element.get_or_add_rPr()
    rfonts = rpr.rFonts
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.insert(0, rfonts)
    for attr in ("ascii", "hAnsi", "eastAsia", "cs"):
        rfonts.set(qn(f"w:{attr}"), name)


def set_cell_shading(cell, fill: str) -> None:
    tc_pr = cell._tc.get_or_add_tcPr()
    shd = tc_pr.find(qn("w:shd"))
    if shd is None:
        shd = OxmlElement("w:shd")
        tc_pr.append(shd)
    shd.set(qn("w:fill"), fill)
    shd.set(qn("w:val"), "clear")


def set_cell_margins(cell, top: int = 90, start: int = 100, bottom: int = 90, end: int = 100) -> None:
    tc = cell._tc
    tc_pr = tc.get_or_add_tcPr()
    tc_mar = tc_pr.first_child_found_in("w:tcMar")
    if tc_mar is None:
        tc_mar = OxmlElement("w:tcMar")
        tc_pr.append(tc_mar)
    for m, v in (("top", top), ("left", start), ("bottom", bottom), ("right", end)):
        node = tc_mar.find(qn(f"w:{m}"))
        if node is None:
            node = OxmlElement(f"w:{m}")
            tc_mar.append(node)
        node.set(qn("w:w"), str(v))
        node.set(qn("w:type"), "dxa")


def set_table_borders(table, color: str = LINE, size: int = 4, inside: bool = True) -> None:
    tbl_pr = table._tbl.tblPr
    borders = tbl_pr.first_child_found_in("w:tblBorders")
    if borders is None:
        borders = OxmlElement("w:tblBorders")
        tbl_pr.append(borders)
    edges = ["top", "left", "bottom", "right"]
    if inside:
        edges += ["insideH", "insideV"]
    for edge in edges:
        tag = f"w:{edge}"
        node = borders.find(qn(tag))
        if node is None:
            node = OxmlElement(tag)
            borders.append(node)
        node.set(qn("w:val"), "single")
        node.set(qn("w:sz"), str(size))
        node.set(qn("w:space"), "0")
        node.set(qn("w:color"), color)


def set_cell_border(cell, **kwargs) -> None:
    tc = cell._tc
    tc_pr = tc.get_or_add_tcPr()
    borders = tc_pr.first_child_found_in("w:tcBorders")
    if borders is None:
        borders = OxmlElement("w:tcBorders")
        tc_pr.append(borders)
    for edge in ("top", "left", "bottom", "right"):
        if edge in kwargs:
            edge_data = kwargs.get(edge)
            node = OxmlElement(f"w:{edge}")
            for key in ["val", "sz", "space", "color"]:
                node.set(qn(f"w:{key}"), str(edge_data[key]))
            borders.append(node)


def set_table_fixed(table) -> None:
    table.autofit = False
    tbl_pr = table._tbl.tblPr
    layout = OxmlElement("w:tblLayout")
    layout.set(qn("w:type"), "fixed")
    tbl_pr.append(layout)
    width = tbl_pr.first_child_found_in("w:tblW")
    if width is None:
        width = OxmlElement("w:tblW")
        tbl_pr.append(width)
    width.set(qn("w:w"), str(int(CONTENT_WIDTH_CM * 567)))
    width.set(qn("w:type"), "dxa")


def mark_header_row(row) -> None:
    tr_pr = row._tr.get_or_add_trPr()
    node = OxmlElement("w:tblHeader")
    node.set(qn("w:val"), "true")
    tr_pr.append(node)


def keep_row_together(row) -> None:
    tr_pr = row._tr.get_or_add_trPr()
    node = OxmlElement("w:cantSplit")
    node.set(qn("w:val"), "true")
    tr_pr.append(node)


def add_bottom_border(paragraph, color: str, size: int = 12, space: int = 4) -> None:
    ppr = paragraph._p.get_or_add_pPr()
    pbdr = OxmlElement("w:pBdr")
    bottom = OxmlElement("w:bottom")
    bottom.set(qn("w:val"), "single")
    bottom.set(qn("w:sz"), str(size))
    bottom.set(qn("w:space"), str(space))
    bottom.set(qn("w:color"), color)
    pbdr.append(bottom)
    ppr.append(pbdr)


def add_inline(paragraph, text: str, size: float = 10.5, color: str = BODY,
               bold: bool = False, font: str = CN_FONT) -> None:
    parts = re.split(r"(\*\*.*?\*\*|`[^`]+`)", text)
    for part in parts:
        if not part:
            continue
        if part.startswith("**") and part.endswith("**"):
            run = paragraph.add_run(part[2:-2])
            set_run_font(run, font, size, True, color)
        elif part.startswith("`") and part.endswith("`"):
            run = paragraph.add_run(part[1:-1])
            set_run_font(run, CODE_FONT, max(size - 0.6, 8), bold, ORANGE)
        else:
            run = paragraph.add_run(part)
            set_run_font(run, font, size, bold, color)


def add_paragraph(doc: Document, text: str = "", *, size: float = 10.5, color: str = BODY,
                  bold: bool = False, align=None, space_before: float = 0,
                  space_after: float = 6, line: float = 1.45, indent_left: float | None = None,
                  first_line_indent: float | None = None, keep_with_next: bool = False):
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.space_before = Pt(space_before)
    pf.space_after = Pt(space_after)
    pf.line_spacing = line
    if align is not None:
        p.alignment = align
    if indent_left is not None:
        pf.left_indent = Cm(indent_left)
    if first_line_indent is not None:
        pf.first_line_indent = Cm(first_line_indent)
    pf.keep_with_next = keep_with_next
    add_inline(p, text, size, color, bold)
    return p


def add_bullet(doc: Document, text: str, *, level: int = 0, size: float = 10.5) -> None:
    prefix = "•" if level == 0 else "–"
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.left_indent = Cm(0.7 + level * 0.58)
    pf.first_line_indent = Cm(-0.38)
    pf.space_before = Pt(0)
    pf.space_after = Pt(3)
    pf.line_spacing = 1.38
    p.paragraph_format.keep_together = True
    run = p.add_run(prefix + " ")
    set_run_font(run, CN_FONT, size, True, TEAL)
    add_inline(p, text, size)


def add_numbered(doc: Document, number: str, text: str, *, size: float = 10.5) -> None:
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.left_indent = Cm(0.82)
    pf.first_line_indent = Cm(-0.58)
    pf.space_before = Pt(0)
    pf.space_after = Pt(4)
    pf.line_spacing = 1.4
    run = p.add_run(f"{number} ")
    set_run_font(run, CN_FONT, size, True, TEAL)
    add_inline(p, text, size)


def add_h1(doc: Document, text: str, *, first: bool = False):
    p = doc.add_paragraph(style="Heading 1")
    p.paragraph_format.page_break_before = first
    p.paragraph_format.space_before = Pt(4 if first else 24)
    p.paragraph_format.space_after = Pt(12)
    p.paragraph_format.keep_with_next = True
    run = p.add_run(text)
    set_run_font(run, CN_FONT, 20, True, NAVY)
    add_bottom_border(p, TEAL, 16, 6)
    return p


def add_h2(doc: Document, text: str):
    p = doc.add_paragraph(style="Heading 2")
    p.paragraph_format.space_before = Pt(14)
    p.paragraph_format.space_after = Pt(6)
    p.paragraph_format.keep_with_next = True
    run = p.add_run(text)
    set_run_font(run, CN_FONT, 14, True, TEAL)
    return p


def add_h3(doc: Document, text: str):
    p = doc.add_paragraph(style="Heading 3")
    p.paragraph_format.space_before = Pt(10)
    p.paragraph_format.space_after = Pt(4)
    p.paragraph_format.keep_with_next = True
    run = p.add_run(text)
    set_run_font(run, CN_FONT, 11.3, True, NAVY)
    return p


def add_caption(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(3)
    p.paragraph_format.space_after = Pt(8)
    run = p.add_run(text)
    set_run_font(run, CN_FONT, 9, False, MUTED)


def add_image(doc: Document, path: Path, width_cm: float, caption: str) -> None:
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.space_before = Pt(4)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.keep_with_next = True
    run = p.add_run()
    run.add_picture(str(path), width=Cm(width_cm))
    add_caption(doc, caption)


def add_table(doc: Document, headers: list[str], rows: list[list[str]], widths: list[float],
              *, font_size: float = 9.3, header_fill: str = NAVY,
              zebra: bool = True, first_col_bold: bool = False) -> None:
    assert len(headers) == len(widths)
    table = doc.add_table(rows=1, cols=len(headers))
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.style = "Table Grid"
    set_table_fixed(table)
    set_table_borders(table, LINE, 4, True)
    hdr = table.rows[0]
    mark_header_row(hdr)
    keep_row_together(hdr)
    for i, h in enumerate(headers):
        cell = hdr.cells[i]
        cell.width = Cm(widths[i])
        set_cell_shading(cell, header_fill)
        set_cell_margins(cell, 95, 90, 95, 90)
        cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
        p = cell.paragraphs[0]
        p.alignment = WD_ALIGN_PARAGRAPH.LEFT
        p.paragraph_format.space_after = Pt(0)
        p.paragraph_format.line_spacing = 1.15
        add_inline(p, h, font_size, WHITE, True)
    for ridx, row_data in enumerate(rows):
        row = table.add_row()
        keep_row_together(row)
        fill = "F8FAFC" if zebra and ridx % 2 == 1 else WHITE
        for i, value in enumerate(row_data):
            cell = row.cells[i]
            cell.width = Cm(widths[i])
            set_cell_shading(cell, fill)
            set_cell_margins(cell, 80, 90, 80, 90)
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            p = cell.paragraphs[0]
            p.paragraph_format.space_after = Pt(0)
            p.paragraph_format.line_spacing = 1.23
            add_inline(p, str(value), font_size, BODY, first_col_bold and i == 0)
    spacer = doc.add_paragraph()
    spacer.paragraph_format.space_after = Pt(1)
    spacer.paragraph_format.line_spacing = 1
    spacer.add_run("").font.size = Pt(3)


def add_callout(doc: Document, title: str, lines: list[str], *, kind: str = "teal") -> None:
    palettes = {
        "teal": (PALE_TEAL, TEAL, "134E4A"),
        "sky": ("EFF6FF", SKY, "1E3A8A"),
        "amber": (PALE_AMBER, ORANGE, "7C2D12"),
        "violet": (PALE_VIOLET, VIOLET, "4C1D95"),
        "slate": (PALE_SLATE, MUTED, NAVY),
    }
    fill, accent, text_color = palettes[kind]
    table = doc.add_table(rows=1, cols=1)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_fixed(table)
    keep_row_together(table.rows[0])
    cell = table.cell(0, 0)
    cell.width = Cm(CONTENT_WIDTH_CM)
    set_cell_shading(cell, fill)
    set_cell_margins(cell, 125, 180, 125, 170)
    set_table_borders(table, fill, 1, False)
    set_cell_border(cell, left={"val": "single", "sz": 28, "space": 0, "color": accent})
    p = cell.paragraphs[0]
    p.paragraph_format.space_after = Pt(3)
    p.paragraph_format.line_spacing = 1.2
    r = p.add_run(title)
    set_run_font(r, CN_FONT, 10.5, True, accent if kind != "slate" else NAVY)
    for line in lines:
        pp = cell.add_paragraph()
        pp.paragraph_format.space_after = Pt(1)
        pp.paragraph_format.line_spacing = 1.4
        add_inline(pp, line, 10, text_color)
    spacer = doc.add_paragraph()
    spacer.paragraph_format.space_after = Pt(1)
    spacer.add_run("").font.size = Pt(3)


def add_code(doc: Document, lines: list[str], *, size: float = 8.8, fill: str = "F6F8FA") -> None:
    table = doc.add_table(rows=1, cols=1)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    set_table_fixed(table)
    keep_row_together(table.rows[0])
    cell = table.cell(0, 0)
    cell.width = Cm(CONTENT_WIDTH_CM)
    set_cell_shading(cell, fill)
    set_cell_margins(cell, 110, 160, 110, 140)
    set_table_borders(table, LINE, 3, False)
    for i, line in enumerate(lines):
        p = cell.paragraphs[0] if i == 0 else cell.add_paragraph()
        p.paragraph_format.space_after = Pt(0)
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.line_spacing = 1.22
        p.paragraph_format.keep_together = True
        run = p.add_run(line if line else " ")
        set_run_font(run, CODE_FONT, size, False, BODY)
    spacer = doc.add_paragraph()
    spacer.paragraph_format.space_after = Pt(2)
    spacer.add_run("").font.size = Pt(3)


def add_field(paragraph, instruction: str) -> None:
    run = paragraph.add_run()
    fld_begin = OxmlElement("w:fldChar")
    fld_begin.set(qn("w:fldCharType"), "begin")
    instr = OxmlElement("w:instrText")
    instr.set(qn("xml:space"), "preserve")
    instr.text = f" {instruction} "
    fld_sep = OxmlElement("w:fldChar")
    fld_sep.set(qn("w:fldCharType"), "separate")
    txt = OxmlElement("w:t")
    txt.text = "1"
    fld_end = OxmlElement("w:fldChar")
    fld_end.set(qn("w:fldCharType"), "end")
    run._r.extend([fld_begin, instr, fld_sep, txt, fld_end])
    set_run_font(run, CN_FONT, 8.5, False, MUTED)


def configure_document() -> Document:
    doc = Document()
    section = doc.sections[0]
    section.page_width = Cm(21.0)
    section.page_height = Cm(29.7)
    section.top_margin = Cm(2.05)
    section.bottom_margin = Cm(1.9)
    section.left_margin = Cm(2.3)
    section.right_margin = Cm(2.3)
    section.header_distance = Cm(0.8)
    section.footer_distance = Cm(0.8)
    section.different_first_page_header_footer = True

    styles = doc.styles
    normal = styles["Normal"]
    set_style_font(normal, CN_FONT, 10.5, False, BODY)
    normal.paragraph_format.line_spacing = 1.45
    normal.paragraph_format.space_after = Pt(6)
    for name in ("Heading 1", "Heading 2", "Heading 3"):
        set_style_font(styles[name], CN_FONT, {"Heading 1": 20, "Heading 2": 14, "Heading 3": 11.3}[name], True,
                       NAVY if name != "Heading 2" else TEAL)
    header = section.header
    hp = header.paragraphs[0]
    hp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    hr = hp.add_run("门诊排队演示系统  /  项目实施文档  /  v1.1  ·  规则校正稿")
    set_run_font(hr, CN_FONT, 8.5, False, MUTED)
    add_bottom_border(hp, LINE, 4, 3)
    footer = section.footer
    fp = footer.paragraphs[0]
    fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = fp.add_run("第 ")
    set_run_font(r, CN_FONT, 8.5, False, MUTED)
    add_field(fp, "PAGE")
    r = fp.add_run(" 页  /  共 ")
    set_run_font(r, CN_FONT, 8.5, False, MUTED)
    add_field(fp, "NUMPAGES")
    r = fp.add_run(" 页")
    set_run_font(r, CN_FONT, 8.5, False, MUTED)
    return doc


def add_cover(doc: Document) -> None:
    for _ in range(2):
        doc.add_paragraph()
    p = doc.add_paragraph()
    p.paragraph_format.space_after = Pt(10)
    r = p.add_run("项目实施文档  ·  v1.1")
    set_run_font(r, CN_FONT, 12, True, TEAL)

    p = doc.add_paragraph()
    p.paragraph_format.space_after = Pt(3)
    r = p.add_run("门诊排队演示系统")
    set_run_font(r, CN_FONT, 31, True, NAVY)

    p = doc.add_paragraph()
    p.paragraph_format.space_after = Pt(10)
    r = p.add_run("从原始 Excel 规则，到可运行、可验证的 Java 本地演示")
    set_run_font(r, CN_FONT, 16, False, TEAL)
    add_bottom_border(p, TEAL, 18, 12)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(12)
    p.paragraph_format.space_after = Pt(26)
    add_inline(p, "给不懂医院术语、也不懂 Java 的读者：\n本文用白话解释系统原理、每个按钮背后发生什么，以及准备怎样把它做出来并验收。", 12.2, MUTED)
    p.paragraph_format.line_spacing = 1.65

    add_callout(
        doc,
        "先读这一页就能抓住全貌",
        [
            "**它是什么：**一个在本机浏览器里操作的教学演示台，不是医院正式系统。",
            "**它做什么：**按已确认的规则，把挂号、签到、优先、回诊、挂起、召回、改级、完成这些动作变成一条看得见的最终队列。",
            "**怎么做：**Java 17 负责规则和记忆，浏览器负责显示和接收点击；数据自动保存在本机，不需要数据库或联网。",
            "**现在到哪一步：**需求已经问清楚，图和规则已经整理；**本文是实施计划，代码和测试尚未开始。**",
        ],
        kind="teal",
    )

    info_rows = [
        ["版本与日期", "v1.1（规则校正稿）｜2026-12-21，Asia/Shanghai"],
        ["依据", "原始 Excel、需求访谈、老师对“改级撞号”的补充口径；取代号码规则有误的 v1.0"],
        ["目标读者", "项目发起人／非技术验收人：读原理和流程；Java 开发、测试人员：另读架构、数据和算法"],
        ["本版重要变化", "撤回“全院共享后缀”。恢复四类各自发号；改级者排目标主队追加区末尾；仅撞号才顺延新号。详见第 3、5 章"],
    ]
    add_table(doc, ["项目", "内容"], info_rows, [3.2, 13.2], font_size=8.9, first_col_bold=True)
    trailing_spacer = doc.paragraphs[-1]._element
    trailing_spacer.getparent().remove(trailing_spacer)


def add_reading_guide(doc: Document) -> None:
    add_h1(doc, "阅读指南｜三句话看懂", first=True)
    add_callout(
        doc,
        "一句话原理",
        ["**挂号拿号 → 签到入场 → 电脑按规则排队 → 点“完成当前” → 下一位向前。**"],
        kind="amber",
    )
    add_paragraph(doc, "如果您完全没有技术背景，只要先记下面三件事：")
    add_numbered(doc, "①", "**号码像“临时胸牌”。**前缀表示当前类别，后缀通常保留。普通 `3003` 升为优先，若 `1003` 没被占用就变 `1003`；若正有人用 `1003`，则给他顺延一个新号，并排到优先主队的末尾。")
    add_numbered(doc, "②", "**电脑不是把号码从小到大排一排。**它先把四种人各自放好，再让初诊和回诊交替，让优先队和普通队交替。已经排在最前、正在看和准备看的两个人受保护，后来的人不能把他们挤掉。")
    add_numbered(doc, "③", "**被人工改级的人会留在目标队的“追加区”末尾。**正常签到者排在前面的交替区；改级者按改级先后排在后面，不会在下一次重排时悄悄回到中间。人工改级要写原因并留痕。")

    add_h2(doc, "这份文档怎么读")
    rows = [
        ["第 1–2 章", "为什么做、最终做成什么、医院词汇的大白话", "所有人"],
        ["第 3–6 章", "四类号码、交替排队、前两位保护、时间边界、界面怎么用", "所有人；这是系统的“业务原理”"],
        ["第 7–9 章", "Java 与浏览器的分工、数据怎么存、算法的可执行描述", "开发与测试为主；外行可看每节开头的白话段落"],
        ["第 10–12 章", "分几步开发、怎么验收、有什么风险和边界", "所有人；这是“实施方法”"],
        ["第 13 章", "需要读者确认的清单", "项目发起人／验收人"],
    ]
    add_table(doc, ["章节", "你会看到什么", "适合谁"], rows, [2.6, 9.4, 4.4], font_size=9.4)
    add_paragraph(doc, "**约定：**本文中的“必须／不允许”是已经与您确认的业务规则；标注“建议／计划”的是实现方法，可按工程情况微调，但不能改变排队结果和操作资格。文中蓝绿橙色小图是示意图，不是已经做好的软件截图。", size=9.8, color=MUTED)


def add_section_1(doc: Document) -> None:
    add_h1(doc, "1  项目背景与目标")
    add_h2(doc, "1.1  原始 Excel 是什么，不是什么")
    add_paragraph(doc, "原始文件不是一套能运行的程序，而是一张“规则草稿”：")
    add_bullet(doc, "**文字规则：**写在 Sheet1 顶部，描述四条分类、挂号取号、签到入队、挂起召回、人工升降级、80 岁自动优先、24 小时内自动回诊，以及前两位状态固定。")
    add_bullet(doc, "**手绘推演：**页面用彩色格子和箭头列出 `优13、普5、优回9、回1…` 等顺序，用例子解释规则。它只演示了人数正好相等、无人改级或挂起的一种静态情况。")
    add_bullet(doc, "**旧界面截图：**嵌在表里的另一套界面图片，有多个诊室和“拖动到诊室”的标注。访谈已确认它只作视觉参考，不作为本次功能要求。")
    add_bullet(doc, "**其余内容：**Sheet2、Sheet3 为空；没有公式、宏、数据校验或可执行逻辑。")
    add_callout(doc, "为什么不能直接照着数字抄", [
        "同一张表里，“四类各自从 1001、2001、3001、4001 独立发号”与“3003 升成 1003 且号码不重复”字面上会冲突；例子也没说明人数不等、有人提前完成或改级后怎么排。",
        "所以先做需求访谈，再请老师补充了“改级排目标队尾、撞号顺延新号”的口径。v1.1 已据此校正；此前由助手自行选择的“共享后缀”方案作废。",
    ], kind="amber")

    add_h2(doc, "1.2  最终要交付什么")
    add_paragraph(doc, "交付物是一个**可在本机启动并亲手操作的 Java 演示系统**，连同源码、说明和验证证据。它应同时满足四个层面的目标：")
    rows = [
        ["规则正确", "同样的输入永远得到同样且符合共识的顺序", "图中样例能完整重现；边界和异常动作的自动测试通过"],
        ["看得懂", "不只给结果，还能看懂为什么这样排", "四类来源池与最终队列同屏；身份转换、状态、原因清楚可见"],
        ["可以亲手试", "非开发人员也能模拟各种情况", "能挂号、签到、挂起、召回、升级、降级、完成、快进时间、重置"],
        ["可以复现和恢复", "关闭重开不丢，案例随时重现", "本机自动保存；一键载入图中示例；测试可重复运行"],
    ]
    add_table(doc, ["目标", "白话解释", "怎样算达到"], rows, [2.6, 6.4, 7.4], font_size=9.3, first_col_bold=True)

    add_h2(doc, "1.3  已确认的范围边界")
    rows = [
        ["本次做", "单诊室、一套最终队列；本地教学演示；Java 17 后台＋浏览器界面；虚拟时钟；本机自动保存；一键示例；操作留痕。", "文件规则＋支撑操作所需的最小完整流程"],
        ["本次不做", "多诊室、未分诊池、拖拽分诊、过号／重呼／退号／转队、真实 HIS 对接、真实身份登录、语音叫号大屏。", "这些不是小按钮，而是会引入新规则和新数据的新模块"],
        ["不能用于", "真实医院临床排队、真实患者隐私数据、医疗决策。", "演示规则不能替代医院制度和医务人员判断"],
    ]
    add_table(doc, ["边界", "内容", "说明"], rows, [2.3, 9.0, 5.1], font_size=9.2, first_col_bold=True)


def add_section_2(doc: Document) -> None:
    add_h1(doc, "2  先听懂医院在说什么")
    add_paragraph(doc, "医院里同一个词在不同医院可能有细微差别。下表不是要教您背术语，而是告诉您：**在本项目中，每个词只取什么意思，避免开发时想当然。**")
    rows = [
        ["门诊", "当天来医院看医生，通常看完就回家，不需要住院。", "这里只讨论门诊候诊，不讨论急诊危重分级。"],
        ["挂号", "登记“这次我要看医生”，取得本次就诊资格和排队号。", "挂号成功还没真正开始等；此时是“待签到”。"],
        ["号源", "医生某个时段能接待多少人的名额。", "本项目不排班、不放号源，只处理已经挂到号的人。"],
        ["签到／报到", "人到了，向系统确认“我今天会来”。", "只有签到后才真正加入队列；不按签到早晚决定同类先后。"],
        ["分诊", "决定患者去哪个诊室、哪条队、什么优先级。", "本系统不做护士分诊或拖拽；类别由自动规则和人工优先改级产生。"],
        ["初诊（本项目）", "这里特指“非回诊”的一侧，即普通首次来看这个问题的人。", "图里的“优先初诊／普通初诊”中的“初诊”是这个意思。"],
        ["复诊", "同一疾病以后再次来看，比如过几天或几周。", "日常语言里容易和“回诊”混；本文件不把它当队列算法术语。"],
        ["回诊", "许多医院指当日检查结果出来后又去找医生看结果。", "本项目采用文件更宽的定义：挂号前 24 小时内有实际接诊记录；不限于当天或同一位医生。"],
        ["优先", "在本队列里可以比普通人早进入交替位置。", "是排队资格，不是“病得最重”，更不是急救分诊。"],
        ["普通患者", "本项目指既不优先、也不是回诊的人。", "不是“普通号／专家号”的挂号类型。"],
        ["候诊、队列", "患者在等医生叫自己，队列就是按规则排好的先后名单。", "最终队列是系统算出的显示和执行顺序。"],
        ["叫号、过号", "叫下一位来看病；叫到了没来称为过号。", "本演示没有真正叫号和过号，状态只由所在位置自动显示。"],
        ["挂起、召回", "暂时不参与排队但也不取消挂号；以后再恢复排队。", "挂起只允许“等候”者；召回不是回到原来的位置。"],
        ["患者 ID、排队号", "患者 ID 长期识别一个人；排队号是本次挂号的临时号码。", "改优先不改患者ID；通常换前缀、保后缀，撞号时在目标类别顺延新号。"],
        ["HIS", "医院信息系统，记录真实挂号、看诊、收费、检查等。", "本次演示不连接 HIS；真实接入属于未来另一个项目阶段。"],
        ["虚拟时钟", "由演示者控制的“系统现在几点”，不是电脑真实时间。", "用来现场快进到 80 岁生日或 24 小时边界，所有业务时间统一取它。"],
        ["审计／留痕", "像操作日志：记录谁在何时做了什么，必要的前后值是什么。", "人工改级必须选或填原因；常规操作自动记录，失败的操作不写成功记录。"],
    ]
    add_table(doc, ["术语", "大白话", "在本项目中怎么用"], rows, [2.5, 6.0, 7.9], font_size=8.9, first_col_bold=True)
    add_callout(doc, "为什么要较真这些词", [
        "例如把“普通患者”理解成“普通号”，就可能错误地让挂普通医生号的人全排在专家号后面；把“优先”理解成“急诊重症优先”，也可能做出错误的医疗暗示。",
        "所以这些词在本项目中一律按上表的窄义使用；真实医院有自己的制度，本项目不声称适用于所有医院。",
    ], kind="sky")


def add_section_3(doc: Document) -> None:
    add_h1(doc, "3  原理一：先有身份，再有排队号")
    add_paragraph(doc, "把系统想象成一家有四个入口的候诊厅。患者先在登记台登记，拿到一个号码；人没到时只是“待签到”，来了签到后才走到对应入口。电脑始终知道两件事：**这个人是谁**，以及**他这一次拿的是什么号码**。")

    add_h2(doc, "3.1  两个开关，四种人")
    add_paragraph(doc, "原表其实把两个本来独立的问题叠在了一起：这个人要不要优先？这个人是不是回诊？像电灯的两个开关，各有开、关两种状态，组合起来就是四类。")
    rows = [
        ["1 开头", "优先初诊", "是", "否", "图中简写“优”", "80 岁以上或人工升级的非回诊者"],
        ["2 开头", "优先回诊", "是", "是", "“优回”", "同时有优先和回诊两个标记"],
        ["3 开头", "普通初诊", "否", "否", "“普”", "既不优先、也不是回诊"],
        ["4 开头", "回诊", "否", "是", "“回”", "不优先，但符合 24 小时回诊条件"],
    ]
    add_table(doc, ["号码首位", "类别", "优先？", "回诊？", "图中写法", "哪些人通常在这类"], rows,
              [1.7, 2.4, 1.25, 1.25, 2.1, 7.7], font_size=8.9, first_col_bold=True)
    add_paragraph(doc, "这四类不是按“病得重不重”排序，也只是排队的两个标签。挂起、召回、完成都不会改变患者的身份；唯一能改变类别的是人工改“是否优先”，以及挂号瞬间自动算好的两个标记。", size=9.8, color=MUTED)

    add_h2(doc, "3.2  四类各自起号：改级时号码怎样变")
    add_paragraph(doc, "把原表拿给老师确认后，**号码规则已经校正，上一版“全院共享一个后缀、保证永不重号”的方案作废。**现在恢复原表的四套类别号码，并补上撞号时的例外口径。")
    add_paragraph(doc, "先记住三条主线：**挂号时各类自己顺序发号；改级默认只换首位、保留后缀；只有目标号码正被其他活动就诊占用时，才在目标类别里顺延发一个全新的号。**")
    add_h3(doc, "第一步：正常挂号，各自顺序发号")
    add_bullet(doc, "优先初诊从 `1001` 起、优先回诊从 `2001` 起、普通初诊从 `3001` 起、普通回诊从 `4001` 起；**四类各有自己的计数器**，不再全院共用一个后缀。")
    add_bullet(doc, "新挂号属于哪一类，就取那一类当前的下一个新号，后缀从 `001` 递增。例如连续三个普通初诊挂号依次是 `3001、3002、3003`；这期间来了一个优先初诊，他拿的是 `1001`，不会占用普通类计数。")
    add_bullet(doc, "人工改级发出的特殊号码也会占用目标类别计数器，使该类以后自动挂号不会撞上它。例如优先初诊已发到 `1005`，下一次全新号就是 `1006`。")

    add_h3(doc, "第二步：改级不撞号，就换类别前缀、保留原后缀")
    add_paragraph(doc, "老师确认：普通患者 `3003` 升为优先，如果优先初诊的 `1003` **当前没有其他活动就诊在使用**，号码就变成 `1003`。同理，优先回诊 `2022` 降为普通回诊、且 `4022` 没被正在使用的挂号占用时，号码变成 `4022`。")
    add_paragraph(doc, "“后缀不变”是默认规则，不是任何情况下都必须如此。这里还要同时记住第 5 章的位置规则：改级者即使号码保留了 `003`，也不会按后缀插回优先队中间，而是进入优先主队的**改级追加区末尾**。号码像胸牌，队位另由排列规则决定。", size=10)

    add_h3(doc, "第三步：目标号码正被占用，才顺延发一个全新的号")
    add_callout(doc, "老师举的撞号例子，以及本项目获授权采用的发号办法", [
        "优先初诊当前已有人手持 `1001、1002、1003`，并且该类别已经发出到 `1005`（因此下一新号是 `1006`）。现在普通 `3003` 升级：目标形式 `1003` 正被原来的患者使用，不能把别人的号抢走，也不能让两个活动患者同号。",
        "系统保持原 `1003` 患者完全不动，给升级者在**优先初诊类别**取下一个全新号 `1006`；升级者排优先主队追加区末尾。若目标类别下一新号恰为 `1004`，就给 `1004`；不是固定加一。",
        "降级撞号同理：例如优先回诊 `2022` 降为普通回诊，而 `4022` 正被使用，就从普通回诊（4 开头）自己的计数器取下一个全新号，排普通主队追加区末尾。",
    ], kind="amber")
    add_bullet(doc, "**什么算占用：**有待签到、等候、准备、就诊中或已挂起等未完成挂号的人，正在持有这个完整号码（前缀和后缀都相同）就算占用。已经完成看诊的人不再占号。")
    add_bullet(doc, "**已完成者的旧号可作为“保留后缀”的目标：**如果原 `1003` 已完成、当前没有任何活动就诊使用 `1003`，普通 `3003` 升级时就可以正常变成 `1003`。所以历史记录里可能在不同时间出现不同人的同号；系统同时保存就诊 ID、姓名、时间和原号码，靠这些区分，不靠号码永远唯一。")
    add_bullet(doc, "**但顺延新号不回头捡旧号：**撞号时取的是目标类别自己的“下一个全新号”。各类计数器只增不减，本次演示重置后才回初态；虚拟时钟跨日不自动清零。这样可避免与历史或未来发出号冲突。")
    add_bullet(doc, "**旧号码在改级成功时释放。**例如 `3003` 升级后不再持有原号；如果新号是 `1006`，当前号码就是 `1006`。审计和界面同时标明“原号码 `3003` → 现号码 `1006`（目标号被占用，顺延）”，便于解释。超过 999 时后缀自然增加位数，不截断。")

    add_h3(doc, "把这五种情况放在一起看")
    rows = [
        ["挂普通初诊，前三人都普通初诊", "各自取下一号", "3001、3002、3003"],
        ["3003 升级，优先初诊 1003 当前无人使用", "保留后缀，换前缀", "3003 → 1003"],
        ["3003 升级，优先初诊 1003 正被使用，该类下一新号为 1006", "目标号占用，发新号；原 1003 不动", "3003 → 1006（标原3003）"],
        ["原 1003 已完成，现无活动就诊使用1003；3003升级", "当前不占用，可保留后缀", "3003 → 1003"],
        ["优先回诊 2022 降为普通回诊，普通回诊 4022 正被使用，该类下一新号为4023", "发新号；原4022不动", "2022 → 4023（标原2022）"],
    ]
    add_table(doc, ["情形", "怎样发号", "结果"], rows, [7.6, 4.2, 4.6], font_size=8.8)
    add_callout(doc, "改级发号只决定“胸前号码”，不决定站哪", [
        "无论改级后保留原后缀还是顺延新号，这个人作为人工改级者都进入目标主队的改级追加区，按改级发生先后排在正常交替区和之前改级者之后。详见 5.4、5.5 与 9.2。",
        "按老师说法，优先名额通常由普通人升级而来，所以撞号很少见；但 80 岁自动优先等正常挂号也可能生成 1 开头的号，“很少见”不是“永远不发生”。程序仍要为它给出确定结果。",
    ], kind="sky")

    add_h2(doc, "3.3  同一类里，谁排在前面？")
    add_paragraph(doc, "对于按正常规则进入交替区的同类患者，看**挂号先后**，也就是比本类后缀大小，不看谁先签到、也不看预约几点。原因是原表说“挂号的时候获取序号，签到后加入队列”。人工改级者另进追加区，不适用这条正常区排序。")
    add_callout(doc, "举例", [
        "同为普通初诊且都没被改级：A 先挂号拿到 `3005`，B 后挂号拿到 `3006`。B 早上 9:00 就签到，A 到 10:00 才签到。A、B 都入队以后，正常交替区里仍由 A 在前，因为 005 小于 006。",
        "签到只决定“是否已经进入活动池”。没签到的 `3004` 即使后缀更小，也不参与排队，直到他签到。",
    ], kind="teal")
    add_paragraph(doc, "**计划就诊时间**（原表叫“门诊时间”）只是显示患者预约了几点，不参与任何先后判定。系统另外记录患者第一次成为“就诊中”的实际时间，用来判断以后是否回诊；这两个时间不能混用。", size=9.8, color=MUTED)


def add_section_4(doc: Document) -> None:
    add_h1(doc, "4  原理二：电脑怎样拼出最终队列")
    add_paragraph(doc, "如果把最终队列想成一条长队，电脑的做法不是按号码大小排序，而是做交替穿插，像发牌一样：先给两类人轮流发位置，再把两条主队轮流发到最终队伍里。下面 4.1–4.3 先讲**没有任何人工改级**时的正常交替区；有人被手动改级后，还要在目标主队末尾接上“改级追加区”，见 4.4。")
    add_image(doc, ASSETS / "fig_process.png", 16.1, "图 1  一次排队的主流程与两个支路（示意图）")

    add_h2(doc, "4.1  第一步：看懂图中的四类来源池")
    add_paragraph(doc, "把原表中间和下方的彩色数字还原成完整号码。它们不是四张互不相关的表，而是同一批已签到者的四种分类视图：")
    rows = [
        ["优先初诊（1xxx）", "1013，1014，1015，1016", "四位都是优先、非回诊"],
        ["优先回诊（2xxx）", "2009，2010，2011，2012", "四位都同时优先且回诊"],
        ["普通初诊（3xxx）", "3005，3006，3007，3008", "四位都普通、非回诊"],
        ["回诊（4xxx）", "4001，4002，4003，4004", "四位都普通、回诊"],
    ]
    add_table(doc, ["来源类", "池中现有号码（从小到大）", "含义"], rows, [3.6, 7.5, 5.3], font_size=9.4)
    add_paragraph(doc, "原图把这些后缀简写成 `13、9、5、1` 等，是为了看清交错关系。按四类号码还原成完整形式，它们分别是 `1013、2009、3005、4001`。假设这些人都是按正常规则入队、没有被人工改级，就适用下面的交替。", size=9.8, color=MUTED)

    add_h2(doc, "4.2  第二步：每条主队里，两类人交替")
    add_numbered(doc, "①", "**优先主队 = 优先初诊与优先回诊交替，优先初诊先取。**从两类池中各从小到大取：先取 1013，再取 2009；再取 1014、2010……")
    add_code(doc, [
        "优先主队：1013 → 2009 → 1014 → 2010 → 1015 → 2011 → 1016 → 2012",
        "普通主队：3005 → 4001 → 3006 → 4002 → 3007 → 4003 → 3008 → 4004",
    ], size=9.2)
    add_numbered(doc, "②", "**普通主队 = 普通初诊与普通回诊交替，普通初诊先取。**注意“回诊”并不会因为后缀 001 比 005 小就排在普通初诊前面；总是初诊先起头。")
    add_numbered(doc, "③", "**最终队列 = 两条主队交替，优先主队先取。**先拿优先主队第一名 1013，再拿普通主队第一名 3005，再拿优先主队第二名 2009……")
    add_code(doc, [
        "1013 → 3005 → 2009 → 4001 → 1014 → 3006 → 2010 → 4002",
        "→ 1015 → 3007 → 2011 → 4003 → 1016 → 3008 → 2012 → 4004",
        "",
        "简写：优13 → 普5 → 优回9 → 回1 → 优14 → 普6 → 优回10 → 回2 → …",
    ], size=9.2)
    add_paragraph(doc, "把每三人看成一小段更容易发现规律：`优、普、优回、回` 循环出现。为什么不是把“优先回诊”全部放最前？因为“回诊”是插在初诊之间的，而优先主队和普通主队又必须轮流取人；按已确认的规则，第一格给优先初诊。", size=10)

    add_h2(doc, "4.3  第三步：某一类用完了怎么办")
    add_paragraph(doc, "原图只画了每类人数相等的情况，真实操作一定会出现“回诊的人比初诊多”或“优先队没人了”。已确认的补位规则是：**能取的组就继续取，缺的组不留空位，也不让整个队伍停住。**")
    add_h3(doc, "例 A：普通初诊只有两人，回诊有三人")
    add_paragraph(doc, "假设普通主队池中普通初诊按挂号是 A、B，回诊是 C、D、E。交替时先 A、C、B、D；初诊已经用完，剩下的 E 继续补上。普通主队顺序为：")
    add_code(doc, ["A → C → B → D → E"], size=9.4)
    add_h3(doc, "例 B：根本没有普通初诊，只有回诊")
    add_paragraph(doc, "初诊这一组为空，就连续取回诊，不强行插入不存在的初诊、不产生空白号位。若只有 C、D、E，则顺序就是 `C → D → E`。优先主队内“优先初诊／优先回诊”同理；最终合并时优先主队用完，普通主队其余的人连续补位；反过来也一样。")
    add_callout(doc, "这为什么不是简单排序", [
        "如果只按号码大小升序，4 开头的回诊永远不会插到 3 开头的普通初诊之间；如果只按“优先全在最前”，图里的普通初诊 3005 又不会排在优先回诊 2009 前面。",
        "最终顺序是**分类＋交替＋前两位冻结＋事件历史**共同决定的。所以实现时需要真正的排队规则内核，而不是给名单点一下排序按钮。",
    ], kind="amber")

    add_h2(doc, "4.4  改级追加区：正常交替之后才接尾巴")
    add_paragraph(doc, "老师对改级的补充是：**每次升级都加入优先队伍的末尾，每次降级都加入普通队伍的末尾。**已经与您确认，这不是只影响号码前缀，也不是只影响“撞号”的人。为了不让改级效果在下一次挂起或召回时被重算冲掉，每条主队实际由两段组成：")
    add_code(doc, [
        "优先主队 = [正常交替区：正常优先初诊、优先回诊交替] + [改级追加区]",
        "普通主队 = [正常交替区：正常普通初诊、回诊交替]     + [改级追加区]",
        "",
        "改级追加区内部顺序 = 被人工改级的先后（先改的在前，后改的在后）",
    ], size=9)
    add_bullet(doc, "**正常区：**按挂号取号、没有经过人工改级的活动患者，继续按 4.1–4.3 的四类来源和交替规则排。后来正常签到的 80 岁优先老人属于正常优先区，排在已经存在的改级追加区**之前**。")
    add_bullet(doc, "**改级追加区：**所有人工升级者按升级先后排到优先主队的追加区；所有人工降级者按降级先后排到普通主队的追加区。即使号码后缀较小或较大，都不靠后缀在追加区插队。")
    add_bullet(doc, "**举例：**优先主队正常交替区原有 `1013、2009、1014、2010`；甲先被升级，追加在最后；乙后升级，排在甲后面。后来又有正常签到的优先患者丙，丙在正常区按规则排，仍位于甲、乙所在的追加区之前。若此时再升级丁，丁接在乙之后。")
    add_bullet(doc, "**“优先主队末尾”不等于“最终队列绝对末尾”。**优先主队接好后，还要和普通主队交替合成最终队列；因此追加到优先主队末尾的人，最终可能处在普通队剩余人员之前或之后，由交错位置决定。")
    add_paragraph(doc, "挂起、召回或完成可能改变活动人员，但改级者的追加区身份和先后次序保留；召回后仍回追加区原次序。若改级者在队首窗口并已经就诊中或准备，本来就不允许再次改级。", size=9.6, color=MUTED)


def add_section_5(doc: Document) -> None:
    add_h1(doc, "5  原理三：时间、状态和“前两位保护”")
    add_paragraph(doc, "如果所有患者都站着不动、也没人迟到，前面那套交替就够了。真实操作会不断改变队伍：有人签到、有人暂时离开、有人被改优先、有人看完。下面五条决定队伍如何安全地动起来。")

    add_h2(doc, "5.1  六个状态与一本“能做什么”的账")
    rows = [
        ["待签到", "刚挂上号，人还没确认到", "挂完号自动进入；不参加排队", "可以签到；不能挂起、改级或完成"],
        ["就诊中", "排在第 1 位，正在看", "第一次成为最终队列第 1 位", "只可以点“完成当前”；不能挂起、改级"],
        ["准备", "排在第 2 位，下一位", "第一次成为最终队列第 2 位", "不能挂起、改级或直接完成"],
        ["等候", "排在第 3 位及以后", "已签到且未挂起", "可以挂起；可以人工改优先或恢复自动"],
        ["已挂起", "暂时离开活动队列", "由“等候”点挂起；保留资格和号码", "可以召回；不能改级或再次挂起"],
        ["已完成", "本次看诊已办结", "由第 1 位点“完成当前”", "只读；不能召回。可以再次挂号"],
    ]
    add_table(doc, ["状态", "白话", "怎样进入", "此时能做什么"], rows, [2.2, 4.3, 5.0, 4.9], font_size=8.9, first_col_bold=True)
    add_callout(doc, "状态不是工作人员手动挑选的", [
        "“就诊中／准备／等候”只看他在最终队列的位置：第 1、第 2、其余。正常操作不会把第 3 位直接标成就诊中。",
        "新人、挂起、改级、召回都受上方“能做什么”的限制，避免出现“正在看病的人突然被挂起”或“等候的人直接跳去完成”。",
    ], kind="sky")

    add_h2(doc, "5.2  谁不能往后挤：前两位冻结")
    add_paragraph(doc, "规则 4 说：第一位“就诊中”，第二位“准备”，后面再加不同等级的人也不能改变前两位的顺序。工程上把它叫**冻结窗口**：当前最前面的两个人像被放进玻璃罩，别人只能在他们后面找位置。")
    add_code(doc, [
        "操作前：  A   B   C   D   E   F",
        "状态：   就诊中 准备 等候 等候 等候 等候",
        "              └──── 冻结窗口 ────┘",
        "",
        "新签到一个高优先级 P：A、B 仍固定在前两位。",
        "重算其余人时，假设 P 在当前各池的重算中排最前，则：",
        "操作后：  A   B   P   C   D   E   F",
    ], size=9)
    add_bullet(doc, "这里的 P 只是一个新来的高优先级示例。新来者不会被直接硬塞到第 3 位；他会和其他未被冻结的人一起按规则重算，排到自己应得的名次。")
    add_bullet(doc, "如果原来只有 A 一个人，A 是就诊中；新来 P 后 A 仍第 1，P 参加其余名次重算成为第 2。只有队伍从空开始，第一个签到的人才会直接成为第 1 位。")
    add_bullet(doc, "冻结只保前两位。已经在第 3 位以后等候的人，**没有“先到就先终身占座”的保证**：后来但资格更高或属于回诊交替的人，可以按重算结果排到他前面。")

    add_h2(doc, "5.3  完成当前：像窗口一样向前滑一格")
    add_paragraph(doc, "“完成当前”是唯一让就诊中的人离开的正常操作。它不等同于“挂起”：完成表示本次看诊结束，之后只在已完成记录里；挂起只是暂时离开，之后还能召回。")
    add_code(doc, [
        "操作前： A(就诊中)   B(准备)   C(等候)   D(等候)   E(等候)",
        "点完成后：        B(就诊中)   C(准备)   D(等候)   E(等候)",
        "",
        "B 是从原来第二位直接接上的；C 是从原来第三位直接成为准备。",
        "新的冻结窗口是 B、C。只有 D、E…这些更后面的位置按当前各池重算。",
    ], size=9)
    add_bullet(doc, "如果原来只有 A，完成后队列为空。如果原来只有 A、B，完成后只剩 B 成为就诊中；以后新签到的人来竞争空出的第 2 位。")
    add_bullet(doc, "**为什么不让新来的和 C 重新竞争准备位？**访谈已选择“滑动窗口”：这样屏幕上原本写着“准备”的人不会在医生刚点完成时被一位新来的高优先级突然顶掉，队伍稳定、可预期。")
    add_bullet(doc, "当某人第一次成为第 1 位时，系统自动把当前虚拟时间记为该次就诊的实际开始时间（只记一次），不需要另点“开始接诊”。这个时间以后用来判断回诊。")

    add_h2(doc, "5.4  挂起重算尾部；改级进入追加区")
    add_paragraph(doc, "当工作人员挂起一位仍在等候的人时，前两位玻璃罩不动；其余**正常交替区**参与者在各自类别池里重新排。由于交替总是从“未冻结的人里初诊先”开始，某一个类别少一人后，可能会改变未冻结的正常区人员彼此先后。这是已经确认的规则。人工改级则不同：改级者会离开原位置，按发生先后进入目标主队的改级追加区末尾。")
    add_callout(doc, "普通主队正常区的例子（前两位是其他人、涉及者都没被改级）", [
        "原来普通主队的可见顺序：`普5、回1、普6、回2、普7…`。",
        "现在把仍在等候的普5挂起。普通初诊池还剩普6、普7…，回诊池仍有回1、回2…。重新从普通初诊起头，可能得到 `普6、回1、普7、回2…`。",
        "回1和普6本身都没被操作，但相对先后变了。这不是程序出错，也不是又按签到时间排，而是正常交替区“尾部按当前各池完整重算”的直接结果。",
    ], kind="amber")
    rows = [
        ["签到", "保留原前两位；新签到者进入正常区，尾部按规则重算，可能从第 3 位起提前", "待签到 → 等候；若原来不足两人，也可能直接成为准备或就诊中", "不改号码、不改资格；不改变既有改级追加区次序"],
        ["挂起", "仅等候者；保留原前两位，尾部不再含此人；他若在追加区，其追加先后保留", "等候 → 已挂起；原位置不补“占位”，后面人向前填", "保留号码、类别、原签到、资格；保留追加区标记和次序"],
        ["召回", "仅已挂起者；保留现有前两位，再按原来的正常区或追加区身份归位", "已挂起 → 等候；若原来不足两人也可能直接进前两位", "不重算年龄／回诊；不改当前号码和人工覆盖；追加区按原次序"],
        ["人工改级／恢复自动", "仅等候者；退出原位置，排到目标主队追加区末尾，取得新的改级次序；原前两位不动。另按 3.2 决定保留后缀或顺延新号", "仍是等候；当前类别前缀必变，后缀可能保留或换新", "回诊不变；必填原因；记原号→新号、改级方向、追加次序"],
        ["完成当前", "仅第 1 位；旧第 2 位直接就诊中、旧第 3 位直接准备，新窗口后重算", "就诊中 → 已完成并离开", "记录完成时间；历史保留用于再次挂号"],
    ]
    add_table(doc, ["动作", "对前两位和尾部做什么", "状态怎样变", "保留什么／记什么"], rows, [2.1, 5.9, 4.1, 4.3], font_size=8.7, first_col_bold=True)

    add_h2(doc, "5.5  手动升级、降级、恢复自动")
    add_paragraph(doc, "人工只改一个开关：**是否优先**。回诊是历史事实和规则算出的，不允许工作人员手动加一个“回诊”标签。因此可转换的是普通初诊与优先初诊、普通回诊与优先回诊这两对，不能把 `3003` 改成 `2003`。号码按 3.2 的规则变：不撞号时 `3003→1003`、`4005→2005`；撞号时在目标类别顺延全新号。")
    rows = [
        ["未满 80，自动普通", "仍自动普通", "“升为优先”", "人工优先；进入优先主队追加区；前缀 3→1（或回诊 4→2）"],
        ["未满 80，自动普通", "人工升为优先", "“降为普通”或“恢复自动”", "回自动普通；前缀 1→3（或 2→4）"],
        ["已满 80，自动优先", "仍自动优先", "“降为普通”", "人工普通，覆盖年龄规则；进入普通主队追加区；前缀 1→3（或 2→4）"],
        ["已满 80，自动优先", "人工降为普通", "“升为优先”或“恢复自动”", "回自动优先；前缀 3→1（或 2→4）"],
    ]
    add_table(doc, ["挂号时自动结果", "操作前状态", "允许的人工动作", "操作后结果"], rows, [3.4, 3.1, 4.3, 5.6], font_size=8.9, first_col_bold=True)
    add_bullet(doc, "只有“等候”状态能被改级。待签到还没入队，准备和就诊中已经是受保护的前两位，已挂起不参加活动队列，这些都不允许改。")
    add_bullet(doc, "**每一次真正改变优先结果的改级都追加到目标主队末尾。**升级者去优先主队追加区，按升级发生先后排队；降级者去普通主队追加区，按降级发生先后排队。不是按号码后缀插回中间，也不会在下次无关操作时恢复原位。")
    add_bullet(doc, "“恢复自动”若使优先状态改变（例如人工优先者恢复成未满80的普通，或人工普通者恢复成满80的优先），同样视为一次对应的降级或升级：按号码规则换号，并追加到目标主队末尾，记录原因。")
    add_bullet(doc, "整个人工操作是一个有记录的覆盖：优先开关最终值优先听人工；之后可点“恢复自动”清除覆盖，回到只看年龄的判定。")
    add_bullet(doc, "**必须填写原因。**可从常用原因中选择，也可输入自己的原因；原因不能为空。系统同时记下操作员姓名、虚拟时间和操作前后值。其他常规操作只自动留流水，不要求每次解释原因。")
    add_bullet(doc, "例如：79 岁普通患者未被人工改过，只能升级，不能“降级”到普通，因为他本来就普通。若 `3003` 升级时 `1003` 空闲就变 `1003`，被占用就按 3.2 顺延新号；无论哪种，都排优先主队追加区末尾。80 岁老人自动优先，可以被人工降级，但原因、原号和新号会留在流水里。")

    add_h2(doc, "5.6  两条自动规则的边界")
    add_h3(doc, "规则 A：挂号当天已满 80 周岁，自动优先")
    add_paragraph(doc, "注意是“满周岁”，不是“看起来像 80 岁”，也不是只看年份。系统保存患者出生日期，在本次挂号时用虚拟日期计算年龄。")
    add_table(doc, ["示例", "出生日期", "挂号虚拟日期", "是否满 80 周岁", "自动优先？"], [
        ["A", "1946-12-21", "2026-12-21", "刚满 80 岁", "是"],
        ["B", "1946-12-22", "2026-12-21", "还差一天满 80", "否"],
        ["C", "1946-12-20", "2026-12-21", "80 岁零 1 天", "是"],
        ["D", "1947-01-01", "2026-12-21", "79 岁", "否"],
    ], [1.4, 3.6, 3.6, 4.0, 3.8], font_size=9.1)
    add_paragraph(doc, "统一用 Asia/Shanghai 时区。80 岁整算“以上”，79 岁不算。这里只决定排队资格，不构成医疗紧急程度判断。", size=9.6, color=MUTED)

    add_h3(doc, "规则 B：本次挂号前 24 小时内，有过实际接诊记录，自动回诊")
    add_paragraph(doc, "设本次挂号时间为 `T`。系统翻看同一位患者过去的就诊记录：只看**实际开始接诊时间**（第一次成为就诊中时记下）落在半开区间 `[T−24小时, T)` 的记录。")
    add_code(doc, [
        "不计入 ←────── 24 小时窗口 ──────→ 不计入",
        "… 12-20 09:59:59 │ 12-20 10:00:00 ══════ 12-21 10:00:00 │ 未来",
        "     太早，不算   │ T−24h 整，算在内           T 为本次挂号，本身不算",
    ], size=9)
    add_bullet(doc, "**具体例子：**虚拟时间 `2026-12-21 10:00:00` 挂本次号。上一次实际开始接诊是 `2026-12-20 10:00:00`，正好 24 小时，算回诊；若是 `2026-12-20 09:59:59`，已经超过 24 小时，不算。")
    add_bullet(doc, "**只预约、只挂号但从未接诊的记录不算；取消、未到的记录不算；未来预约不算；本次挂号自己不能证明自己是回诊。**")
    add_bullet(doc, "**多个历史记录只要其中一个满足即可。**若这位患者同时也满 80 岁或已被人工设为优先，他的回诊结果仍为是，类别便落在 2 开头（优先回诊）；否则落在 4 开头。")
    add_bullet(doc, "**只在挂号取号那一刻判定。**之后签到、快进时间、挂起、召回或人工改优先，都不会重新判回诊。即使签到已经超过原来那个 24 小时窗口，已经在挂号时获得的回诊标记仍保留。")
    add_callout(doc, "怎样在演示中亲手看到自动回诊", [
        "让同一位患者先走完一次流程：签到、成为就诊中、点完成。然后在虚拟时间还没走过 24 小时之前，用同一个患者再次挂号。",
        "因为上一次实际开始接诊时间就在刚才，新挂号会自动带“回诊”标记，号码以 4 或 2 开头。把虚拟时间快进超过 24 小时再挂，则不再自动回诊。",
    ], kind="teal")

    add_h2(doc, "5.7  虚拟时钟、实际时间和操作留痕")
    add_paragraph(doc, "演示最怕“等 24 小时才能看到结果”。所以系统不读取电脑真实时间做规则，而用一个可设置的虚拟时钟。屏幕顶部能看见当前模拟日期时间，并能向前快进；以后所有“挂号时间、签到时间、实际开始、完成时间、审计时间”都从这里取。")
    add_paragraph(doc, "快进时间本身不会重新计算任何人的既有资格，它只让之后的动作使用新的“现在”。所以您可以先挂号拿到资格，再快进到很晚后签到；资格不倒退，记录时间会如实显示较晚。", size=10)


def add_section_6(doc: Document) -> None:
    add_h1(doc, "6  使用者会看到和操作什么")
    add_paragraph(doc, "界面做成一个**可操作的规则工作台**，不是只能观看的动画。首页把“哪些人还没签到、各池有哪些人、最终谁先谁后、谁被挂起、刚才做了什么”放在同一屏，任何人都能点一下、马上看到结果。")
    add_image(doc, ASSETS / "fig_wireframe.png", 17.0, "图 2  工作台示意：信息分组和操作入口（不是最终像素稿）")
    add_paragraph(doc, "图中的姓名、号码与位置是为说明版式而拼的示意，不保证那一瞬间符合完整排序；实现时所有显示值都由规则实时算出。", size=9.4, color=MUTED, align=WD_ALIGN_PARAGRAPH.CENTER)

    add_h2(doc, "6.1  每一块区域是做什么的")
    rows = [
        ["顶部工具条", "看虚拟时间，设置或快进；填操作员姓名；载入示例、重置", "演示者"],
        ["待签到", "已挂号还没到的人；显示本次号码、自动判定依据；点签到才入场", "签到按钮；新患者挂号"],
        ["四类来源池／分类统计", "按四位号码前缀把活动患者分开看；是最终队列同一批人的分类视图", "只读展示，点开某人可看依据；操作入口可在最终队列"],
        ["最终队列", "从第 1 位起显示位次、类别、完整号码、姓名、状态、可用按钮；人工改级的人另标“改级追加”，能看出他属于哪条主队的追加区", "完成当前、挂起、召回、升级、降级、恢复自动；不能做的显示为不可用"],
        ["已挂起", "暂时离开的人，保留当前号码、资格，以及原追加区身份和次序", "召回"],
        ["已完成", "本次已办结记录；可再次为同一位患者挂号", "选人再次挂号"],
        ["操作流水", "成功改变状态的操作记录，人工改级含必选原因", "按时间或患者查看；只读"],
        ["提示区", "挂号后解释为何优先／回诊；拒绝操作时说明为什么不能做", "自动反馈，不需要用户猜"],
    ]
    add_table(doc, ["区域", "放什么", "能做什么"], rows, [3.1, 8.0, 5.3], font_size=8.9, first_col_bold=True)
    add_paragraph(doc, "颜色只是辅助：优先、回诊、状态除了底色或小徽章，还会写明“优先”“回诊”“就诊中”等文字；色觉不敏感的人也能靠文字辨认。界面以桌面浏览器常见宽度为主，不要求做成手机原生 App。", size=9.6, color=MUTED)

    add_h2(doc, "6.2  一次完整的上手过程")
    add_numbered(doc, "步骤 1", "打开本地页面，顶部显示虚拟时间。第一次启动或点“载入图中示例”后，看见已有演示患者和号码；也可点“新患者挂号”自己填姓名、性别、出生日期、患者 ID 和计划就诊时间。")
    add_numbered(doc, "步骤 2", "新挂号立即得到一个待签到的完整号码，同时页面用一句白话说明依据，例如“已满 80 周岁，自动优先”或“近 24 小时有实际接诊，自动回诊”。此时不参与排队。")
    add_numbered(doc, "步骤 3", "点某人的“签到”。他从待签到消失，进入四类池和最终队列；若他是第一个入场者，会直接成为第 1 位“就诊中”。若同时已有前两位，他在后面按规则找位置。")
    add_numbered(doc, "步骤 4", "找一位排在第三位及以后、状态为“等候”的人，点“升为优先”或“降为普通”。弹窗要求选或填原因。确认后：目标号码空着就换前缀保后缀；目标号码被占用就提示“撞号，已顺延为新号”，原持有人不动；本人排到目标主队追加区末尾，操作流水记下原号、新号和原因。点“恢复自动”也按同样规则处理。")
    add_numbered(doc, "步骤 5", "对另一位“等候”者点“挂起”。他离开最终队列，出现在已挂起，号码不变；之后点“召回”，重新参加排队。试试对“准备”或“就诊中”点挂起：按钮应不可用或明确拒绝。")
    add_numbered(doc, "步骤 6", "点第 1 位的“完成当前”。他进入已完成；原第 2 位直接变就诊中，原第 3 位直接变准备。再为已完成的那位患者在 24 小时内挂一次新号，观察新号码自动带“回诊”标记。")
    add_numbered(doc, "步骤 7", "用虚拟时钟向前快进超过 24 小时，再为同一位患者挂号，此时不应自动回诊。关闭程序、重新打开，之前的患者、队列、时钟和操作流水仍在；确认不需要后，才用“重置演示数据”恢复空白或初始演示状态。")

    add_h2(doc, "6.3  出错也不会悄悄改队")
    add_paragraph(doc, "演示系统要让人敢于乱点，关键在于错误操作必须“什么都不改变”，并清楚说明。例如：")
    rows = [
        ["同一位患者已有未完成挂号，又点新挂号", "拒绝，提示“该患者已有活动挂号”；不新增记录、不占用或顺延任何号码"],
        ["想挂起或改级“准备”“就诊中”", "对应按钮不可用，或服务端拒绝；队列不变、不写成功流水"],
        ["人工改级没有选原因", "提示必须填写；没有保存，号码、队列、审计都不变"],
        ["队列为空时点完成", "提示当前没有就诊中患者；不报错崩溃"],
        ["双击按钮、网络稍慢时重复提交", "服务端一次只处理一个改变动作并做状态校验；第一次成功后第二次按新状态判断，不能重复扣号或重复改级"],
        ["载入示例或重置前未确认", "先弹出确认说明会替换／清空什么；取消即完全不改"],
    ]
    add_table(doc, ["尝试的动作", "系统应有反应"], rows, [6.5, 9.9], font_size=9.0)


def add_section_7(doc: Document) -> None:
    add_h1(doc, "7  实施方案：Java 与浏览器各做什么")
    add_paragraph(doc, "这一章开始回答“准备怎么做”。先给外行一个比喻：**Java 是后台的调度员和账本管理员，浏览器是窗口的显示屏和按钮面板。**您在浏览器里点的每一个动作，都会交给 Java 检查、计算、记录，成功后才更新屏幕。")
    add_image(doc, ASSETS / "fig_architecture.png", 16.0, "图 3  系统分层架构：浏览器工作台 → Java 本地服务 → 本机数据文件")

    add_h2(doc, "7.1  四个部件各管什么")
    rows = [
        ["浏览器工作台", "把信息排成好懂的页面，接收点击和输入，展示返回的结果。", "不单独决定谁先；不把关键规则只写在网页脚本里。页面重新打开，以后台保存的状态为准。"],
        ["HTTP 接口层", "本机页面和 Java 服务之间的“收发室”。接收请求，检查字段是否缺、格式对不对，再交给应用服务。", "只监听本机，不给外网使用；错误统一返回可理解的提示。"],
        ["应用服务层", "一次完整动作的总调度：先看现在是什么状态、这个人能不能做、填写是否齐全；调规则算新状态；记流水；保存；才回复成功。", "所有修改状态的操作都要经过这里；任何一步不通过，旧状态保持原样。"],
        ["规则内核", "纯 Java 的“业务脑”：年龄和 24h 判定、四类发号与撞号顺延、正常交替区、改级追加区、冻结前两位、重算和滑动。", "尽量不依赖网页或文件；同样的输入和事件总能得到同样的结果，方便自动测试。"],
        ["虚拟时钟", "给业务提供统一的模拟日期时间，支持设置和快进。", "记录时间与边界判定用同一个时钟；测试可以注入明确时间点。"],
        ["本机数据文件", "保存时钟、患者、就诊、最终队列顺序、审计流水等。", "关闭重开仍在；先完整写临时文件再替换正式文件，避免写一半损坏旧数据。"],
    ]
    add_table(doc, ["部件", "职责", "边界与原因"], rows, [2.5, 7.4, 6.5], font_size=8.8, first_col_bold=True)

    add_h2(doc, "7.2  为什么选 Java 17 后台＋本地浏览器")
    rows = [
        ["**采用：Java 17 后台＋浏览器页面**", "规则全由 Java 计算；浏览器显示丰富的队列、颜色、按钮、弹窗；本机已有 Java 17.0.10。", "需要维护前端页面与接口，但逻辑可独立测试；视觉更易懂，符合本次演示目标。"],
        ["备选：纯 Java Swing 桌面", "一个桌面窗口程序，全部界面也用 Java。", "不用浏览器，但排版、动画、可读性要花更多力气，界面自动化测试也较笨重；本次不选。"],
        ["备选：Spring Boot 企业框架", "使用 Java 大型 Web 工程结构和依赖注入。", "适合大系统，但依赖与启动更重；本次只需本机小演示，不选企业框架和数据库。"],
    ]
    add_table(doc, ["路线", "怎么做", "取舍"], rows, [3.8, 5.6, 7.0], font_size=8.8)
    add_paragraph(doc, "**运行依赖尽量小：**后台使用 JDK 自带的本地 HTTP 服务，页面使用原生 HTML／CSS／JavaScript，不引入 Spring、数据库、前端构建框架。测试使用 JUnit 等开发期工具；若本机没有 Maven／Gradle，将把所需工具放在本项目的工具目录或用脚本调用 JDK，不往 C 盘系统位置安装，不改系统环境变量。", size=9.8)
    add_callout(doc, "这不是生产级医院服务器", [
        "JDK 自带 HTTP 服务适合本机演示，不具备面向公网医院系统所需的高可用、集群、统一身份认证等能力。若未来转真实使用，需要重新做技术选型和医院审批，不能直接把这个演示服务接到公网。",
    ], kind="amber")

    add_h2(doc, "7.3  点一次“升为优先”，后台按什么顺序工作")
    add_numbered(doc, "①", "浏览器收到点击，弹出原因输入框，确认非空后把“给哪次就诊改、改成什么、谁操作、原因”发给本机 Java 服务。浏览器不能自己直接改颜色或号码假装成功。")
    add_numbered(doc, "②", "Java 的 HTTP 接口层检查请求形状：必要字段是否齐全、号码格式和长度是否合理。随后进入一次串行受保护的处理，防止两个人同时点击改乱同一份状态。")
    add_numbered(doc, "③", "应用服务查看这位患者：必须是已签到活动、当前状态为“等候”、类别确有变化、原因非空。失败就返回原因，什么都不保存。")
    add_numbered(doc, "④", "规则内核复制一份当前状态：查目标号码是否正被其他活动就诊占用；空闲则换前缀保后缀，占用则取目标类别下一个全新号。将此人移入目标主队追加区末尾并记新的追加次序；保持原前两位，重算正常区其余尾部。同时生成待写审计，记录原号、新号、是否撞号顺延及前后位置。")
    add_numbered(doc, "⑤", "校验新状态仍满足不变量，例如队列没有重复、仍含全部活动未挂起者、前两位没被换掉。然后把新状态和审计一起保存；保存失败则本次操作不算成功，不向用户报成功。")
    add_numbered(doc, "⑥", "保存成功后接口返回新的完整状态或视图数据；浏览器用最新数据重画队列、四类池和操作流水。即使页面稍后刷新，也从已保存的状态显示同样结果。")

    add_h2(doc, "7.4  计划提供的本地接口（给开发看）")
    rows = [
        ["GET /api/state", "取当前完整视图：时钟、患者、待签到、四类池、最终队列、挂起、已完成、流水、可用操作"],
        ["POST /api/patients", "新建演示患者（姓名、性别、出生日期、患者 ID 等），仅用于演示资料"],
        ["POST /api/registrations", "为患者挂号取号：在本类别计数器取下一新号、判定自动资格；选择计划就诊时间；拒绝重复活动挂号"],
        ["POST /api/visits/{id}/checkin", "待签到者签到进入活动池，重算尾部"],
        ["POST /api/visits/{id}/suspend", "等候者挂起"],
        ["POST /api/visits/{id}/recall", "已挂起者召回"],
        ["POST /api/visits/{id}/priority", "人工改优先或恢复自动：动作＋非空原因＋操作员；仅等候者；返回原号、现号、是否撞号顺延、新追加次序"],
        ["POST /api/queue/complete", "完成当前第 1 位，滑动窗口"],
        ["POST /api/clock", "设置或快进虚拟时间"],
        ["POST /api/demo/sample｜/api/demo/reset", "载入图中规范示例｜经确认后重置演示数据"],
    ]
    add_table(doc, ["本地接口（计划）", "作用"], rows, [6.2, 10.2], font_size=8.6)
    add_paragraph(doc, "上表是接口职责的规划，不是已经写完的接口。最终路径名、请求格式和错误码会在实现时写入 README，并用自动测试锁定。", size=9.3, color=MUTED)


def add_section_8(doc: Document) -> None:
    add_h1(doc, "8  数据怎么记：系统需要记住哪些事实")
    add_paragraph(doc, "可以把数据分成“人物档案、每次就诊、当前队列顺序、操作账本”四本账。人物档案跟着人走；每次挂号生成一条独立的就诊记录；同一人完成后再次挂号是新的记录，不是把旧记录改回去。")

    add_h2(doc, "8.1  四类主要数据")
    rows = [
        ["患者档案 Patient", "患者 ID、姓名、性别、出生日期", "出生日期用来在每次挂号时准确算年龄；同一个患者完成一次后再次挂号，仍用同一身份"],
        ["就诊记录 Visit／Registration", "属于哪位患者；本次挂号时间、计划就诊时间；当前完整号码、最初号码；自动优先、人工覆盖、自动回诊；所在区 NORMAL／APPENDED 及追加次序；签到／挂起／实际开始／完成时间", "一次挂号一条；后缀可能因撞号顺延而改变，原号也要留；追加区身份用于防止重算把人放回中间"],
        ["队列顺序 queueOrder", "当前最终队列的活动就诊 ID，从第 1 位到末位的有序数组", "不仅存四类池，还要存已经排定的顺序；否则刷新后可能把前两位冻结或改级追加历史丢掉"],
        ["审计条目 AuditEntry", "时间、操作员、动作、患者／就诊、关键前后值、人工原因", "追加式记录；用于回答“谁何时把谁从什么改成什么、为什么”"],
        ["应用状态 AppState", "时钟、四类各自的下一新号计数器、下一个改级次序号、上述各表、格式版本", "一次操作作为整体保存；重新加载时恢复同一状态"],
    ]
    add_table(doc, ["数据", "主要字段（白话）", "为什么这样设计"], rows, [3.0, 6.5, 6.9], font_size=8.7, first_col_bold=True)

    add_h2(doc, "8.2  一条就诊记录里最容易混的时间")
    rows = [
        ["registeredAt 挂号时间", "创建本次挂号、取得号码的虚拟时刻", "用于显示、决定自动资格的时间基准"],
        ["plannedAt 计划就诊时间", "原表“门诊时间”的含义：预约／计划几点来", "只显示，不决定同类先后，也不用于回诊"],
        ["checkedInAt 签到时间", "确认到场、进入活动池的虚拟时刻", "用于记录，不决定同类挂号顺序"],
        ["actualStartAt 实际开始接诊时间", "第一次成为最终队列第 1 位“就诊中”的时刻，只记第一次", "以后挂号是否自动回诊，看历史记录的这个时间"],
        ["suspendedAt／completedAt", "最近被挂起、或最终完成的时刻", "用于状态解释、历史记录与审计"],
    ]
    add_table(doc, ["字段（开发名）", "在本系统里的精确含义", "用途"], rows, [4.1, 7.4, 4.9], font_size=8.9, first_col_bold=True)

    add_h2(doc, "8.3  优先标记的三层：自动、人工覆盖、最终结果")
    add_code(doc, [
        "挂号时自动结果 autoPriority = (挂号当天已满80周岁)",
        "人工覆盖 manualPriority = 空（不覆盖） / 人工优先 / 人工普通",
        "最终是否优先 effective = manualPriority 非空 ? manualPriority : autoPriority",
        "",
        "例：79岁 -> auto=false，人工升为优先 -> manual=true -> effective=true",
        "    80岁 -> auto=true，人工降为普通 -> manual=false -> effective=false",
        "    恢复自动 -> manual=空 -> effective 再听 auto",
    ], size=9)
    add_paragraph(doc, "回诊只有自动结果，没有人工覆盖字段。最终类别前缀由 effective 是否优先和 autoReturn 是否回诊共同决定：优先且非回诊→1，优先且回诊→2，非优先且非回诊→3，非优先且回诊→4。改级时后缀先尝试保留；只有目标完整号码正被其他活动就诊占用，才从目标类别的新号计数器顺延，并推进计数器。因此要分别保存“最初号码”“当前号码”，不能假设二者永远相同。")
    add_paragraph(doc, "每次人工改级还给就诊设置：`zone`（正常／属于哪条主队的追加区）和 `appendSeq`（全局递增的改级次序，只有进入追加区才有）。挂起不清除这两个值；召回后仍按原追加身份回去。正常区患者没有追加标记，按类别和后缀参加交替。")

    add_h2(doc, "8.4  为什么必须保存 queueOrder，而不是每次从四类池重算")
    add_paragraph(doc, "假如系统只保存四类池和每个人的资格，每次打开页面都按标准规则从零算，就会出现问题：原本第一位普通医生正在看、第二位普通患者已经准备，这时新来一位优先患者。规则要求原前两位不能被挤掉，所以屏幕顺序是 `原A、原B、新P…`；但从未冻结的标准规则重算，新 P 可能排到最前。")
    add_paragraph(doc, "所以“当前最终顺序”本身是系统必须记住的事实，它是操作历史的结果，不只是当前各池的数学函数。保存后重新打开，仍保持原前两位受保护；之后的动作也从这个已存顺序继续滑动。规则内核只负责在事件发生时重算未被保护的部分。")
    add_paragraph(doc, "**同理，人工改级的追加区身份和先后也必须单独保存。**四类池只说明每个人当前号码的类别，不能说明他是正常交替入队，还是后来被人工改级追加到末尾；仅靠重新按号码排序会丢掉老师要求的“改级排最后、以后仍保留追加次序”。")

    add_h2(doc, "8.5  自动保存与重新加载")
    add_bullet(doc, "**保存时机：**每个成功改变状态的请求结束时保存一次；只打开页面看图不改变业务数据，不需要写成新事件。")
    add_bullet(doc, "**原子写：**先把完整新状态写到同目录临时文件并确认写完，再替换正式文件；保留上一次可用副本。这样中途断电或进程被杀，不会只剩半份文件。加载失败时报告错误并保留原文件，不假装恢复成功。")
    add_bullet(doc, "**存哪里：**项目运行数据目录中的本机文件；具体文件名和格式是实现细节。它只包含虚构演示资料和操作流水，不是医疗数据库。")
    add_bullet(doc, "**重置与示例：**都是明确的业务动作，要留审计或至少显示已执行；重置前在界面二次确认。重置会清空旧演示记录并恢复初始时钟和流水，不等同于关闭页面。")


def add_section_9(doc: Document) -> None:
    add_h1(doc, "9  规则内核怎样写才不容易错")
    add_paragraph(doc, "开发者可以把规则内核做成一个不依赖网页和文件的 Java 模块：给它当前状态和一个动作，它返回新状态或明确的拒绝原因。网页只是一个调用者。下面的伪代码用中文描述思路，不是已经写好的实现。")

    add_h2(doc, "9.1  先分“正常区”和“改级追加区”，再交替")
    add_code(doc, [
        "函数 交替(A组, B组):",
        "    A、B 已分别排好序",
        "    i ← 0; j ← 0; 结果 ← 空列表",
        "    当 i < A组人数 或 j < B组人数:",
        "        如果 i < A组人数: 结果加入 A组[i]; i ← i + 1",
        "        如果 j < B组人数: 结果加入 B组[j]; j ← j + 1",
        "    返回 结果",
        "",
        "函数 主队顺序(正常初诊池, 正常回诊池, 该主队的追加区):",
        "    正常区 = 交替(按后缀升序的 正常初诊池, 正常回诊池)",
        "    追加区 = 该主队所有追加患者，按 appendSeq 升序",
        "    返回 正常区 + 追加区",
        "",
        "优先主队 = 主队顺序(正常优先初诊池, 正常优先回诊池, 优先追加区)",
        "普通主队 = 主队顺序(正常普通初诊池, 正常普通回诊池, 普通追加区)",
        "标准顺序 = 交替(优先主队, 普通主队)   // 仍先取优先主队一位",
    ], size=9)
    add_paragraph(doc, "“正常池”只放没被人为改级、按原类别入队的活动患者；改级者不再属于正常交替池，只在自己的追加区里。交替函数总是先尝试取 A 一位再取 B；某组用完只剩另一组补上。所以即使优先主队暂时没有正常区患者，只有追加区的人，也能按追加先后成队。", size=10)

    add_h2(doc, "9.2  改级时怎样发号、怎样改位置")
    add_code(doc, [
        "改级的一步事务（仅在患者当前为“等候”且优先结果真的改变时）：",
        "    目标前缀 = 改后是否优先、是否回诊 决定：1 / 2 / 3 / 4",
        "    目标主队 = 目标前缀为1或2 ? 优先主队 : 普通主队",
        "    目标后缀 = 患者当前后缀（默认保留）",
        "    候选完整号 = 目标前缀 + 目标后缀",
        "    若 其他活动未完成就诊正持有候选完整号:",
        "        新后缀 = 该目标前缀类别的 nextFresh 计数器",
        "        候选完整号 = 目标前缀 + 新后缀",
        "        标记 ticketChangedByCollision = true",
        "    其他情况：保留后缀，ticketChangedByCollision = false",
        "    nextFresh[目标前缀] = max(nextFresh[目标前缀], 新后缀 + 1)",
        "",
        "    记原号码、新号码；更新当前号码并释放旧号；写人工覆盖与原因",
        "    把患者的追加归属设为目标主队，appendSeq = 全局改级次序号并 +1",
        "    保留操作前最终队列前 min(2, 原人数) 位不动，其余调用标准顺序重排",
    ], size=9)
    add_paragraph(doc, "这里的“占用”只查其他未完成挂号当前持有的完整号码，包括待签到、等候、准备、就诊中、已挂起；已完成不算占用。nextFresh 是每个类别独立、只增不减的计数器：正常挂号、保留后缀的特殊发号、撞号顺延都更新它，使它至少大于该类已出现的最大后缀；重置演示才恢复初值。", size=9.8)

    add_h2(doc, "9.3  尾部重算与完成滑动")
    add_code(doc, [
        "函数 重算其余(当前状态, 保留者列表):",
        "    候选 = 当前已签到、未挂起、未完成、且不在保留者中的人",
        "    正常候选按有效类别进四类正常池，每池后缀升序",
        "    追加候选仍保留自己原来的追加主队和 appendSeq，不因本次重算转正",
        "    新队列 = 保留者（原顺序） + 标准顺序(正常候选, 追加候选)",
        "    只给新队列第1位：若从未记过实际开始时间，则记当前虚拟时间",
        "    返回 新队列",
        "",
        "签到 / 召回 / 挂起等候者：",
        "    保留者 = 操作前最终队列前 min(2, 原人数) 位",
        "    校验成功后改活动状态；召回者按原正常/追加身份归位",
        "    调用 重算其余",
        "",
        "完成当前:",
        "    若最终队列为空 -> 拒绝",
        "    第一位 = 最终队列[0]；标记已完成并记 completedAt",
        "    保留者 = 原队列第2位、原第3位（有多少取多少，限两位）",
        "    原第2位现在成为新第1位 -> 若缺实际开始时间则记当前虚拟时间",
        "    新队列 = 保留者 + 按9.1排出的其余候选人",
        "    注意：原第3位直接保留为新第2位，不和新来者重新竞争",
    ], size=9)
    add_paragraph(doc, "改级也遵循同一冻结原则：原来的前两位不动；由于只有“等候”（第3位以后）能被改级，被改的人一定不在冻结窗口。若他原先在追加区，改级会取得新的 appendSeq 并去新目标追加区末尾；若他原先在正常区，则离开正常池，原所属类别的正常交替可能像少了一个人那样重排。", size=9.8)

    add_h2(doc, "9.4  建议的内部检查条件")
    add_bullet(doc, "**当前活动号码不能重复：**未完成的活动就诊中，不允许两个不同就诊同时持有同一完整号码。历史已完成挂号可曾使用相同号码；审计含就诊 ID，不能拿号码字符串当唯一键。")
    add_bullet(doc, "**计数器不能倒退：**四类 nextFresh 至少大于该类历史上已发过的最大后缀；改级保留后缀时若后缀大于等于原计数器，也必须推进计数器。否则将来自动挂号会与手工保留的号相撞。")
    add_bullet(doc, "最终队列恰好包含全部“已签到、未完成、未挂起”的就诊，不多不少；状态由索引唯一决定：0 就诊中、1 准备、其余等候。")
    add_bullet(doc, "同一患者最多只有一条未办结就诊；已完成记录可有多条，并按实际开始时间供以后查找。")
    add_bullet(doc, "每个进入追加区的患者都有目标主队归属和唯一 appendSeq；正常区患者没有追加标记。挂起、召回、完成、重新加载都不能随意丢掉这两个字段。四类池是分类视图，不是实际顺序的唯一真相。")
    add_bullet(doc, "任何改变动作先校验后修改；最好在状态副本上计算，全部通过再替换并保存。异常或保存失败不能留下内存已改、磁盘没改的“半成功”。")
    add_bullet(doc, "所有改变队列的请求经同一串行闸门处理；读取显示不能看见保存到一半的状态。演示者快速双击也只应生效一次。")

    add_h2(doc, "9.5  这条设计里最值得测试的五处")
    add_numbered(doc, "①", "**路径依赖：**前两位冻结和改级追加让相同四类池可能因事件顺序不同得到不同结果。测试不能只比较集合，必须检查历史产生的实际顺序。")
    add_numbered(doc, "②", "**滑动顺序：**完成时先保留原第 2、3 位，再重算剩余；不要写成“清空整队后全量重算”，否则原第 3 位可能不再是准备。")
    add_numbered(doc, "③", "**时间快照：**自动资格在挂号时算完即冻结；实际开始时间只在第一次成为第 1 位时记。提前记、重复覆盖、召回时重算资格，都会造成难查的边界错误。")
    add_numbered(doc, "④", "**号码与位置分开：**改级默认保留后缀，但每次都排追加区末尾；撞号时才换新号。不能把号码大小当作改级后的实际位置，也不能忘记撞号仍要追加。")
    add_numbered(doc, "⑤", "**追加身份持久：**正常签到者进入正常区且在既有追加者之前；追加者经历无关重算、挂起召回仍按原 appendSeq。只有再次人工改级才取得新次序、去新的目标追加区。")


def add_section_10(doc: Document) -> None:
    add_h1(doc, "10  实施方法：先做什么，后做什么")
    add_paragraph(doc, "实施不按“先把网页画出来再补规则”的顺序做，而是**先把最容易出错的业务规则做成可测试的 Java 内核，再接界面**。这样界面还没做完时，就能用自动测试证明排队结果正确；最后页面只是把这些结果显示出来。")
    add_callout(doc, "当前阶段与承诺", [
        "您要求先看懂再动手，因此目前**只交付说明文档，没有创建 Java 工程、没有实现任何系统功能、没有运行系统测试**。",
        "只有您读完后明确说“按此实施”或提出修改并再确认，才进入下面第 1 阶段。若您想改规则，先改文档和测试预期，再写程序。",
    ], kind="amber")

    add_h2(doc, "10.1  计划的项目结构")
    add_code(doc, [
        "OPD/",
        "├─ 需求共识-v1.1.md               含老师补充口径的最新访谈决定",
        "├─ README.md                      以后写：怎么启动、怎么操作、怎么测试",
        "├─ docs/                          实施文档、图示与验收证据",
        "├─ tools/docs/                    生成文档的排版脚本（不是系统实现）",
        "├─ src/main/java/…               Java 17 源码",
        "│   ├─ domain/                    患者、就诊、状态、审计等模型",
        "│   ├─ engine/                    发号、年龄和回诊判定、队列算法",
        "│   ├─ service/                   应用服务、权限状态校验、审计编排",
        "│   ├─ storage/                   本机自动保存、加载、示例与重置",
        "│   └─ web/                       本地 HTTP 接口和静态页面入口",
        "├─ src/main/resources/web/        index.html、styles.css、app.js",
        "├─ src/test/java/…               Java 自动测试",
        "└─ data/                          运行时本机保存的演示数据（以后产生）",
    ], size=8.5)
    add_paragraph(doc, "以上是逻辑结构，包名和最终文件名可在编码时按 Java 惯例微调；不会修改原始 Excel，也不会把演示数据写进源码或提交真实病历。", size=9.3, color=MUTED)

    add_h2(doc, "10.2  分阶段路线与每一阶段的完成标准")
    rows = [
        ["0 范围与共识", "原始规则提取、多轮访谈、老师补充的撞号与追加规则、本 v1.1 文档", "您确认文档；无未决业务规则；说明当前未写系统代码"],
        ["1 工程骨架与时间", "Java 17 工程、模型、虚拟时钟、年龄和 24h 判定、基础测试", "能编译；边界测试通过；尚未做界面，不对外声称可用"],
        ["2 规则内核", "四类独立发号、改级保留后缀/撞号顺延、正常交替区、改级追加区、冻结窗口、尾部重算；纯内存测试", "图例顺序、号码与位置分离、追加区持久等关键测试全部通过"],
        ["3 操作与留痕", "挂号、签到、挂起、召回、手动覆盖、恢复自动、完成；拒绝非法动作；审计原因", "每个动作有成功例和拒绝例；每次失败都不改状态；日志包含必需字段"],
        ["4 保存与示例", "本机文件自动保存、加载、原子替换；虚拟时钟持久；重置确认；图中示例数据", "关闭再开恢复同一状态；损坏文件有明确报错；重置/示例可重现"],
        ["5 本地接口", "HTTP 路由、请求校验、统一错误格式、串行处理", "接口层集成测试通过；并发双击不重复生效；只监听本机"],
        ["6 浏览器工作台", "布局、四类池、最终队列、待签到、挂起、已完成、表单、弹窗、提示、流水", "能按第 6 章流程完整操作；拒绝对话清楚；颜色之外有文字和键盘焦点"],
        ["7 验收与交付", "端到端实跑、截图、测试报告、README、启动脚本、最终代码审查", "下章清单全部有证据；未执行项如实标注；用户可照说明启动"],
    ]
    add_table(doc, ["阶段", "主要工作", "过关标准（做完什么才算通过）"], rows, [3.0, 6.2, 7.2], font_size=8.7, first_col_bold=True)

    add_h2(doc, "10.3  编码时的几条做法")
    add_bullet(doc, "**规则和界面分开。**规则内核不读取网页按钮颜色，也不直接写磁盘；它接收状态和动作，返回结果。这样测试不用打开浏览器就能验证数百种时间边界和顺序。")
    add_bullet(doc, "**先写失败用例，再实现规则。**至少把规范样例、临界 80 岁、临界 24 小时、冻结前两位、完成滑动、尾部重算、改级保留后缀、撞号顺延、追加区持久先做成预期结果；改代码后全部重跑。")
    add_bullet(doc, "**只引入必要工具。**Java 17 已检测到（`java`、`javac` 17.0.10）；Maven／Gradle 当前不在 PATH。实施时优先把构建工具放到本项目工具目录或使用简单构建脚本，不往系统目录装东西。测试库仅用于开发验证，不进入生产运行依赖。")
    add_bullet(doc, "**小步保存可回退点。**每个阶段完成后做相应测试并记录结果；不一次性写几千行到最后才发现规则错了。若未来使用 Git，提交只含一个逻辑改动，未经您同意不提交或推送。")
    add_bullet(doc, "**不伪造完成。**界面截图只能证明当时的显示；规则正确要有自动测试，保存恢复要真的关闭重开，未运行的检查写“未运行”及原因。")

    add_h2(doc, "10.4  怎样算一个可交给外行使用的成品")
    add_paragraph(doc, "实现完成后，您应当不需要懂命令行很多知识：按 README 的一条启动脚本或命令运行，浏览器自动或手动打开本机地址；页面标题明确写“教学演示”。您可以独立完成第 6 章的上手过程，并在一屏看见号码为什么变、谁被保护、为什么某个按钮不能点。")
    add_paragraph(doc, "计划提供：可运行程序与源码、启动脚本或说明、自动测试清单及实际输出摘要、关键页面截图、保存后重开证据、已解决与未覆盖边界说明。具体启动命令以实际交付的 README 为准，现在不能写成已可运行。", size=9.8)


def add_section_11(doc: Document) -> None:
    add_h1(doc, "11  怎样验收：把规则变成可检查的问题")
    add_paragraph(doc, "验收不是“看起来差不多”，而是先约定输入和期望输出，再让自动测试重复执行，最后亲手走一遍界面。下表是实施后的最低验证范围；现在尚未写代码，所以这些是**待执行验收计划**，不是已经通过的结果。")
    rows = [
        ["V01", "载入图中示例（8 名优先：4 优回＋4 优；8 名普通：4 回＋4 普，后缀分布如原图）", "最终队列严格为 1013、3005、2009、4001、1014、3006、2010、4002、1015、3007、2011、4003、1016、3008、2012、4004"],
        ["V02", "普通初诊 A、B；回诊 C、D、E，其他类为空", "普通主队按 A、C、B、D、E；只有回诊时按 C、D、E；整个普通队为空时由优先队其余人补齐，不留空位"],
        ["V03", "各类分别连续正常挂号若干人；其中夹杂其他类别", "A优先初诊从1001递增、优先回诊从2001、普通初诊从3001、普通回诊从4001各自递增；各类不共用后缀"],
        ["V04", "同类 A 先挂号后签到，B 后挂号先签到", "两人都入队后 A 在 B 前；未签到者不参与队列"],
        ["V05", "已有非空队伍，新签到更高优先级／回诊者", "原第1、2位顺序不变；新来者只能参与其余位置重算；不足两位时按空位自然补位"],
        ["V06", "队列至少三人，点完成当前", "原第1进入已完成；原第2直接就诊中并记实际开始时间；原第3直接准备；其后的尾部按规则重算"],
        ["V07", "前两位为其他人时，挂起正常区的等候普通初诊 3005，原普通主队为普5、回1、普6、回2…", "前两位不变；挂起者移出且保留当前号码；正常区尾部按当前池重新起头，可出现普6在回1前；已有追加区顺序不变"],
        ["V08", "尝试挂起准备、就诊中或已挂起；尝试对这些人改级", "全部被拒绝，不改变状态、不新增成功流水；只有等候者可挂起和改级"],
        ["V09", "挂起正常区等候者再召回；另测挂起已在追加区的等候者再召回及不足两人的情况", "保留当前号码、资格、人工覆盖和追加身份；正常区按冻结规则重算，追加区按原appendSeq回归；空位足够时可按计算成为前两位"],
        ["V10", "79/80 岁边界、生日当天；观察自动/人工/恢复自动的号码和位置", "满80自动优先；未满不自动；人工覆盖可改变优先且必填原因，恢复自动遵循年龄；每次实际优先变化都按3.2发号并追加到目标主队末尾；回诊标记从不被人工改动"],
        ["V11", "历史实际开始时间在 T−24h 整、早 1 秒；只有挂号未接诊；未来预约；恰好满24小时", "整 24 小时算回诊；早1秒不算；仅挂号未接诊不算；未来不算；窗口上界为挂号时刻本身"],
        ["V12", "挂号后快进越过24小时再签到或召回；测试签到不按时间改顺序", "回诊／优先资格保持挂号时结果；签到不重新计算年龄或回诊"],
        ["V13", "同患者已有待签到／等候／准备／就诊中／已挂起时再次挂号；完成后24h内再次挂号", "活动期间重复全部拒绝且不占用或推进任何类别计数器；完成后再挂成功；在窗口内且曾实际接诊则自动回诊"],
        ["V14", "改级原因为空／只空格；非法字段；对不存在就诊操作", "校验失败，提示原因，状态、队列、审计均不改变"],
        ["V15", "完成→关闭进程→重新打开；检查队列、时钟、已挂起、已完成、流水", "与关闭前一致；原前两位的冻结历史保持；人工覆盖原因仍在"],
        ["V16", "重置确认/取消；载入图中示例", "取消不改；确认重置清空且时钟、四类计数器、改级次序回初态；载入示例得到 V01 且标记为演示数据"],
        ["V17", "优先初诊当前无人持1003，普通3003等候时升级", "号码3003→1003；他离开普通正常区，进入优先主队追加区末尾；普通正常区相应重排，前两位不动"],
        ["V18", "优先初诊当前1003活动未完成且该类下一新号1006；普通3003升为优先；另测优先回诊2022降为普通回诊撞4022、普通回诊下一新号4023", "3003→1006（原3003），2022→4023（原2022）；原1003、4022持有人不动；两人的目标类别计数器分别推进到1007、4024；改级者分别追加到目标主队末尾"],
        ["V19", "原来持1003的患者已完成（或已改走不再持1003），普通3003升级且此时无活动就诊持1003；再测碰撞后顺延新的号不因旧号释放回退计数器", "3003→1003可用；顺延新号依旧取nextFresh，不回头捡已完成释放的旧号；当前活动完整号码无重复"],
        ["V20", "甲乙先后人工升级；随后正常签到一位80岁优先初诊丙，再签到普通初诊丁、稍后升级戊；中途挂起并召回甲、完成一个无关的人、保存重开", "优先主队正常区按规则排，丙在任何既有追加者之前；追加区顺序始终甲乙戊；无关重算、挂起召回、重开都不把甲乙改回正常区，也不改其相对次序"],
    ]
    add_table(doc, ["编号", "输入或动作", "期望结果（通过标准）"], rows, [1.25, 5.8, 9.35], font_size=8.4, first_col_bold=True)
    add_h2(doc, "11.1  四层验证互相补位")
    rows = [
        ["纯规则单元测试", "直接给算法输入四类名单、冻结名单、时间；断言输出顺序和资格", "最多、最快，覆盖所有边界和反例"],
        ["状态动作测试", "从完整 AppState 开始，依次成功／拒绝各种动作，检查状态和审计", "证明非法操作不改数据、滑动窗口和人工覆盖正确"],
        ["保存与接口集成测试", "真实写临时数据目录、重新加载；启动本地服务发 HTTP 请求", "证明关闭重开、原子性、并发串行、页面收到的数据正确"],
        ["浏览器端到端与人工验收", "用浏览器点一遍关键路径、读错误提示、截图、看键盘焦点", "证明外行能用；不能只靠接口测试替代真实页面操作"],
    ]
    add_table(doc, ["层次", "怎么测", "主要证明什么"], rows, [3.3, 7.2, 5.9], font_size=8.8, first_col_bold=True)
    add_paragraph(doc, "**完成定义：**V01–V20 全有实际证据；没有“我知道应该能过”的口头结论。若某项无法验证，最终报告必须列出原因和影响；若实现时发现新边界，先回到文档补充并确认，不悄悄选定一个对程序方便的解释。", size=9.6)


def add_section_12(doc: Document) -> None:
    add_h1(doc, "12  风险、容易误解的地方与未来扩展")
    add_h2(doc, "12.1  本项目的风险及应对")
    rows = [
        ["把规则理解错", "程序完全照错误理解运行，界面再漂亮也没用", "以老师补充口径和 v1.1 共识为准；旧版共享后缀已作废；每条边界有自动测试，发现歧义回来确认"],
        ["只按号码排序或只存四类池", "改级者可能插回中间；刷新后前两位保护丢失", "保存最终顺序；另存追加归属和 appendSeq，改级不是按号码大小重新排序"],
        ["撞号新号与计数器不同步", "将来自动挂号或改级可能再撞已有号；误抢已完成者旧号", "四类 nextFresh 单调递增，任何手工保留后缀也推进计数器；占用只查当前活动号；新增撞号与释放后复用测试"],
        ["时间边界差一秒／含不含端点", "79/80 或 24 小时判错；签到后把已有资格算没", "统一虚拟时钟；年龄按日期；区间明确 [T−24h,T)；挂号时冻结；专门边界测试"],
        ["快速双击或并发请求", "重复扣号、重复改级、保存互相覆盖", "服务端串行处理改变动作；校验与保存为一个事务；界面等待时禁用重复提交只是辅助"],
        ["写到一半损坏文件", "重开后数据丢失或半新半旧", "临时文件写完再原子替换，保留上一次副本；加载失败明确报错，不假装成功"],
        ["姓名等输入含网页脚本", "被当代码执行或页面错乱", "只把用户内容当文字显示，不用拼接 HTML；限制长度并合法转义"],
        ["误用成真实医疗系统", "隐私、医疗安全、医院责任风险", "明示教学演示；仅虚构数据；只监听本机；不宣称可临床上线；本机无真实认证也不是正式审计"],
        ["范围越做越大", "拖拽、多诊室、过号等冲淡核心规则", "第一版按已定范围；新需求另评估，不在代码里顺手加"],
    ]
    add_table(doc, ["风险", "不处理会怎样", "应对办法"], rows, [3.2, 5.4, 7.8], font_size=8.7, first_col_bold=True)
    add_h2(doc, "12.2  如果以后真要给医院使用，还缺什么")
    add_paragraph(doc, "本实施文档的范围是把规则讲清楚、做对、看得见。要变成真实科室可用系统，必须另立阶段，至少面对：")
    add_bullet(doc, "**多诊室与科室规则：**各诊室独立队列还是共享池、转诊、预约时段、医生排班、停诊与替诊。")
    add_bullet(doc, "**真实业务接口与数据：**经医院授权的 HIS、叫号硬件、签到机、检查结果、过号／迟到／退号等异常；这些规则需医院书面确认，不能由演示程序猜测。")
    add_bullet(doc, "**安全与治理：**真实身份认证与角色权限、最小权限、隐私保护、加密与密钥管理、数据保留期限、备份恢复与灾备、审计不可抵赖、漏洞与依赖治理、上线评审。真实医院通常还应避免依赖可重复使用的短排队号识别患者；本演示按老师口径允许已完成旧号复用，不代表临床系统可以照搬。")
    add_bullet(doc, "**工程可靠性与运维：**正式应用服务器与数据库、并发一致性、监控告警、发布回滚、故障演练、性能容量与培训。")
    add_paragraph(doc, "这些不是本项目“差一点就完成”的尾巴，而是另一个量级的问题。把当前演示当作可验证的规则原型，比把它直接推到医院真实队伍里更稳妥。", size=9.8)
    add_h2(doc, "12.3  文档维护")
    add_paragraph(doc, "**修订记录：v1.0 → v1.1。**老师补充后，撤回 v1.0 的“全院共享后缀、永不重号”；恢复四类独立发号，改为默认保留后缀、目标号当前被占用才在目标类别顺延新号、每次改级排目标主队追加区末尾；新增“只按当前活动挂号判占用”和追加区持久规则。v1.1 与《需求共识-v1.1.md》配套，v1.0 仅作历史稿。若再调整规则、范围或界面预期，应先记录改哪条、为什么、影响哪些测试，再更新版本。", size=9.8)


def add_section_13(doc: Document) -> None:
    add_h1(doc, "13  下一步：请您确认什么")
    add_paragraph(doc, "这份文档的目的不是催您立刻批准开发，而是让您在不懂代码的情况下也能判断：**它要做的是不是您想要的东西，它准备怎样做。**请先看下面五项，不需要看懂技术章节也可以表达意见。")
    add_numbered(doc, "1", "**成品范围：**只是一个本地教学演示台，单诊室，不做拖拽分诊、真实叫号、HIS 对接。您认可吗？")
    add_numbered(doc, "2", "**号码规则：**四类各自从 x001 发号；改级默认保留后缀，只换前缀；只有目标完整号码正被其他活动就诊占用，才从目标类别取下一新号；已完成者不占号。与老师口径一致吗？")
    add_numbered(doc, "3", "**队列与动态规则：**只保护最前两位；正常池按初诊先交替，主队间优先先交替；每次人工改级都排到目标主队追加区末尾并保留先后，正常新签到者在该区之前；完成后原第2、3位直接向前。您理解并接受吗？")
    add_numbered(doc, "4", "**使用方式：**用按钮操作而非自动动画；用虚拟时钟演示时间边界；本机文件自动保存；人工改级必须写原因。是否符合您的演示场景？")
    add_numbered(doc, "5", "**实施方法：**先做可测试 Java 规则内核，再保存与接口，最后浏览器界面和验收；确认前不写系统代码。您是否希望调整顺序或先看某个局部的更详细说明？")
    add_callout(doc, "确认方式", [
        "如果内容都清楚且认可：请明确回复 **“按这份实施文档做”**。",
        "如果有看不懂或不同意的：请直接说“第几章／哪个例子不明白”或“我想把某某规则改成……”。我会先用白话解释或修改文档，不会擅自开始编码。",
        "如果您只是还没理解：先不用批准。可以只挑最想弄懂的一节，我再拆成更小的例子讲。",
    ], kind="teal")


def build_document() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    doc = configure_document()
    add_cover(doc)
    add_reading_guide(doc)
    add_section_1(doc)
    add_section_2(doc)
    add_section_3(doc)
    add_section_4(doc)
    add_section_5(doc)
    add_section_6(doc)
    add_section_7(doc)
    add_section_8(doc)
    add_section_9(doc)
    add_section_10(doc)
    add_section_11(doc)
    add_section_12(doc)
    add_section_13(doc)
    props = doc.core_properties
    props.title = "门诊排队演示系统 · 项目实施文档 v1.1（规则校正稿）"
    props.subject = "Java 17 本地教学演示系统的原理、设计、实施与验收计划"
    props.author = "DeepSeek Harness"
    props.keywords = "门诊排队,项目实施文档,需求共识,Java 17,教学演示"
    props.comments = "待读者确认的实施规划稿；尚未开始系统代码实现。"
    doc.save(OUTPUT)
    print(OUTPUT)
    print(f"{OUTPUT.stat().st_size} bytes")


if __name__ == "__main__":
    build_document()
