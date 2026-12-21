"""Read visible slide text and worksheet values only. Never follow external links."""

import io
import posixpath
import struct
import zipfile

import olefile
from defusedxml import ElementTree as xml


class ParseError(Exception):
    pass


def _parts(z, presentation):
    folder, name, group = (
        ("ppt", "presentation", "sldIdLst")
        if presentation
        else ("xl", "workbook", "sheets")
    )

    def read(path):
        if z.getinfo(path).file_size > 8 * 1024 * 1024:
            raise ParseError("单页内容过大，请拆分后导入")
        return xml.fromstring(z.read(path), forbid_dtd=True)

    index = read(f"{folder}/{name}.xml")
    refs = read(f"{folder}/_rels/{name}.xml.rels")
    targets = {
        r.attrib["Id"]: r.attrib["Target"]
        for r in refs
        if r.get("TargetMode", "Internal") == "Internal"
    }
    entries = index.find("{*}" + group)
    if entries is None or len(entries) > 300:
        raise ParseError("请检查文件，最多支持 300 张幻灯片或工作表")
    used = set()
    for page, entry in enumerate(entries, 1):
        rid = next((v for k, v in entry.attrib.items() if k.endswith("}id")), None)
        path = posixpath.normpath(posixpath.join(folder, targets[rid])).lstrip("/")
        prefix = "ppt/slides/" if presentation else "xl/worksheets/"
        if not path.startswith(prefix) or path in used:
            raise ParseError("文件目录无效或含不支持的工作表，请另存为标准格式")
        used.add(path)
        yield page, entry, read(path)


def _text(node):
    return "".join(t.text or "" for t in node.findall(".//{*}t"))


def _slide_lines(root):
    for shape in root.findall(".//{*}sp"):
        for p in shape.findall("./{*}txBody/{*}p"):
            yield _text(p)
    for row in root.findall(".//{*}tbl/{*}tr"):
        yield " | ".join(_text(cell) for cell in row.findall("{*}tc"))


def _sheet_lines(root, strings):
    for row in root.findall("./{*}sheetData/{*}row"):
        cells = []
        size = 0
        for cell in row.findall("{*}c"):
            kind = cell.get("t")
            val = cell.findtext("{*}v") or ""
            if kind == "s" and val:
                if not val.isdecimal():
                    raise ParseError("表格文本索引无效")
                val = strings[int(val)]
            if kind == "inlineStr":
                val = _text(cell)
            size += len(val)
            if size > 65536 or len(cells) > 4096:
                raise ParseError("表格行过长，请拆分")
            cells.append(val)
        if any(cells):
            yield " | ".join(cells)


def _openxml(stream, presentation):
    with zipfile.ZipFile(stream) as z:
        if sum(i.file_size for i in z.infolist()) > 50 * 1024 * 1024:
            raise ParseError("解压后超过 50 MB，请拆分")
        strings = []
        if not presentation and "xl/sharedStrings.xml" in z.namelist():
            with z.open("xl/sharedStrings.xml") as data:
                for _, node in xml.iterparse(data, events=("end",), forbid_dtd=True):
                    if node.tag.endswith("}si"):
                        strings.append(_text(node))
                        node.clear()
                        if len(strings) > 100000:
                            raise ParseError("表格文字过多，请拆分")
        for page, entry, root in _parts(z, presentation):
            if presentation:
                yield page, _slide_lines(root)
            elif entry.get("state", "visible") == "visible":
                yield page, _sheet_lines(root, strings)


# MS-PPT 2.3. Follow the latest edit's persist directory, not physical record order.
# Old versions and master/notes records can contain text absent from the current deck.
def _record(data, pos, expected=None):
    flags, kind, size = struct.unpack_from("<HHI", data, pos)
    end = pos + 8 + size
    if end > len(data) or (expected and kind != expected):
        raise ParseError("PPT 记录不完整，请重新另存为 PPTX")
    return flags, kind, data[pos + 8 : end]


def _records(data):
    pos = 0
    while pos + 8 <= len(data):
        flags, kind, body = _record(data, pos)
        yield flags, kind, body
        pos += 8 + len(body)


def _directory(raw, edit):
    offsets = {}
    visited = set()
    doc = None
    while edit:
        if edit in visited or len(visited) >= 1024:
            raise ParseError("PPT 版本记录异常，请另存为 PPTX")
        visited.add(edit)
        _, _, body = _record(raw, edit, 4085)
        edit, directory, reference = struct.unpack_from("<III", body, 8)
        if doc is None:
            doc = reference
        _, kind, entries = _record(raw, directory)
        if kind not in (6001, 6002) or directory in visited:
            raise ParseError("PPT 目录异常，请另存为 PPTX")
        visited.add(directory)
        pos = 0
        while pos < len(entries):
            key = struct.unpack_from("<I", entries, pos)[0]
            pos += 4
            for i in range(key >> 20):
                offset = struct.unpack_from("<I", entries, pos)[0]
                pos += 4
                offsets.setdefault((key & 0xFFFFF) + i, offset)
                if len(offsets) > 50000:
                    raise ParseError("PPT 对象过多，请拆分")
    return offsets, offsets[doc]


def _drawing_text(data, depth=0):
    if depth > 32:
        raise ParseError("PPT 组合层级过多，请拆分")
    for flags, kind, body in _records(data):
        if kind in (4000, 4008):  # TextCharsAtom / TextBytesAtom
            yield bytes(body).decode("utf-16-le" if kind == 4000 else "latin1")
        elif flags & 15 == 15 or kind == 0xF00D:  # OfficeArtClientTextbox
            yield from _drawing_text(body, depth + 1)


def _binary(stream):
    with olefile.OleFileIO(stream) as ole:
        current = ole.openstream("Current User").read()
        raw = memoryview(ole.openstream("PowerPoint Document").read())
    edit = struct.unpack_from("<I", current, 16)[0]
    offsets, doc = _directory(raw, edit)
    _, _, root = _record(raw, doc, 1000)
    seen = set()
    for flags, kind, items in _records(root):
        if kind != 4080 or flags >> 4 != 0:  # SlideListWithText, presentation slides
            continue
        slides = []
        for _, record, body in _records(items):
            if record == 1011:  # SlidePersistAtom
                ref = struct.unpack_from("<I", body)[0]
                pos = offsets[ref]
                if pos in seen or len(slides) >= 300:
                    raise ParseError("PPT 页码异常或超过 300 页，请拆分")
                seen.add(pos)
                slides.append((pos, []))
            elif record in (4000, 4008) and slides:
                slides[-1][1].append(
                    bytes(body).decode("utf-16-le" if record == 4000 else "latin1")
                )
        for page, (pos, outline) in enumerate(slides, 1):
            _, _, slide = _record(raw, pos, 1006)
            yield page, (*outline, *_drawing_text(slide))
        return


def office_paragraphs(extension, raw):
    stream = io.BytesIO(raw)
    try:
        pages = (
            _binary(stream)
            if extension == ".ppt"
            else _openxml(stream, extension == ".pptx")
        )
        for page, lines in pages:
            first = True
            for text in lines:
                for line in text.splitlines():
                    if line.strip():
                        yield page, line, first
                        first = False
    except (
        OSError,
        ValueError,
        KeyError,
        IndexError,
        struct.error,
        zipfile.BadZipFile,
        xml.ParseError,
    ) as exc:
        raise ParseError(
            "文件受保护、内容损坏或扩展名不符，请另存为无密码的 PPTX、XLSX 或 PDF"
        ) from exc
