"""Create Lantern.pdf and Columns.pdf for BookDeviceTest with ReportLab."""
from reportlab.pdfgen.canvas import Canvas
from textwrap import wrap
from pathlib import Path
Path('fixtures').mkdir(exist_ok=True)
for name, cols in [('Lantern', 1), ('Columns', 2)]:
    c = Canvas('fixtures/' + name + '.pdf', pagesize=(612, 792))
    c.setTitle('The Last Lantern' if cols == 1 else 'The Island Post')
    for n in range(1, 301 if cols == 1 else 6):
        c.setFont('Helvetica', 10)
        c.drawString(54, 760, 'SUMMER AT THE LIGHTHOUSE')
        c.drawCentredString(306, 34, 'Page ' + str(n))
        for col in range(cols):
            c.setFont('Times-Roman', 12)
            x = 54 + col * 265
            lines = ['The sea was still. An extraor-', 'dinary light appeared beyond the reef.'] if col == 0 else ['Across the bay, the postman waved.']
            body = 'Mira set down her cup and walked to the edge of the pier. For the first time in years, someone had lit the old lantern. She counted the flashes. Three short, two long, then darkness. That was the signal her brother had taught her before he went away.' if col == 0 else 'He had brought a letter from the island. The blue envelope was still damp from the crossing. Nobody had seen a stamp like that for years.'
            for j in range(5):
                lines += wrap(body, 45 if cols == 2 else 91)
                if j == 0:
                    lines += ['At the end of her notebook she wrote, Day ' + str(n) + '.']
            lines = lines[:34] + (['She waited for the boat.'] if col == 0 else ['He opened his bag.'])
            for i, line in enumerate(lines):
                c.drawString(x, 680 - i * 17, line)
        c.showPage()
    c.save()
