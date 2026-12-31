package com.palmosdell;

/** Exercise navigation and in-place edits independently of Android views. */
public final class ControlsCheck {
    private boolean enabled;
    private int closed, actions;
    private void root(Controls m) {
        m.title="Home";
        m.group("Options",enabled?"On":"Off",this::options);
    }
    private void options(Controls m) {
        m.title="Options";
        m.setting("Toggle",enabled?"On":"Off",()->enabled=!enabled);
        m.group("Nested","",sub->{
            sub.title="Nested";
            sub.action("Save",()->{
                if(closed!=1)throw new AssertionError("Action before dismissal");
                actions++;
            });
        });
    }
    private void check(){
        if(PerformanceProfile.fromSaved(-1,false)!=PerformanceProfile.BALANCED ||
           PerformanceProfile.fromSaved(-1,true)!=PerformanceProfile.FAST ||
           PerformanceProfile.fromSaved(3,false)!=PerformanceProfile.TURBO ||
           PerformanceProfile.fromSaved(4,true)!=PerformanceProfile.UNLIMITED)
            throw new AssertionError("Performance migration");
        Controls menu=new Controls(this::root,()->closed++);
        if(menu.canGoBack()||!menu.rows.get(0).group)throw new AssertionError("Root");
        menu.rows.get(0).select.run();
        for(int i=0;i<3;i++)menu.rows.get(0).select.run();
        if(!enabled||closed!=0||menu.rows.size()!=2||!"On".equals(menu.rows.get(0).detail))
            throw new AssertionError("In-place edit");
        menu.rows.get(1).select.run();
        if(!menu.title.equals("Nested"))throw new AssertionError("Nested page");
        menu.back();
        if(!menu.title.equals("Options")||!menu.canGoBack())throw new AssertionError("Parent");
        menu.back();
        if(menu.canGoBack()||!"On".equals(menu.rows.get(0).detail)||closed!=0)
            throw new AssertionError("Home status");
        menu.rows.get(0).select.run();
        menu.rows.get(1).select.run();
        menu.rows.get(0).select.run();
        if(actions!=1||closed!=1)throw new AssertionError("Action count");
        new Controls(this::root,()->closed++).back();
        if(closed!=2)throw new AssertionError("Back at root");
        System.out.println("Menu navigation, status refresh, repeated edits and dismissal passed");
    }
    public static void main(String[] args){new ControlsCheck().check();}
}
