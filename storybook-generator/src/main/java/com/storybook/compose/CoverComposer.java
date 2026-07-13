package com.storybook.compose;

import com.storybook.config.AppConfig;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Composes a book's front cover: the AI-generated illustration filling the full
 * 6x9in KDP canvas (never cropped, unlike interior pages), with the book title
 * and author name drawn directly over the artwork using a drop-shadow technique
 * for legibility - no opaque band.
 */
public class CoverComposer {

    private final AppConfig config;

    public CoverComposer(AppConfig config) {
        this.config = config;
    }

    public BufferedImage compose(BufferedImage illustration, String bookTitle, String authorName) {
        int width = config.pageWidthPx;
        int height = config.pageHeightPx;

        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        // Defensive fill in case the source aspect ratio ever doesn't exactly match
        // the canvas (in practice genWidth/genHeight is the same 2:3 ratio as the
        // page, so drawContainFit below shouldn't leave any visible gap).
        g.setColor(Color.decode(config.bandColorHex));
        g.fillRect(0, 0, width, height);

        drawContainFit(g, illustration, width, height);

        int titleTop = (int) Math.round(height * config.coverTitleTopFraction);
        int titleBandHeight = (int) Math.round(height * config.coverTitleBandFraction);
        drawShadowedFittedText(g, bookTitle, config.coverTextPaddingPx, titleTop,
            width - 2 * config.coverTextPaddingPx, titleBandHeight,
            config.coverTitleMaxFontSizePx, config.coverTitleMinFontSizePx, 2);

        int authorFontSize = config.coverAuthorFontSizePx;
        Font authorFont = new Font(config.fontName, Font.PLAIN, authorFontSize);
        FontMetrics authorFm = g.getFontMetrics(authorFont);
        int authorY = height - (int) Math.round(height * config.coverAuthorBottomFraction);
        drawShadowedLine(g, authorName, authorFont, authorFm, width / 2, authorY);

        g.dispose();
        return canvas;
    }

    public void save(BufferedImage composed, Path outFile) throws IOException {
        PngIo.writePngWithDpi(composed, outFile, config.dpi);
    }

    /**
     * Scales the source image to fit entirely within the target dimensions
     * (preserving aspect ratio) without cropping any of it, centering the
     * result - unlike interior pages, a cover must show the full illustration.
     */
    private void drawContainFit(Graphics2D g, BufferedImage source, int targetWidth, int targetHeight) {
        double scale = Math.min((double) targetWidth / source.getWidth(), (double) targetHeight / source.getHeight());
        int scaledWidth = (int) Math.round(source.getWidth() * scale);
        int scaledHeight = (int) Math.round(source.getHeight() * scale);
        int x = (targetWidth - scaledWidth) / 2;
        int y = (targetHeight - scaledHeight) / 2;
        g.drawImage(source, x, y, scaledWidth, scaledHeight, null);
    }

    private void drawShadowedFittedText(Graphics2D g, String text, int x, int bandTop, int maxWidth, int bandHeight,
                                         int maxFontSizePx, int minFontSizePx, int maxLines) {
        if (text == null || text.isBlank()) {
            return;
        }

        Font chosenFont = null;
        List<String> chosenLines = null;

        for (int size = maxFontSizePx; size >= minFontSizePx; size -= 2) {
            Font font = new Font(config.fontName, Font.BOLD, size);
            FontMetrics fm = g.getFontMetrics(font);
            List<String> lines = TextLayout.wrapText(text, fm, maxWidth);
            int lineHeight = fm.getHeight() + config.lineSpacingPx;
            int blockHeight = lines.size() * lineHeight;
            if ((lines.size() <= maxLines && blockHeight <= bandHeight) || size == minFontSizePx) {
                chosenFont = font;
                chosenLines = lines;
                if (lines.size() <= maxLines && blockHeight <= bandHeight) {
                    break;
                }
            }
        }

        FontMetrics fm = g.getFontMetrics(chosenFont);
        int lineHeight = fm.getHeight() + config.lineSpacingPx;
        int blockHeight = chosenLines.size() * lineHeight;
        int startY = bandTop + (bandHeight - blockHeight) / 2 + fm.getAscent();

        int cy = startY;
        for (String line : chosenLines) {
            int cx = x + maxWidth / 2;
            drawShadowedLine(g, line, chosenFont, fm, cx, cy);
            cy += lineHeight;
        }
    }

    private void drawShadowedLine(Graphics2D g, String text, Font font, FontMetrics fm, int centerX, int baselineY) {
        int lineWidth = fm.stringWidth(text);
        int drawX = centerX - lineWidth / 2;

        g.setFont(font);

        Color shadowColor = Color.decode(config.coverShadowColorHex);
        g.setColor(new Color(shadowColor.getRed(), shadowColor.getGreen(), shadowColor.getBlue(), config.coverShadowAlpha));
        g.drawString(text, drawX + config.coverShadowOffsetPx, baselineY + config.coverShadowOffsetPx);

        g.setColor(Color.decode(config.coverTitleColorHex));
        g.drawString(text, drawX, baselineY);
    }
}
