import com.getjobs.desktop.DesktopIcon;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Build-time only: a Windows ICO directory followed by one lossless PNG per size. */
public final class BuildDesktopIcon {
    public static void main(String[] args) throws IOException {
        var images = DesktopIcon.windowImages();
        var directory = ByteBuffer.allocate(6 + 16 * images.size()).order(ByteOrder.LITTLE_ENDIAN);
        directory.putShort((short) 0).putShort((short) 1).putShort((short) images.size());
        var pngs = new ByteArrayOutputStream();
        for (var image : images) {
            int offset = pngs.size();
            if (!ImageIO.write((BufferedImage) image, "png", pngs)) throw new IOException("Missing PNG encoder");
            byte edge = (byte) image.getWidth(null); // 0 represents 256px in ICO.
            directory.put(edge).put(edge).putShort((short) 0).putShort((short) 1).putShort((short) 32)
                    .putInt(pngs.size() - offset).putInt(directory.capacity() + offset);
        }
        try (var out = Files.newOutputStream(Path.of(args[0]))) {
            out.write(directory.array());
            pngs.writeTo(out);
        }
    }
}
