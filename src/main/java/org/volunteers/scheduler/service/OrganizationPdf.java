package org.volunteers.scheduler.service;

import com.lowagie.text.*;
import com.lowagie.text.pdf.*;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.net.URL;
import org.volunteers.scheduler.model.Event;
import org.librepdf.openpdf.fonts.Liberation;

public final class OrganizationPdf {
    private static final Color BAND = new Color(255, 250, 101);
    private final Font regular = Liberation.SANS.create(9);
    private final Font bold = Liberation.SANS_BOLD.create(9);
    private final Font heading = Liberation.SANS_BOLD.create(14);

    public OrganizationPdf() throws IOException {}

    // Covers from https://www.jw.org/en/library/programs/ keyed by publication code.
    public static URL programCover(Event event) {
        var start = event.getStartDate();
        int year = start.getYear() + (start.getMonthValue() >= 9 ? 1 : 0);
        String code;
        if (event.getType() == Event.Type.REGIONAL_CONVENTION) code = "co-pgm";
        else if ("with Circuit Overseer".equals(event.getAssembly())) code = "ca-copgm";
        else if ("with Branch Representative".equals(event.getAssembly())) code = "ca-brpgm";
        else return null;
        return OrganizationPdf.class.getResource("/programs/" + code + (year - 2000) + ".jpg");
    }

    public byte[] render(OrganizationService.Chart chart, URL cover) throws IOException {
        var output = new ByteArrayOutputStream();
        var document = new Document(PageSize.A4.rotate(), 22, 22, 20, 30);
        var writer = PdfWriter.getInstance(document, output);
        writer.setPageEvent(new PdfPageEventHelper() {
            @Override public void onEndPage(PdfWriter pdf, Document doc) {
                var canvas = pdf.getDirectContent();
                ColumnText.showTextAligned(canvas, Element.ALIGN_LEFT,
                        new Phrase("Generated " + chart.generated(), regular), doc.left(), 13, 0);
                ColumnText.showTextAligned(canvas, Element.ALIGN_RIGHT,
                        new Phrase("Page " + pdf.getPageNumber(), regular), doc.right(), 13, 0);
            }
        });
        document.addTitle(chart.title());
        document.open();
        var title = new Paragraph(chart.title().toUpperCase(Locale.ENGLISH), heading);
        title.setAlignment(Element.ALIGN_CENTER);
        var subtitle = new Paragraph(chart.subtitle(), regular);
        subtitle.setAlignment(Element.ALIGN_CENTER);
        subtitle.setSpacingAfter(6);
        if (cover == null) {
            document.add(title);
            document.add(subtitle);
        } else {
            var header = new PdfPTable(new float[]{1, 14, 1});
            header.setWidthPercentage(100);
            header.setSpacingAfter(6);
            header.getDefaultCell().setBorder(Rectangle.NO_BORDER);
            header.addCell(Image.getInstance(cover));
            var caption = new PdfPCell();
            caption.setBorder(Rectangle.NO_BORDER);
            caption.setVerticalAlignment(Element.ALIGN_MIDDLE);
            caption.addElement(title);
            caption.addElement(subtitle);
            header.addCell(caption);
            header.addCell("");
            document.add(header);
        }
        for (var section : chart.sections()) {
            var table = new PdfPTable(section.columns());
            table.setWidthPercentage(100);
            table.setSplitLate(true);
            table.setSplitRows(true);
            if (!section.title().isEmpty()) {
                var band = cell();
                band.setColspan(section.columns());
                band.setBackgroundColor(BAND);
                band.setHorizontalAlignment(Element.ALIGN_CENTER);
                band.setPhrase(new Phrase(section.title().toUpperCase(Locale.ENGLISH), bold));
                table.addCell(band);
                table.setHeaderRows(1);
            }
            for (var item : section.cells()) {
                var body = cell();
                body.setRowspan(item.rowSpan());
                var text = new Phrase();
                if (!item.heading().isEmpty()) text.add(new Chunk(item.heading().toUpperCase(Locale.ENGLISH)
                        + (section.columns() == 1 ? ":  " : "\n"), bold));
                for (int i = 0; i < item.lines().size(); i++) {
                    var line = item.lines().get(i);
                    if (i > 0) text.add(new Chunk(section.columns() == 1 ? "  •  " : "\n", regular));
                    if (!line.label().isEmpty()) text.add(new Chunk(line.label() + ": ", bold));
                    text.add(new Chunk(line.text(), regular));
                }
                body.setPhrase(text);
                body.setHorizontalAlignment(section.centered() ? Element.ALIGN_CENTER : Element.ALIGN_LEFT);
                table.addCell(body);
            }
            table.getDefaultCell().setBorderWidth(.4f);
            table.completeRow();
            document.add(table);
        }
        document.close();
        return output.toByteArray();
    }

    private static PdfPCell cell() {
        var cell = new PdfPCell();
        cell.setBorderWidth(.4f);
        cell.setPadding(3);
        cell.setLeading(0, 1.2f);
        cell.setUseAscender(true);
        cell.setUseDescender(true);
        return cell;
    }
}
