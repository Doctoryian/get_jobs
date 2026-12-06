"""Generate fictional resume files for the isolated HTTP contract; no user data."""

import argparse
import os
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont
from pypdf import PdfWriter
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen.canvas import Canvas

# Mobile-shaped parser input only; never used for contact.
SYNTHETIC_RESUME_PHONE = "13800138000"

LINES = (
    "姓名：简历样本",
    "求职意向：数据质量工程师",
    "邮箱：fixture@example.invalid",
    "技能：Java、SQL",
    "个人简介：核对虚构订单数据。",
    "工作经历",
    "维护示例订单校验流程。",
    "项目经历：交付本机数据质量检查。",
    "教育经历：示例理工学院。",
)
IMAGE_LINES = ("求职意向：数据质量工程师", "技能：数据分析", "项目经历：维护订单检查流程")


def page(pdf, lines):
    pdf.setFont("ResumeFixture", 17)
    for index, line in enumerate(lines):
        pdf.drawString(50, 780 - index * 30, line)
    pdf.showPage()


def generate(root: Path, font: Path):
    root.mkdir(parents=True, exist_ok=True)
    pdfmetrics.registerFont(TTFont("ResumeFixture", str(font)))
    pdf = Canvas(str(root / "text.pdf"), pagesize=(595, 842))
    page(pdf, LINES)
    pdf.save()

    wide = Canvas(str(root / "columns.pdf"), pagesize=(820, 842))
    wide.setFont("ResumeFixture", 15)
    wide.drawString(45, 780, "技能：Java")
    wide.drawString(430, 780, "技能：Python")
    wide.drawString(45, 744, "目标岗位：应用研发")
    wide.drawString(430, 744, "教育经历：虚构学院")
    wide.showPage()
    wide.save()

    picture = Image.new("RGB", (1180, 650), "white")
    pen = ImageDraw.Draw(picture)
    typography = ImageFont.truetype(str(font), 46)
    for index, line in enumerate(IMAGE_LINES):
        pen.text((48, 75 + index * 105), line, font=typography, fill="black")
    picture.save(root / "image.png")
    picture.save(root / "image.jpg", quality=93)
    Image.new("1", (6001, 2), 1).save(root / "oversized-dimensions.png")

    long_png = Image.new("RGB", (1200, 7200), "white")
    long_pen = ImageDraw.Draw(long_png)
    long_pen.text((48, 120), "姓名：长图样本", font=typography, fill="black")
    long_pen.text((48, 240), "求职意向：后端开发工程师", font=typography, fill="black")
    long_pen.text((48, 3400), "技能：Java、Spring Boot、SQLite", font=typography, fill="black")
    long_pen.text((48, 6500), "教育经历：示例科技大学", font=typography, fill="black")
    long_png.save(root / "long-vertical.png")

    scanned = Canvas(str(root / "scan.pdf"), pagesize=(595, 420))
    scanned.drawImage(str(root / "image.png"), 15, 65, width=565, height=312)
    scanned.showPage()
    scanned.save()

    mixed = PdfWriter()
    mixed.append(root / "text.pdf")
    mixed.append(root / "scan.pdf")
    mixed.write(root / "mixed.pdf")
    mixed.close()

    locked = PdfWriter()
    locked.append(root / "text.pdf")
    locked.encrypt("fixture-password")
    locked.write(root / "encrypted.pdf")
    locked.close()

    empty_password = PdfWriter()
    empty_password.append(root / "text.pdf")
    empty_password.encrypt("", owner_password="fixture-owner")
    empty_password.write(root / "empty-password.pdf")
    empty_password.close()

    huge = Canvas(str(root / "too-many-pages.pdf"), pagesize=(595, 842))
    for _ in range(9):
        page(huge, ("测试页面",))
    huge.save()

    reordered = Canvas(str(root / "reordered-multipage.pdf"), pagesize=(595, 842))
    reordered.setFont("ResumeFixture", 12)
    # Page 1: write body first, then draw visual top header last (matching real HTML/WPS PDF stream order)
    reordered.drawString(50, 660, "个人概述")
    reordered.drawString(50, 636, "四年业务系统实施与后端交付经验。")
    reordered.drawString(50, 596, "工作经历")
    reordered.drawString(50, 572, "星河数科有限公司")
    reordered.drawString(410, 572, "2022年03月 - 至今")
    reordered.drawString(50, 548, "数据迁移：逐字段核对历史记录并抽检。")
    reordered.drawString(50, 524, "上线前完成压测与权限日志核验。")
    reordered.drawString(50, 140, "项目经历")
    reordered.setFont("ResumeFixture", 18)
    reordered.drawString(50, 790, "林清和")
    reordered.setFont("ResumeFixture", 11)
    reordered.drawString(50, 764, f"{SYNTHETIC_RESUME_PHONE} | lin@example.invalid | 深圳")
    reordered.drawString(50, 742, "1997-05 | 男 | 虚构市 | 未婚")
    reordered.drawString(50, 720, "在职，考虑机会 | 深圳 | 业务系统开发")
    reordered.showPage()
    # Page 2: continues projects, then skills section, then education start
    reordered.setFont("ResumeFixture", 12)
    reordered.drawString(50, 780, "订单库存查询系统 2024年05月 - 至今")
    reordered.drawString(50, 756, "订单查询：支持批量查询与明细导出。")
    reordered.drawString(50, 732, "技术栈：Python、FastAPI、SQLite。")
    reordered.drawString(50, 696, "核心系统升级项目 2023年02月 - 2023年12月")
    reordered.drawString(50, 672, "负责现场实施与切换演练。")
    reordered.drawString(50, 624, "知识技能")
    reordered.drawString(50, 600, "后端：熟练 Python 与 FastAPI。")
    reordered.drawString(50, 576, "数据库：掌握 SQL 与多表核对。")
    reordered.drawString(50, 528, "教育经历")
    reordered.drawString(50, 504, "示例工学院 2015年09月 - 2019年06月 计算机 本科")
    reordered.showPage()
    # Page 3: continues education, then stops cleanly at 其他信息
    reordered.setFont("ResumeFixture", 12)
    reordered.drawString(50, 780, "GPA 3.6/4.0，专业排名前20%。")
    reordered.drawString(50, 756, "核心课程：数据结构与算法。")
    reordered.drawString(50, 708, "其他信息")
    reordered.drawString(50, 684, "普通话二级甲等，虚构附加备注。")
    reordered.showPage()
    reordered.save()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--font", type=Path, default=Path(os.environ.get("SystemRoot", "C:/Windows")) / "Fonts/msyh.ttf")
    args = parser.parse_args()
    generate(args.destination, args.font)
