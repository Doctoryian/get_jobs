"""Read local PDF text in visual reading order and rasterize only pages that need OCR."""

import json
import math
import sys
from contextlib import closing
from pathlib import Path

_CJK_CLOSING_PUNCT = set("，。、；：！？）》】」』”’.,;:!?)")


def _extract_visual_text(page, text_page, max_chars: int) -> str:
    raw_text = text_page.get_text_bounded().strip()
    total = text_page.count_chars()
    if total <= 0 or not raw_text or total > max_chars * 3 or page.get_rotation() != 0:
        return raw_text

    full_text = text_page.get_text_range()
    use_bulk = len(full_text) == total

    runs = []
    cur_chars = []
    cur_l = cur_b = cur_r = cur_t = None
    prev_mid = prev_h = prev_r = prev_l = None

    def flush():
        nonlocal cur_chars, cur_l, cur_b, cur_r, cur_t, prev_mid, prev_h, prev_r, prev_l
        text = "".join(cur_chars).strip()
        if text and cur_l is not None:
            runs.append((cur_l, cur_b, cur_r, cur_t, text))
        cur_chars = []
        cur_l = cur_b = cur_r = cur_t = None
        prev_mid = prev_h = prev_r = prev_l = None

    for index in range(total):
        ch = full_text[index] if use_bulk else text_page.get_text_range(index, 1)
        if ch in ("\r", "\n"):
            flush()
            continue
        left, bottom, right, top = text_page.get_charbox(index)
        if left == 0 and bottom == 0 and right == 0 and top == 0:
            if ch.isspace() and cur_chars and cur_chars[-1] != " ":
                cur_chars.append(" ")
            continue
        mid = (bottom + top) / 2.0
        height = max(top - bottom, 1.0)
        if prev_mid is not None:
            scale = max(height, prev_h)
            same_row = abs(mid - prev_mid) <= scale * 0.6
            jumped_back = left < prev_l - scale * 0.5
            big_gap = (left - prev_r) > scale * 1.4
            if not same_row or jumped_back or big_gap:
                flush()
        cur_chars.append(ch)
        if cur_l is None:
            cur_l, cur_b, cur_r, cur_t = left, bottom, right, top
        else:
            cur_l = min(cur_l, left)
            cur_b = min(cur_b, bottom)
            cur_r = max(cur_r, right)
            cur_t = max(cur_t, top)
        prev_mid = mid if prev_mid is None else (prev_mid + mid) / 2.0
        prev_h = max(prev_h, height) if prev_h is not None else height
        prev_r = max(prev_r, right) if prev_r is not None else right
        prev_l = left
    flush()
    if not runs:
        return raw_text

    runs.sort(key=lambda item: (-(item[1] + item[3]) / 2.0, item[0]))
    rows = []
    for run in runs:
        left, bottom, right, top, _ = run
        mid = (bottom + top) / 2.0
        height = max(top - bottom, 1.0)
        placed = False
        for row in rows:
            if abs(mid - row["mid"]) <= max(height, row["h"]) * 0.55:
                row["runs"].append(run)
                count = len(row["runs"])
                row["mid"] = (row["mid"] * (count - 1) + mid) / count
                row["h"] = max(row["h"], height)
                placed = True
                break
        if not placed:
            rows.append({"mid": mid, "h": height, "runs": [run]})
    rows.sort(key=lambda row: -row["mid"])

    lines = []
    for row in rows:
        parts = sorted(row["runs"], key=lambda item: item[0])
        line = parts[0][4]
        prev_end = parts[0][2]
        for left, _, right, _, text in parts[1:]:
            gap = left - prev_end
            if gap <= max(1.5, row["h"] * 0.12) or (text and text[0] in _CJK_CLOSING_PUNCT):
                sep = ""
            else:
                sep = " "
            line = f"{line}{sep}{text}"
            prev_end = max(prev_end, right)
        cleaned = line.strip()
        if cleaned:
            lines.append(cleaned)
    ordered = "\n".join(lines).strip()
    return ordered if len(ordered) >= len(raw_text) * 0.7 else raw_text


def read_pdf(source: Path, limit: int, max_chars: int):
    try:
        import pypdfium2 as pdf
        from PIL import Image
        from pypdfium2 import raw
    except ImportError:
        return 10

    try:
        with pdf.PdfDocument(source) as doc:
            if raw.FPDF_GetSecurityHandlerRevision(doc.raw) >= 0:
                return 11
            if not 1 <= len(doc) <= limit:
                return 12

            pages = []
            for index in range(len(doc)):
                number = index + 1
                with closing(doc.get_page(index)) as page:
                    with closing(page.get_textpage()) as text_page:
                        content = _extract_visual_text(page, text_page, max_chars)
                    clipped = len(content) > max_chars
                    content = content[:max_chars]
                    render = sum(c.isalnum() for c in content) < 12
                    if render:
                        extent = max(page.get_size())
                        if not math.isfinite(extent) or extent <= 0:
                            return 13
                        scale = min(3, 2100 / extent)
                        with closing(page.render(scale=scale, may_draw_forms=False)) as bitmap, bitmap.to_pil() as image:
                            image.save(source.with_name(f"page-{number}.png"), format=Image.registered_extensions()[".png"])
                    pages.append({"number": number, "text": content, "rendered": render, "clipped": clipped})
            print(json.dumps(pages, ensure_ascii=False))
    except pdf.PdfiumError as error:
        return 11 if error.err_code == raw.FPDF_ERR_PASSWORD else 13
    except (OSError, ValueError, OverflowError):
        return 13
    return 0


if __name__ == "__main__":
    sys.exit(read_pdf(Path(sys.argv[1]), int(sys.argv[2]), int(sys.argv[3])))
