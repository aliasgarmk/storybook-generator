package com.storybook.compose;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Iterator;

/**
 * Shared PNG-writing helper: saves an image with embedded DPI metadata so KDP
 * recognizes the true print resolution, used by both {@link PageComposer} and
 * {@link CoverComposer}.
 */
public class PngIo {

    private PngIo() {
    }

    public static void writePngWithDpi(BufferedImage image, Path outFile, int dpi) throws IOException {
        File file = outFile.toFile();
        File parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }

        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("png");
        if (!writers.hasNext()) {
            throw new IOException("No PNG writer available");
        }
        ImageWriter writer = writers.next();
        ImageWriteParam writeParam = writer.getDefaultWriteParam();
        ImageTypeSpecifier typeSpecifier = ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_RGB);
        IIOMetadata metadata = writer.getDefaultImageMetadata(typeSpecifier, writeParam);
        setDpiMetadata(metadata, dpi);

        try (ImageOutputStream stream = ImageIO.createImageOutputStream(file)) {
            writer.setOutput(stream);
            writer.write(metadata, new IIOImage(image, null, metadata), writeParam);
        } finally {
            writer.dispose();
        }
    }

    private static void setDpiMetadata(IIOMetadata metadata, int dpi) throws IOException {
        double dotsPerMillimeter = dpi / 25.4;

        IIOMetadataNode horizontal = new IIOMetadataNode("HorizontalPixelSize");
        horizontal.setAttribute("value", Double.toString(dotsPerMillimeter));

        IIOMetadataNode vertical = new IIOMetadataNode("VerticalPixelSize");
        vertical.setAttribute("value", Double.toString(dotsPerMillimeter));

        IIOMetadataNode dimension = new IIOMetadataNode("Dimension");
        dimension.appendChild(horizontal);
        dimension.appendChild(vertical);

        IIOMetadataNode root = new IIOMetadataNode("javax_imageio_1.0");
        root.appendChild(dimension);

        try {
            metadata.mergeTree("javax_imageio_1.0", root);
        } catch (javax.imageio.metadata.IIOInvalidTreeException e) {
            throw new IOException("Failed to set PNG DPI metadata", e);
        }
    }
}
