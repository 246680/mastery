"""Original redistributable teaching chapter and manually specified synthetic test labels."""

import json
from pathlib import Path

from docx import Document
from reportlab.pdfgen.canvas import Canvas

DIR = Path(__file__).resolve().parents[1] / "docs" / "P09"
DATA = """Registration opens on March 2 at noon.|When does registration open?|March 2
The volunteer coordinator is Maya Chen.|Who coordinates the volunteers?|Maya Chen
Teams must include at least four students.|What is the minimum team size?|four students
The attendance form is due before Thursday.|When must I submit the attendance form?|before Thursday
The orientation meeting takes place in Room 305.|Where is orientation held?|Room 305
Bring a student ID to collect your badge.|What document is needed for badge collection?|student ID
The Friday workshop starts at 09:30.|When does the Friday workshop begin?|09:30
The shuttle leaves from the north gate.|Where does the shuttle depart?|north gate
The lunch break lasts forty minutes.|How long is the lunch break?|forty minutes
Vegetarian meals have a green label.|How are vegetarian meals marked?|green label
Drinking water is available near the stage.|Where can I find drinking water?|near the stage
Lost property is stored at reception.|Where are lost items kept?|reception
A red flag signals a weather delay.|What does a red flag mean?|weather delay
The indoor backup venue is the library.|Where is the indoor backup venue?|library
First aid kits are kept in the gym.|Where are the first aid kits?|gym
The assembly point is the east lawn.|Where is the assembly point?|east lawn
Report damaged equipment to the technician.|Who handles damaged equipment?|technician
The emergency contact extension is 812.|What is the emergency extension?|812
Use affect as a verb meaning to influence.|Which verb means to influence?|affect
Use effect as a noun for a result.|Which noun describes a result?|effect
After a modal verb use the base form.|What form follows a modal verb?|base form
The email subject should mention the new date.|What belongs in the email subject?|new date
Send a text message if internet access fails.|How should I reply without internet access?|text message
The activity moved from Wednesday to Friday.|Which day replaced Wednesday for the activity?|Friday
Return borrowed radios by six in the evening.|When must radios be returned?|six in the evening
Sort paper waste into blue bins.|Which bins take paper waste?|blue bins
The photo archive is managed by Leo Park.|Who manages the photo archive?|Leo Park
Feedback surveys close on Sunday.|When do feedback surveys close?|Sunday
Certificates arrive within ten working days.|How long until certificates arrive?|ten working days
The debrief will be held online.|Where will the debrief happen?|online"""
if __name__ == "__main__":
    DIR.mkdir(exist_ok=True)
    pdf = Canvas(str(DIR / "Campus.pdf"), invariant=1)
    gold = []
    for i, row in enumerate(DATA.splitlines()):
        page = i // 6 + 1
        if i % 6 == 0:
            pdf.drawString(
                40,
                780,
                f"Chapter {page}: "
                + ["Registration", "On site", "Safety", "Writing", "Afterwards"][
                    page - 1
                ],
            )
        body, question, answer = row.split("|")
        pdf.drawString(40, 715 - 85 * (i % 6), body)
        gold.append(
            {"page": page, "quote": body, "question": question, "answer": answer}
        )
        if i % 6 == 5:
            pdf.showPage()
    pdf.save()
    (DIR / "gold.json").write_text(json.dumps(gold, indent=2), encoding="utf8")
    doc = Document()
    doc.add_heading("临时通知", level=1)
    doc.add_paragraph("The Friday workshop starts at 11:00.")
    doc.add_paragraph("网络中断时请通过短信确认出席。")
    doc.save(DIR / "Update.docx")
    (DIR / "Note.txt").write_text(
        "# 志愿者须知\n签到地点是星光礼堂。\n物品归还时间为傍晚六点。", encoding="utf8"
    )
