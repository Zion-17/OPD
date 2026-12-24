from __future__ import annotations

import json
import sys
from pathlib import Path

from openpyxl import load_workbook
from openpyxl.utils import get_column_letter


def serializable(value):
    if value is None or isinstance(value, (str, int, float, bool)):
        return value
    if hasattr(value, "isoformat"):
        return value.isoformat()
    return str(value)


def main() -> None:
    source = Path(sys.argv[1])
    output = Path(sys.argv[2])
    wb = load_workbook(source, data_only=False)
    report = {
        "source": str(source),
        "properties": {
            "title": wb.properties.title,
            "subject": wb.properties.subject,
            "creator": wb.properties.creator,
            "description": wb.properties.description,
            "created": serializable(wb.properties.created),
            "modified": serializable(wb.properties.modified),
        },
        "calculation": serializable(getattr(wb, "calculation", None)),
        "defined_names": {name: str(value) for name, value in wb.defined_names.items()},
        "sheets": [],
    }
    for ws in wb.worksheets:
        cells = []
        for row in ws.iter_rows():
            for cell in row:
                if cell.value is None:
                    continue
                record = {
                    "coord": cell.coordinate,
                    "value": serializable(cell.value),
                    "data_type": cell.data_type,
                }
                if cell.comment:
                    record["comment"] = cell.comment.text
                if cell.hyperlink:
                    record["hyperlink"] = cell.hyperlink.target
                if cell.fill.fill_type not in (None, "none"):
                    record["fill"] = {
                        "type": cell.fill.fill_type,
                        "fgColor": cell.fill.fgColor.rgb or cell.fill.fgColor.indexed,
                        "theme": cell.fill.fgColor.theme,
                    }
                if cell.font:
                    record["font"] = {
                        "name": cell.font.name,
                        "size": cell.font.sz,
                        "bold": cell.font.bold,
                        "color": (
                            cell.font.color.rgb
                            if cell.font.color and cell.font.color.type == "rgb"
                            else None
                        ),
                    }
                if cell.alignment:
                    record["alignment"] = {
                        "horizontal": cell.alignment.horizontal,
                        "vertical": cell.alignment.vertical,
                        "wrap_text": cell.alignment.wrap_text,
                    }
                if cell.number_format and cell.number_format != "General":
                    record["number_format"] = cell.number_format
                cells.append(record)
        merged = [str(r) for r in ws.merged_cells.ranges]
        hidden_rows = [idx for idx, dim in ws.row_dimensions.items() if dim.hidden]
        hidden_cols = [
            get_column_letter(idx)
            for idx, dim in ws.column_dimensions.items()
            if dim.hidden
        ]
        validations = []
        for dv in ws.data_validations.dataValidation:
            validations.append(
                {
                    "type": dv.type,
                    "formula1": dv.formula1,
                    "formula2": dv.formula2,
                    "sqref": str(dv.sqref),
                    "allow_blank": dv.allow_blank,
                }
            )
        sheet = {
            "title": ws.title,
            "state": ws.sheet_state,
            "max_row": ws.max_row,
            "max_column": ws.max_column,
            "dimensions": ws.calculate_dimension(),
            "merged": merged,
            "hidden_rows": hidden_rows,
            "hidden_cols": hidden_cols,
            "freeze_panes": str(ws.freeze_panes) if ws.freeze_panes else None,
            "auto_filter": str(ws.auto_filter.ref) if ws.auto_filter.ref else None,
            "tables": list(ws.tables.keys()),
            "validations": validations,
            "conditional_formatting": [
                str(cf.sqref) for cf in ws.conditional_formatting
            ],
            "cells": cells,
        }
        report["sheets"].append(sheet)
    output.write_text(
        json.dumps(report, ensure_ascii=False, indent=2, default=str), encoding="utf-8"
    )
    for sheet in report["sheets"]:
        print(
            f"{sheet['title']}: state={sheet['state']} size={sheet['max_row']}x{sheet['max_column']} "
            f"nonempty={len(sheet['cells'])} merged={len(sheet['merged'])} "
            f"hidden_rows={len(sheet['hidden_rows'])} hidden_cols={len(sheet['hidden_cols'])} "
            f"tables={sheet['tables']} validations={len(sheet['validations'])}"
        )


if __name__ == "__main__":
    main()
