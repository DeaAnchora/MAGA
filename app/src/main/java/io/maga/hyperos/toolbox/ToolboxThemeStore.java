package io.maga.hyperos.toolbox;

import android.content.Context;
import android.provider.Settings;
import java.util.concurrent.TimeUnit;

public final class ToolboxThemeStore {
    private ToolboxThemeStore() {}
    public static final String MODE="maga_toolbox_mode", NORMAL="maga_toolbox_normal_sidebar";
    public static final int MODE_OFF=0, MODE_DARK=1, MODE_LIQUID_GLASS=2;
    public record Config(int mode, boolean normalSidebar) {
        public Config { if (mode<0 || mode>2) mode=MODE_OFF; }
        public String label() { return switch(mode) {
            case 1 -> "跟随工具箱深色";
            case 2 -> "统一液态毛玻璃";
            default -> "关闭";
        }; }
    }
    public static final Config DEFAULT=new Config(0,false);
    public static Config read(Context c) {
        var r=c.getContentResolver();
        return new Config(Settings.Global.getInt(r,MODE,0),Settings.Global.getInt(r,NORMAL,0)==1);
    }
    private static boolean put(Context c,Config v) throws Exception {
        var r=c.getContentResolver(); int side=v.normalSidebar?1:0;
        try {
            if(Settings.Global.putInt(r,NORMAL,side) && Settings.Global.putInt(r,MODE,v.mode) && read(c).equals(v)) return true;
        } catch(SecurityException ignored) {}
        Process p=new ProcessBuilder("su","-c","settings put global "+NORMAL+" "+side+" && settings put global "+MODE+" "+v.mode).start();
        try { return p.waitFor(12,TimeUnit.SECONDS) && p.exitValue()==0 && read(c).equals(v); }
        finally { p.destroy(); }
    }
    public static synchronized boolean write(Context c,Config next) {
        Config old=read(c);
        try { if(old.equals(next)||put(c,next)) return true; }
        catch(Exception ignored) {}
        try { if(!read(c).equals(old)) put(c,old); } catch(Exception ignored) {}
        return false;
    }
}