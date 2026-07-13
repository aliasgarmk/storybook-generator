package com.storybook.export;

import com.storybook.config.AppConfig;
import com.storybook.model.Page;
import com.storybook.model.Story;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Compiles a single story into its own KDP-ready PDF: the front cover first
 * (if generated), followed by whatever interior page images already exist on
 * disk. Every page image already exactly fills the 6x9in canvas, so each PDF
 * page is sized to match it exactly and holds exactly one image, full-bleed -
 * no scaling, cropping, or margins. Pages not yet generated are silently
 * skipped, so this can be re-run at any point to produce an up-to-date PDF of
 * whatever has been generated so far for that book.
 */
public class PdfBookExporter {

    private final float pageWidthPt;
    private final float pageHeightPt;

    public PdfBookExporter(AppConfig config) {
        this.pageWidthPt = config.pageWidthPx * 72f / config.dpi;
        this.pageHeightPt = config.pageHeightPx * 72f / config.dpi;
    }

    /**
     * @return false (and writes nothing) if neither the cover nor any interior pages exist yet.
     */
    public boolean exportBook(Story story, Path storyDir, Path targetPdfFile) throws IOException {
        Path coverFile = storyDir.resolve("front_cover.png");
        boolean hasCover = coverFile.toFile().exists();
        List<Path> pageImages = findExistingPageImages(storyDir, story);

        if (!hasCover && pageImages.isEmpty()) {
            return false;
        }

        try (PDDocument doc = new PDDocument()) {
            if (hasCover) {
                addImagePage(doc, coverFile);
            }
            for (Path imagePath : pageImages) {
                addImagePage(doc, imagePath);
            }

            Files.createDirectories(targetPdfFile.getParent());
            doc.save(targetPdfFile.toFile());
        }
        return true;
    }

    private List<Path> findExistingPageImages(Path storyDir, Story story) {
        return story.getPages().stream()
            .map(Page::getNumber)
            .map(number -> storyDir.resolve(String.format("page_%02d.png", number)))
            .filter(path -> path.toFile().exists())
            .toList();
    }

    private void addImagePage(PDDocument doc, Path imagePath) throws IOException {
        PDPage page = new PDPage(new PDRectangle(pageWidthPt, pageHeightPt));
        doc.addPage(page);
        PDImageXObject image = PDImageXObject.createFromFile(imagePath.toString(), doc);
        try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
            content.drawImage(image, 0, 0, pageWidthPt, pageHeightPt);
        }
    }
}
