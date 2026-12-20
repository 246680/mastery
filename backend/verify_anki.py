"""Use a disposable Anki collection and the official text importer."""

import sys
import tempfile
from pathlib import Path

import memory

root = Path(__file__).resolve().parent
sys.path.insert(0, str(root / ".deps/anki-test"))
from anki.collection import Collection
from anki.importing.csvfile import TextImporter
from anki.lang import set_lang

set_lang("en_US")

with tempfile.TemporaryDirectory(dir=root) as tmp:
    col = Collection(str(Path(tmp) / "collection.anki2"))
    try:
        model = col.models.new("Mastery")
        for field in ("ID", "Front", "Back", "Source"):
            col.models.add_field(model, col.models.new_field(field))
        template = col.models.new_template("Recall")
        template["qfmt"] = "{{Front}}"
        template["afmt"] = "{{FrontSide}}<hr id=answer>{{Back}}<br>{{Source}}"
        col.models.add_template(model, template)
        col.models.add(model)
        card = {
            "id": "mastery-demo-08",
            "front": "The delay may ___ attendance.",
            "back": "affect",
            "source": "改期通知 · 语境",
        }
        previous = None
        for i in range(2):
            if i:
                card["back"] = "affect，情态动词后接动词原形。"
            file = Path(tmp) / "test.tsv"
            file.write_text(memory.export([card]), encoding="utf8", newline="")
            importer = TextImporter(col, str(file))
            importer.model = model
            importer.delimiter = "\t"
            importer.initMapping()
            importer.run()
            ids = col.find_notes("")
            assert len(ids) == 1 and len(col.find_cards("")) == 1
            note = col.get_note(ids[0])
            assert note.fields == list(card.values()), note.fields
            assert set(note.tags) == {"错题", "学有所成"}
            if i:
                assert previous == ids[0]
            previous = ids[0]
            print("pass", i + 1, ids, importer.mapping)
    finally:
        col.close()
