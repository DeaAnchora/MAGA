package io.maga.hyperos.toolbox;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Point;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import java.lang.reflect.*;
import java.util.*;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import static de.robv.android.xposed.XposedHelpers.*;
import static io.maga.hyperos.toolbox.ToolboxThemeStore.*;

/** Runs only in SecurityCenter's window service. No settings writes in the host. */
public final class ToolboxThemeHooks {
    private static final String BOX="com.miui.gamebooster.windowmanager.newbox.", TAG="MAGA/toolbox";
    private final ClassLoader loader;
    private final Class<?> blur;
    private final Method material;
    private final Map<View,java.lang.ref.WeakReference<Card>> observed=new WeakHashMap<>();
    private final Set<View> changed=Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<String> messages=new HashSet<>();
    private final ThreadLocal<Boolean> internal=new ThreadLocal<>();
    private Class<?> type(String name) { return findClass(name,loader); }
    private Object api(String owner,String method,Object... args) { return callStaticMethod(type(owner),method,args); }
    private interface Action { void run() throws Throwable; }
    private void safe(Action a) {
        try { a.run(); } catch(Throwable t) { error(t); }
    }
    private void error(Throwable t) {
        if(messages.add(t.toString())) Log.w(TAG,"reflection / apply",t);
    }
    public ToolboxThemeHooks(ClassLoader cl) throws Exception {
        loader=cl;
        blur=type("com.miui.common.utils.n");
        List<Method> candidates=new ArrayList<>();
        for(Method m:blur.getDeclaredMethods()) if(Modifier.isStatic(m.getModifiers()) && m.getReturnType()==void.class &&
                Arrays.equals(m.getParameterTypes(),new Class<?>[]{ViewGroup.class,int.class,Context.class})) candidates.add(m);
        material=candidates.size()==1?candidates.get(0):blur.getDeclaredMethod("l",ViewGroup.class,int.class,Context.class);
        material.setAccessible(true);
        XposedBridge.hookMethod(material,new XC_MethodHook(){
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if(internal.get()!=null || p.hasThrowable()) return;
                safe(()->{
                    ViewGroup v=(ViewGroup)p.args[0];
                    if((int)p.args[1]!=color(v)) return;
                    // nb.n / nb.p are wild-mode toasts, not toolbox cards.
                    String name=v.getClass().getName();
                    if(name.equals(BOX+"z1") || contains(v,"game_toolbox_main_container")) watch(v,"game");
                    else if(entry(v).equals("main_content") && (contains(v,"lv_main_container") || videoCaller())) watch(v,"video");
                });
            }
        });
        // U is posted from both TurboLayout.k(Resources) and l(int). Reused
        // windows may be configured again without an intervening detach.
        safe(()->findAndHookMethod(type(BOX+"TurboLayout"),"U",new XC_MethodHook(){
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if(changed.isEmpty()) return;
                safe(()->{
                    ViewGroup dock=(ViewGroup)field(p.thisObject,BOX+"p0","m");
                    if(changed.remove(dock)) clear(dock);
                });
            }
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if(p.hasThrowable()) return;
                safe(()->{
                    ViewGroup turbo=(ViewGroup)p.thisObject;
                    Config c=read(turbo.getContext());
                    for(var ref:new ArrayList<>(observed.values())) {
                        Card card=ref.get();
                        if(card!=null && card.root.isAttachedToWindow() && card.root.getRootView()==turbo.getRootView()
                                && (card.applied!=(c.mode()==MODE_LIQUID_GLASS) || (card.applied && card.darkTheme!=night(card.root))))
                            safe(card::refresh);
                    }
                    // Without token support U would pick n.l, not S's adaptive branch.
                    if(c.mode()!=MODE_LIQUID_GLASS || Boolean.TRUE.equals(api("qq.g","u",turbo.getContext())) ||
                            !Boolean.TRUE.equals(api("qq.g","s",turbo.getContext()))) return;
                    String title=String.valueOf(callMethod(field(turbo,"pa.a","j"),"b"));
                    if(!title.equals("VtbAssistantView") && !title.equals("FloatAssistantView")) return;
                    ViewGroup dock=(ViewGroup)field(turbo,BOX+"p0","m");
                    if(dock==null) return;
                    clear(dock);
                    try { callMethod(turbo,"S"); changed.add(dock); }
                    catch(Throwable t){dark(dock);throw t;}
                });
            }
        }));
        safe(()->findAndHookMethod(type(BOX+"TurboLayout"),"S",new XC_MethodHook(){
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                safe(()->{
                    ViewGroup turbo=(ViewGroup)p.thisObject;
                    Config c=read(turbo.getContext());
                    ViewGroup dock=(ViewGroup)field(turbo,BOX+"p0","m");
                    if(dock==null) return;
                    String title=String.valueOf(callMethod(field(turbo,"pa.a","j"),"b"));
                    String kind=switch(title){case "FloatAssistantView"->"game";case "VtbAssistantView"->"video";case "DockAssistantView"->"normal";default->"unknown";};
                    if(changed.remove(dock)) clear(dock);
                    if(c.mode()!=MODE_DARK || kind.equals("unknown") || (kind.equals("normal")&&!c.normalSidebar())) return;
                    if(color(dock)==0) return;
                    safe(()->callMethod(dock,"M"));
                    callStaticMethod(blur,"k",turbo,true);
                    clear(dock);
                    dark(dock);
                    changed.add(dock);
                    p.setResult(null); // U continues to apply the standalone shadow and rounded outline.
                    report(dock,kind,title,c,"native-dark",false);
                });
            }
        }));
    }
    private static Object field(Object owner,String type,String fallback) throws Exception {
        for(Field f:owner.getClass().getDeclaredFields()) if(f.getType().getName().equals(type)) {
            f.setAccessible(true);return f.get(owner);
        }
        return getObjectField(owner,fallback);
    }
    private static boolean videoCaller(){
        for(StackTraceElement e:Thread.currentThread().getStackTrace()) if(e.getClassName().equals("fb.p")) return true;
        return false;
    }
    static String entry(View v){
        if(v.getId()<=0) return "-";
        try{return v.getResources().getResourceEntryName(v.getId());}catch(RuntimeException ignored){return "-";}
    }
    private static int id(View v,String name,String type){return v.getResources().getIdentifier(name,type,"com.miui.securitycenter");}
    private static int color(View v){return id(v,"game_toolbox_background_color","color");}
    private static boolean contains(View v,String name){int i=id(v,name,"id");return i!=0 && v.findViewById(i)!=null;}
    private static boolean night(View v){return (v.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;}
    private void report(View v,String kind,String title,Config c,String result,boolean contrast){
        String msg="mode="+c.mode()+" panel="+kind+" target="+v.getClass().getName()+"/"+entry(v)+" window="+title+" night="+night(v)+" material="+result+" contrast="+contrast;
        if(messages.size()<96 && messages.add(msg)) Log.i(TAG,msg);
    }
    private void clear(ViewGroup v){
        safe(()->api("qq.g","l",v)); // clear blend and gradient
        safe(()->api("qq.g","k",v)); // reset blur modes
        safe(()->api("qq.m","B",v,new float[0])); // setMiGlass(empty)
        safe(()->api("qq.m","F",v,0)); // setMiViewMaterialType(0)
        callStaticMethod(blur,"g",v,new ArrayList<Point>());
        v.setBackgroundColor(0);
    }
    private void dark(ViewGroup v) throws Exception {
        internal.set(true);
        try { material.invoke(null,v,color(v),v.getContext()); } finally { internal.remove(); }
    }
    private String glass(ViewGroup v){
        clear(v);
        callStaticMethod(blur,"k",v,true);
        try {
            if(Boolean.TRUE.equals(api("qq.g","u",v.getContext()))){
                Object builder=newInstance(type("miuix.theme.token.MaterialToken$b"),40);
                Object params=getStaticObjectField(type("com.miui.gamebooster.utils.q"),"a");
                Object token=callMethod(callMethod(builder,"i",params),"a");
                Object glass=Objects.requireNonNull(callMethod(api("qq.j","a",token),"e"));
                api("qq.g","c",v,glass);
                return "MaterialToken";
            }
        } catch(Throwable t){error(t);clear(v);}
        callStaticMethod(blur,"h",v,1);
        callStaticMethod(blur,"i",v,100);
        callStaticMethod(blur,"j",v,1);
        boolean d=night(v);
        callStaticMethod(blur,"g",v,List.of(new Point(d?0xff777777:0xff919191,107),new Point(d?0xff1a7300:0xffccfa00,106)));
        return "legacy-100";
    }
    private void watch(ViewGroup v,String kind){
        var existing=observed.get(v);
        if(existing!=null && existing.get()!=null){
            if(v.isAttachedToWindow()) safe(existing.get()::refresh);
            return;
        }
        Card card=new Card(v,kind);
        observed.put(v,new java.lang.ref.WeakReference<>(card));
        v.addOnAttachStateChangeListener(card);
        if(v.isAttachedToWindow()) card.onViewAttachedToWindow(v);
    }
    private final class Card implements View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        final ViewGroup root;
        final String kind;
        final ToolboxContrast colors=new ToolboxContrast();
        boolean applied,darkTheme;
        Card(ViewGroup v,String kind){root=v;this.kind=kind;}
        public void onViewAttachedToWindow(View v){safe(this::refresh);}
        public void onViewDetachedFromWindow(View v){safe(this::restore);}
        public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
            if(applied) safe(()->colors.adapt(root));
        }
        void restore() throws Exception {
            if(!applied) return;
            root.removeOnLayoutChangeListener(this);
            colors.restore();clear(root);dark(root);applied=false;
        }
        void refresh() throws Throwable {
            restore();
            Config c=read(root.getContext());
            if(c.mode()!=MODE_LIQUID_GLASS) return;
            applied=true;darkTheme=night(root);
            try {
                String path=glass(root);
                root.addOnLayoutChangeListener(this);
                colors.adapt(root);
                String title=root.getRootView().getLayoutParams() instanceof WindowManager.LayoutParams w?String.valueOf(w.getTitle()):"-";
                report(root,kind,title,c,path,true);
            } catch(Throwable t){safe(this::restore);throw t;}
        }
    }
}
