package com.storybook.compose;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Composites one or more isolated character cutouts (image + grayscale mask,
 * as produced by background removal) onto a shared background, entirely in
 * Java. The mask is applied as an alpha channel during blending rather than
 * baked into the source image, since ComfyUI's RemoveBackground returns a
 * separate MASK rather than an RGBA image.
 */
public class CharacterCompositor {

    /** A character cutout to place: its RGB image and matching grayscale mask, scaled to targetWidth/targetHeight and drawn with its top-left at (x, y). */
    public record Placement(BufferedImage image, BufferedImage mask, int targetWidth, int targetHeight, int x, int y) {
    }

    private final int maskLowThreshold;
    private final int maskHighThreshold;

    public CharacterCompositor(int maskLowThreshold, int maskHighThreshold) {
        this.maskLowThreshold = maskLowThreshold;
        this.maskHighThreshold = maskHighThreshold;
    }

    public BufferedImage composite(BufferedImage background, List<Placement> placements) {
        BufferedImage canvas = new BufferedImage(background.getWidth(), background.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(background, 0, 0, canvas.getWidth(), canvas.getHeight(), null);
        g.dispose();

        for (Placement placement : placements) {
            BufferedImage scaledImage = scale(placement.image(), placement.targetWidth(), placement.targetHeight());
            BufferedImage scaledMask = scale(placement.mask(), placement.targetWidth(), placement.targetHeight());
            blendOnto(canvas, scaledImage, scaledMask, placement.x(), placement.y());
        }
        return canvas;
    }

    private BufferedImage scale(BufferedImage source, int width, int height) {
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(source, 0, 0, width, height, null);
        g.dispose();
        return scaled;
    }

    private void blendOnto(BufferedImage canvas, BufferedImage source, BufferedImage mask, int x, int y) {
        int width = source.getWidth();
        int height = source.getHeight();

        for (int dy = 0; dy < height; dy++) {
            int canvasY = y + dy;
            if (canvasY < 0 || canvasY >= canvas.getHeight()) {
                continue;
            }
            for (int dx = 0; dx < width; dx++) {
                int canvasX = x + dx;
                if (canvasX < 0 || canvasX >= canvas.getWidth()) {
                    continue;
                }

                int maskGray = mask.getRGB(dx, dy) & 0xFF; // mask is grayscale, R=G=B
                double alpha = contrastStretch(maskGray);
                if (alpha <= 0.0) {
                    continue;
                }

                int srcRgb = source.getRGB(dx, dy);
                int srcR = (srcRgb >> 16) & 0xFF;
                int srcG = (srcRgb >> 8) & 0xFF;
                int srcB = srcRgb & 0xFF;

                int dstRgb = canvas.getRGB(canvasX, canvasY);
                int dstR = (dstRgb >> 16) & 0xFF;
                int dstG = (dstRgb >> 8) & 0xFF;
                int dstB = dstRgb & 0xFF;

                int outR = (int) Math.round(srcR * alpha + dstR * (1 - alpha));
                int outG = (int) Math.round(srcG * alpha + dstG * (1 - alpha));
                int outB = (int) Math.round(srcB * alpha + dstB * (1 - alpha));

                canvas.setRGB(canvasX, canvasY, (outR << 16) | (outG << 8) | outB);
            }
        }
    }

    /** 0 below the low threshold, 1 above the high threshold, linear ramp between. */
    private double contrastStretch(int maskGray) {
        if (maskGray <= maskLowThreshold) {
            return 0.0;
        }
        if (maskGray >= maskHighThreshold) {
            return 1.0;
        }
        return (double) (maskGray - maskLowThreshold) / (maskHighThreshold - maskLowThreshold);
    }
}
