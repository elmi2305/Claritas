import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.ImageIO;

/** A failure detector, never a substitute for a settled reference.
 * Compare like-lens 960x540 center crops against a later held frame. */
public final class HorizonCropDrift {
    private static BufferedImage image(Path p)throws Exception{
        BufferedImage f=ImageIO.read(p.toFile());
        if(f==null||f.getWidth()!=1280||f.getHeight()!=720)throw new IllegalArgumentException(p.toString());
        return f;
    }
    private static void compare(Path root,String a,String b)throws Exception{
        BufferedImage early=image(root.resolve(a+".png")),late=image(root.resolve(b+".png"));
        long all=0,changed=0,large=0,sum=0,sky=0,water=0;
        for(int y=90;y<630;y++)for(int x=160;x<1120;x++){
            int s=early.getRGB(x,y),t=late.getRGB(x,y),diff=0;
            for(int i=0;i<24;i+=8)diff=Math.max(diff,Math.abs(((s>>i)&255)-((t>>i)&255)));
            ++all;sum+=diff;
            if(diff>0)++changed;
            if(diff>=32)++large;
            if(blue(s)!=blue(t))++water;
            if((s==early.getRGB(160,90))!=(t==late.getRGB(160,90)))++sky;
        }
        System.out.printf(Locale.ROOT,"%s vs %s: any=%d large=%d (%.3f%%) meanMaxChannel=%.3f blueClassFlips=%d skyColorFlips=%d%n",
                a,b,changed,large,100.0*large/all,(double)sum/all,water,sky);
    }
    private static boolean blue(int c){
        return (c&255)>2*((c>>16)&255) && (c&255)>1.5*((c>>8)&255);
    }
    public static void main(String[] args)throws Exception{
        Path root=Path.of(args[0]);
        if(!Files.isRegularFile(root.resolve("summary.json")))throw new IllegalArgumentException("Expected benchmark directory");
        if(Files.isRegularFile(root.resolve("profile-primary-64-970.png"))){
            for(String name:new String[]{"profile-primary-64","profile-oblique-64","profile-fresh-16","profile-return-64"}){
                compare(root,name+"-970",name+"-3200");
                compare(root,name+"-2000",name+"-3200");
            }
            return;
        }
        for(String name:new String[]{"first-16","same-heading-64","other-heading-16","other-heading-64","immediate-turn-64","return-64"}){
            compare(root,name+"-970",name+"-3200");
            compare(root,name+"-2000",name+"-3200");
        }
        compare(root,"same-heading-64-970","return-64-3200");
    }
}
