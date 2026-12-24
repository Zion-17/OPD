"""Dump a DOCX in document order so rules can cite the source precisely."""

from __future__ import annotations

import argparse
import json
from pathlib import Path

from docx import Document
from docx.oxml.table import CT_Tbl
from docx.oxml.text.paragraph import CT_P
from docx.table import Table
from docx.text.paragraph import Paragraph


def iter_blocks(parent):
    element = parent.element.body if hasattr(parent, "element") and hasattr(parent.element, "body") else parent._tc
    for child in element.iterchildren():
        if isinstance(child, CT_P):
            yield Paragraph(child, parent)
        elif isinstance(child, CT_Tbl):
            yield Table(child, parent)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("--out-json", type=Path, required=True)
    parser.add_argument("--out-text", type=Path, required=True)
    args = parser.parse_args()

    doc = Document(args.source)
    blocks: list[dict] = []
    lines: list[str] = []
    paragraph_no = 0
    table_no = 0

    cp = doc.core_properties
    lines.append(f"SOURCE: {args.source}")
    lines.append(
        f"META: title={cp.title!r}; subject={cp.subject!r}; author={cp.author!r}; "
        f"created={cp.created}; modified={cp.modified}; revision={cp.revision}"
    )
    lines.append("")

    for block in iter_blocks(doc):
        if isinstance(block, Paragraph):
            paragraph_no += 1
            text = block.text.strip()
            style = block.style.name if block.style is not None else ""
            if not text and not any(
                node.tag.endswith("}drawing") or node.tag.endswith("}pict")
                for node in block._p.iter()
            ):
                continue
            images = []
            for blip in block._p.xpath(".//a:blip"):
                embed = blip.get(
                    "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}embed"
                )
                if embed:
                    images.append(embed)
            for node in block._p.iter():
                if node.tag.endswith("}imagedata"):
                    embed = node.get(
                        "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id"
                    )
                    if embed:
                        images.append(embed)
            item = {
                "kind": "paragraph",
                "index": paragraph_no,
                "style": style,
                "text": text,
                "images": images,
            }
            if text:
                lines.append(f"[P{paragraph_no:03d}] <{style}> {text}")
            if images:
                lines.append(f"[P{paragraph_no:03d}] IMAGES: {', '.join(images)}")
        else:
            table_no += 1
            rows = []
            lines.append(f"\n[TABLE {table_no:02d}] {len(block.rows)} rows x {len(block.columns)} cols")
            for row_no, row in enumerate(block.rows, start=1):
                cells = []
                for cell in row.cells:
                    cells.append(" / ".join(p.text.strip() for p in cell.paragraphs if p.text.strip()))
                rows.append(cells)
                lines.append(f"  R{row_no:02d}: " + " | ".join(cells))
            lines.append("")
            blocks.append({"kind": "table", "index": table_no, "rows": rows})
        if isinstance(block, Paragraph):
            blocks.append(item)

    for sec_no, section in enumerate(doc.sections, start=1):
        for label, obj in (("header", section.header), ("footer", section.footer)):
            values = [p.text.strip() for p in obj.paragraphs if p.text.strip()]
            if values:
                lines.append(f"[{label.upper()} S{sec_no}] " + " / ".join(values))

    args.out_json.write_text(json.dumps(blocks, ensure_ascii=False, indent=2), encoding="utf-8")
    args.out_text.write_text("\n".join(lines), encoding="utf-8")
    print(
        json.dumps(
            {
                "paragraphs": paragraph_no,
                "tables": table_no,
                "inline_shapes": len(doc.inline_shapes),
                "sections": len(doc.sections),
                "out_json": str(args.out_json),
                "out_text": str(args.out_text),
            },
            ensure_ascii=False,
        )
    )


if __name__ == "__main__":
    main()
