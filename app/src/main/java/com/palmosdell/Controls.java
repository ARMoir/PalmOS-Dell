package com.palmosdell;

import java.util.ArrayList;
import java.util.List;

/** Rebuild each page from live settings, including when navigating back. */
final class Controls {
    interface Page { void fill(Controls menu); }

    static final class Entry {
        final String label, detail;
        final Runnable select;
        final boolean group;
        Entry(String label,String detail,boolean group,Runnable select) {
            this.label=label;
            this.detail=detail;
            this.group=group;
            this.select=select;
        }
    }

    private final List<Page> history=new ArrayList<>();
    private final Runnable dismiss;
    final List<Entry> rows=new ArrayList<>();
    String title;

    Controls(Page root,Runnable dismiss) {
        this.dismiss=dismiss;
        open(root);
    }

    private void open(Page page) {
        history.add(page);
        refresh();
    }

    private void refresh() {
        rows.clear();
        history.get(history.size()-1).fill(this);
    }

    boolean canGoBack() { return history.size()>1; }
    void back() {
        if(!canGoBack()){dismiss.run();return;}
        history.remove(history.size()-1);
        refresh();
    }

    void group(String label,String detail,Page page) {
        rows.add(new Entry(label,detail,true,()->open(page)));
    }
    void action(String label,Runnable action) { action(label,"",action); }
    void action(String label,String detail,Runnable action) {
        rows.add(new Entry(label,detail,false,()->{dismiss.run();action.run();}));
    }
    void setting(String label,String value,Runnable change) {
        rows.add(new Entry(label,value,false,()->{change.run();refresh();}));
    }
}
