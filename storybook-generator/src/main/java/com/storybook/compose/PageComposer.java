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
 * Composes the final 6x9in KDP-ready page: an AI illustration filling the full
 * canvas, with opaque top/bottom bands painted over it that carry the page's
 * story text (split into two halves by {@link TextSplitter}).
 */
public class PageComposer {

    private final AppConfig config;

    public PageComposer(AppConfig config) {
        this.config = config;
    }

    public BufferedImage compose(BufferedImage illustration, String topText, String bottomText) {
        int width = config.pageWidthPx;
        int height = config.pageHeightPx;

        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        drawCoverFit(g, illustration, width, height);

        int topBandHeight = (int) Math.round(height * config.topBandFraction);
        int bottomBandHeight = (int) Math.round(height * config.bottomBandFraction);

        Color bandColor = Color.decode(config.bandColorHex);
        g.setColor(bandColor);
        g.fillRect(0, 0, width, topBandHeight);
        g.fillRect(0, height - bottomBandHeight, width, bottomBandHeight);

        Color textColor = Color.decode(config.textColorHex);
        int textAreaWidth = width - 2 * config.bandPaddingPx;

        drawFittedText(g, topText, config.bandPaddingPx, 0, textAreaWidth, topBandHeight, textColor);
        drawFittedText(g, bottomText, config.bandPaddingPx, height - bottomBandHeight, textAreaWidth, bottomBandHeight, textColor);

        g.dispose();
        return canvas;
    }

    /**
     * Scales the source image to fully cover the target dimensions (preserving
     * aspect ratio) and center-crops the overflow, rather than stretching. The
     * source's exact aspect ratio depends on which SDXL bucket was used and
     * isn't guaranteed to match the canvas's 2:3 ratio pixel-for-pixel.
     */
    private void drawCoverFit(Graphics2D g, BufferedImage source, int targetWidth, int targetHeight) {
        double scale = Math.max((double) targetWidth / source.getWidth(), (double) targetHeight / source.getHeight());
        int scaledWidth = (int) Math.round(source.getWidth() * scale);
        int scaledHeight = (int) Math.round(source.getHeight() * scale);
        int x = (targetWidth - scaledWidth) / 2;
        int y = (targetHeight - scaledHeight) / 2;
        g.drawImage(source, x, y, scaledWidth, scaledHeight, null);
    }

    public void save(BufferedImage composed, Path outFile) throws IOException {
        PngIo.writePngWithDpi(composed, outFile, config.dpi);
    }

    private void drawFittedText(Graphics2D g, String text, int x, int bandTop, int maxWidth, int bandHeight, Color color) {
        if (text == null || text.isBlank()) {
            return;
        }

        int maxTextHeight = bandHeight - 2 * config.bandPaddingPx;
        Font chosenFont = null;
        List<String> chosenLines = null;

        for (int size = config.maxFontSizePx; size >= config.minFontSizePx; size -= 2) {
            Font font = new Font(config.fontName, Font.PLAIN, size);
            FontMetrics fm = g.getFontMetrics(font);
            List<String> lines = TextLayout.wrapText(text, fm, maxWidth);
            int lineHeight = fm.getHeight() + config.lineSpacingPx;
            int blockHeight = lines.size() * lineHeight;
            if (blockHeight <= maxTextHeight || size == config.minFontSizePx) {
                chosenFont = font;
                chosenLines = lines;
                if (blockHeight <= maxTextHeight) {
                    break;
                }
            }
        }

        g.setFont(chosenFont);
        g.setColor(color);
        FontMetrics fm = g.getFontMetrics(chosenFont);
        int lineHeight = fm.getHeight() + config.lineSpacingPx;
        int blockHeight = chosenLines.size() * lineHeight;
        int startY = bandTop + (bandHeight - blockHeight) / 2 + fm.getAscent();

        int cy = startY;
        for (String line : chosenLines) {
            int lineWidth = fm.stringWidth(line);
            int cx = x + (maxWidth - lineWidth) / 2;
            g.drawString(line, cx, cy);
            cy += lineHeight;
        }
    }

}
