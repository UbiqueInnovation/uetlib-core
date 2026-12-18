package ch.uetlib.core.image.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;

class ImageUtilsTest {

    private static byte[] jpeg(final int width, final int height) throws IOException {
        return ImageUtils.imageToBytes(
                new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR), "jpg");
    }

    @Test
    void imageFromBytes_withMaxPixels_doesNotSubsampleImageWithinLimit() throws Exception {
        final var image = ImageUtils.imageFromBytes(jpeg(400, 200), 80_000);

        assertEquals(400, image.getWidth());
        assertEquals(200, image.getHeight());
    }

    @Test
    void imageFromBytes_withMaxPixels_subsamplesImageAboveLimit() throws Exception {
        // 80'000 pixels with a limit of 20'000 pixels: scaled down by 2 in both directions
        final var image = ImageUtils.imageFromBytes(jpeg(400, 200), 20_000);

        assertEquals(200, image.getWidth());
        assertEquals(100, image.getHeight());
    }

    @Test
    void imageFromBytes_withMaxPixels_subsamplesByWholeFactorStayingBelowLimit() throws Exception {
        final var image = ImageUtils.imageFromBytes(jpeg(400, 200), 10_000);

        assertEquals(134, image.getWidth());
        assertEquals(67, image.getHeight());
    }

    @Test
    void imageFromBytes_withMaxPixels_rejectsNonPositiveLimit() {
        assertThrows(
                IllegalArgumentException.class, () -> ImageUtils.imageFromBytes(new byte[0], 0));
    }

    @Test
    void transformImage_returnsSameImageIfThereIsNothingToTransform() {
        final var image = new BufferedImage(40, 20, BufferedImage.TYPE_3BYTE_BGR);
        final var info = new ExifTransform.ImageInformation(1, 40, 20);

        assertSame(image, ExifTransform.transformImage(image, new AffineTransform(), info));
    }

    @Test
    void transformImage_swapsDimensionsForRotatedOrientation() {
        final var image = new BufferedImage(40, 20, BufferedImage.TYPE_3BYTE_BGR);
        final var info = new ExifTransform.ImageInformation(6, 40, 20);

        final var transformed =
                ExifTransform.transformImage(
                        image, ExifTransform.getExifTransformation(info), info);

        assertEquals(20, transformed.getWidth());
        assertEquals(40, transformed.getHeight());
    }
}
