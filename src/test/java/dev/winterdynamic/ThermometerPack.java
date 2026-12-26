package dev.winterdynamic;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.zip.*;
import javax.imageio.ImageIO;

/** Generate the entire pack from a shared pixel grid so only the liquid changes. */
public final class ThermometerPack {
    private static final int[] COLORS = {0x4757ef,0x3376ff,0x209efe,0x17c2ff,
            0x13dce6,0x21e3bc,0x6ee979,0xc0e444,0xffd340,0xff9b25,0xff6a28,0xff3936,0xe81545};

    private static void rect(Graphics2D g,int x,int y,int w,int h,int rgb) {
        g.setColor(new Color(rgb));
        g.fillRect(x,y,w,h);
    }

    private static BufferedImage sprite(int level) {
        BufferedImage im = new BufferedImage(32,32,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = im.createGraphics();
        int ink=0x192139, gold=0xefab51, ivory=0xffefc6, brass=0x995233;
        // Stepped brass case, graduated ceramic face and inset glass.
        rect(g,11,0,9,24,ink);
        rect(g,9,2,13,22,ink);
        rect(g,10,3,11,20,brass);
        rect(g,11,2,9,21,gold);
        rect(g,12,1,7,1,0xffd67b);
        rect(g,10,3,1,17,0xffe399);
        rect(g,12,3,7,19,ivory);
        rect(g,19,3,1,18,0xc78244);
        rect(g,12,3,4,21,ink);
        rect(g,13,4,2,19,0x526581);
        rect(g,13,4,1,18,0x93bad2);
        for(int i=0;i<9;i++) rect(g,16,4+i*2,i%2==0?3:2,1,i==4?0xbb3930:0x52384a);
        rect(g,9,21,13,8,ink);
        rect(g,8,23,15,5,ink);
        rect(g,11,20,9,11,ink);
        rect(g,13,30,5,2,ink);
        rect(g,10,22,11,6,brass);
        rect(g,9,23,13,4,gold);
        rect(g,11,21,9,8,gold);
        rect(g,12,28,7,2,brass);
        rect(g,10,23,1,3,ivory);
        rect(g,11,23,9,4,ink);
        rect(g,12,22,7,6,ink);
        rect(g,13,21,5,8,ink);
        int color=COLORS[level];
        int top=21-(int)Math.round(level*17.0/12);
        rect(g,13,top,2,24-top,color);
        rect(g,12,24,7,2,color);
        rect(g,13,23,5,4,color);
        rect(g,14,22,3,6,color);
        rect(g,14,27,3,1,new Color(color).darker().getRGB());
        rect(g,13,top,1,1,0xf5ffff);
        rect(g,13,24,2,1,0xffffff);
        rect(g,14,23,1,1,0xf4ffff);
        g.dispose();
        return im;
    }

    private static void entry(ZipOutputStream zip,String path,byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(path);
        e.setTime(0);
        zip.putNextEntry(e);
        zip.write(data);
        zip.closeEntry();
    }
    private static void json(ZipOutputStream z,String name,String text) throws IOException {
        entry(z,name,text.getBytes(StandardCharsets.UTF_8));
    }
    private static byte[] png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image,"png",bytes);
        return bytes.toByteArray();
    }
    public static void main(String[] args) throws IOException {
        Path dir=Files.createDirectories(Path.of(args[0]));
        var strip = new BufferedImage(13*88,148,BufferedImage.TYPE_INT_RGB);
        var g=strip.createGraphics();
        rect(g,0,0,strip.getWidth(),148,0x192537);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.setFont(new Font("SansSerif",Font.BOLD,15));
        try(var z=new ZipOutputStream(Files.newOutputStream(dir.resolve("WinterDynamic-Thermometers-26.3.zip")))) {
            json(z,"pack.mcmeta","""
                    {"pack":{"description":"Winter Dynamic • Градусник • 13 делений","min_format":[97,1],"max_format":[97,1]}}
                    """);
            var icon=new BufferedImage(128,128,BufferedImage.TYPE_INT_RGB);
            var ig=icon.createGraphics();
            rect(ig,0,0,128,128,0x192537);
            ig.drawImage(sprite(2),-12,16,96,96,null);
            ig.drawImage(sprite(11),44,16,96,96,null);
            ig.dispose();
            entry(z,"pack.png",png(icon));
            for(int i=0;i<13;i++) {
                String name="thermometer_"+i;
                var im=sprite(i);
                String root="assets/winterdynamic/";
                entry(z,root+"textures/item/"+name+".png",png(im));
                json(z,root+"items/"+name+".json","""
                    {"model":{"type":"minecraft:model","model":"winterdynamic:item/%s"}}
                    """.formatted(name));
                json(z,root+"models/item/"+name+".json","""
                    {"parent":"minecraft:item/generated","textures":{"layer0":"winterdynamic:item/%s"}}
                    """.formatted(name));
                g.drawImage(im,i*88-4,10,96,96,null);
                g.setColor(new Color(COLORS[i]));
                String label=(i>6?"+":"")+(i*5-30)+" °C";
                g.drawString(label,i*88+44-g.getFontMetrics().stringWidth(label)/2,131);
            }
        }
        g.dispose();
        Files.write(dir.resolve("Thermometers.png"),png(strip));
    }
}
