import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

// Original retro medallion artwork; not official Palm artwork.
public final class BrandArt {
    public static void main(String[] args) throws Exception {
        BufferedImage icon = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = icon.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 24, new Color(245, 249, 252), 420, 488, new Color(109, 125, 144)));
        g.fill(new Ellipse2D.Float(14, 14, 484, 484));
        g.setPaint(new GradientPaint(0, 32, new Color(97, 113, 132), 0, 480, new Color(229, 239, 247)));
        g.fill(new Ellipse2D.Float(24, 24, 464, 464));
        g.setPaint(new RadialGradientPaint(new Point2D.Float(190, 133), 404,
            new float[]{0f, .62f, 1f}, new Color[]{new Color(47, 104, 183), new Color(17, 48, 110), new Color(7, 23, 59)}));
        g.fill(new Ellipse2D.Float(34, 34, 444, 444));
        Font font = new Font(Font.SANS_SERIF, Font.PLAIN, 151);
        g.setFont(font);
        FontMetrics m = g.getFontMetrics();
        String word = "palm";
        int x = (512 - m.stringWidth(word)) / 2;
        int y = (512 + m.getAscent() - m.getDescent()) / 2;
        g.setColor(new Color(0, 12, 39, 160));
        g.drawString(word, x, y + 4);
        g.setColor(Color.WHITE);
        g.drawString(word, x, y);
        g.dispose();
        ImageIO.write(icon, "png", new File(args[0]));
    }
}
