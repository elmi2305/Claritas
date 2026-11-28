package makamys.neodymium.lod;

import java.util.Random;

/** Independent eight-corner plane oracle for terrain selection and visible work priority. */
public final class LodBoxVisibilityCheck {
    static double value(LodView v,String field)throws Exception{return LodProjectionConeCheck.get(v,field);}
    static boolean sphere(LodView v,double dx,double dz,double size,double y)throws Exception{
        double x=dx+size/2,z=dz+size/2,h=160-y,r=size*.707107+160;
        double d=value(v,"fx")*x+value(v,"fy")*h+value(v,"fz")*z;
        double a=(value(v,"rx")*x+value(v,"ry")*h+value(v,"rz")*z)*value(v,"coneX");
        double b=(value(v,"ux")*x+value(v,"uy")*h+value(v,"uz")*z)*value(v,"coneY");
        return d+r>=0&&Math.abs(a)<=d+r*Math.hypot(value(v,"coneX"),1)&&Math.abs(b)<=d+r*Math.hypot(value(v,"coneY"),1);
    }
    static boolean corners(LodView v,double dx,double dz,double size,double y)throws Exception{
        double[] maximum={-Double.MAX_VALUE,-Double.MAX_VALUE,-Double.MAX_VALUE,-Double.MAX_VALUE,-Double.MAX_VALUE};
        double rx=value(v,"rx"),ry=value(v,"ry"),rz=value(v,"rz"),ux=value(v,"ux"),uy=value(v,"uy"),uz=value(v,"uz");
        double fx=value(v,"fx"),fy=value(v,"fy"),fz=value(v,"fz"),cx=value(v,"coneX"),cy=value(v,"coneY");
        for(int corner=0;corner<8;++corner){
            double x=dx+((corner&1)==0?0:size),h=((corner&2)==0?0:320)-y,z=dz+((corner&4)==0?0:size);
            double d=fx*x+fy*h+fz*z,r=(rx*x+ry*h+rz*z)*cx,u=(ux*x+uy*h+uz*z)*cy;
            double[] distances={d,d-r,d+r,d-u,d+u};
            for(int p=0;p<5;++p)maximum[p]=Math.max(maximum[p],distances[p]);
        }
        for(double m:maximum)if(m<0)return false;return true;
    }
    public static void main(String[] args)throws Exception{
        LodView overhead=LodProjectionConeCheck.camera(0,60,1);
        if(!sphere(overhead,-32768,32768,65536,2000)||overhead.visible(-32768,32768,65536,2000))
            throw new AssertionError("A distant 64k box outside the view still received focused work");
        if(Double.isFinite(overhead.focusDistance(-32768,32768,65536,2000,128)))
            throw new AssertionError("Entirely hidden terrain still received finite loading priority");
        Random random=new Random(0x7465727261696eL);int removed=0,checked=0;
        for(int camera=0;camera<80;++camera){
            LodView v=LodProjectionConeCheck.camera(random.nextDouble()*360,random.nextDouble()*160-80,Math.pow(4,random.nextDouble()*3));
            double height=new double[]{175,1000,2000,4000,8000,65536,131072}[camera%7];
            for(int n=0;n<3000;++n){
                int span=16<<random.nextInt(15);double x=(random.nextDouble()*8-4)*span,z=(random.nextDouble()*8-4)*span;
                boolean expected=corners(v,x,z,span,height),actual=v.visible(x,z,span,height);
                if(expected&&!actual)throw new AssertionError("A visible terrain box was culled");
                if(!expected&&actual)throw new AssertionError("Unexpected non-boundary plane mismatch");
                if(!actual&&sphere(v,x,z,span,height))++removed;++checked;
            }
        }
        if(removed<1000)throw new AssertionError("No meaningful sphere over-selection witnesses");
        System.out.println("PASS: "+checked+" eight-corner box comparisons; "+removed+" false visible sphere classifications removed; heights175..131072 and 1x..64x lenses");
    }
}
