package makamys.neodymium.lod;
import java.nio.FloatBuffer;

/** Fine zoom must notice a sub-degree pan/roll; stable float matrices must never churn selection. */
public class LodViewTurnCheck {
    static FloatBuffer matrix(double degrees,boolean roll){
        double a=Math.toRadians(degrees);FloatBuffer m=FloatBuffer.allocate(16);
        m.put(0,(float)Math.cos(a));m.put(15,1);
        if(roll){m.put(4,(float)Math.sin(a));m.put(1,(float)-Math.sin(a));m.put(5,(float)Math.cos(a));m.put(10,1);}
        else{m.put(8,(float)Math.sin(a));m.put(2,(float)-Math.sin(a));m.put(5,1);m.put(10,(float)Math.cos(a));}
        return m;
    }
    static FloatBuffer projection(double scale){FloatBuffer p=FloatBuffer.allocate(16);p.put(5,(float)(scale*756.233667/1080));p.put(0,p.get(5)*1080/1920);return p;}
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    public static void main(String[] args){
        for(double scale:new double[]{.8079971768,.8079971768*16,.8079971768*64,128,.8079971768*256,512})for(boolean roll:new boolean[]{false,true}){
            FloatBuffer p=projection(scale),m=matrix(37.2,roll);LodView view=new LodView();view.update(m,p,1920,1080);long before=view.revision();
            for(int frame=0;frame<10000;frame++)view.update(m,p,1920,1080);
            require(view.revision()==before,"Float normalization noise repeatedly invalidated unchanged view");
            view.update(matrix(37.7,roll),p,1920,1080);
            require((view.revision()!=before)==(scale>1),"Half-degree pan/roll did not follow zoom demand");
            view=new LodView();view.update(matrix(0,roll),p,1920,1080);before=view.revision();double first=0;
            for(int step=1;step<=4000;step++){double degrees=step*.001;view.update(matrix(degrees,roll),p,1920,1080);if(view.revision()!=before){first=degrees;break;}}
            double expected=Math.toDegrees(Math.acos(.9986))/Math.max(1,view.scale());
            require(first>=expected-.002&&first<=expected+.002,"Angular demand threshold diverged from projected scale");
            LodView saved=new LodView(view);before=saved.revision();saved.update(matrix(first,roll),p,1920,1080);
            require(saved.revision()==before,"Selection snapshot lost normalized orientation");
        }
        LodView recovering=new LodView();FloatBuffer p=projection(64);recovering.update(matrix(0,false),p,1920,1080);
        recovering.update(FloatBuffer.allocate(16),p,1920,1080);long before=recovering.revision();recovering.update(matrix(0,false),p,1920,1080);
        require(recovering.revision()!=before,"Invalid transform prevented later orientation recovery");
        System.out.println("PASS: 120000 unchanged zoom views do not churn; half-degree yaw/roll updates fine demand through 256x and high resolutions; surface hysteresis, projected turn thresholds, snapshots and invalid-view recovery retained");
    }
}
