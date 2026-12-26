// SPDX-FileCopyrightText: 2026 Blenmine Authors
// SPDX-License-Identifier: GPL-3.0-or-later
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** The logo on its background, for the sites and the list of mods: {@code java Tile.java <logo.png> <file.png> <size>} */
public class Tile {
    public static void main(String[] args) throws Exception {
        BufferedImage logo = ImageIO.read(new File(args[0]));
        int size = Integer.parseInt(args[2]), big = 1600;
        BufferedImage tile = new BufferedImage(big, big, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = tile.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setPaint(new RadialGradientPaint(big * 0.5f, big * 0.42f, big * 0.75f, new float[] {0, 1}, new Color[] {new Color(0x2B3650), new Color(0x0D1322)}));
        g.fill(new RoundRectangle2D.Float(0, 0, big, big, big * 0.22f, big * 0.22f));
        int in = Math.round(big * 0.05f);
        g.drawImage(logo, in, in, big - 2 * in, big - 2 * in, null);
        g.dispose();
        while (tile.getWidth() / 2 >= size) tile = resized(tile, tile.getWidth() / 2);
        ImageIO.write(resized(tile, size), "png", new File(args[1]));
    }

    private static BufferedImage resized(BufferedImage image, int size) {
        BufferedImage small = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(image, 0, 0, size, size, null);
        g.dispose();
        return small;
    }
}
