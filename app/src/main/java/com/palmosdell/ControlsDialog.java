package com.palmosdell;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One native, scrollable dialog for the complete controls hierarchy. */
final class ControlsDialog extends BaseAdapter {
    private final AlertDialog dialog;
    private final Controls menu;

    ControlsDialog(Activity activity,Controls.Page root) {
        menu=new Controls(root,this::dismiss);
        dialog=new AlertDialog.Builder(activity)
            .setTitle("PalmOS controls").setAdapter(this,null)
            .setNegativeButton("Back",null).setPositiveButton("Close",null).create();
    }

    private void dismiss() { dialog.dismiss(); }

    void show() {
        dialog.show();
        dialog.getListView().setOnItemClickListener((parent,view,position,id)->{
            Controls.Entry entry=getItem(position);
            entry.select.run();
            if(dialog.isShowing())update(entry.group);
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->back());
        dialog.setOnKeyListener((d,key,event)->{
            if(key!=KeyEvent.KEYCODE_BACK||!menu.canGoBack())return false;
            if(event.getAction()==KeyEvent.ACTION_UP&&!event.isCanceled())back();
            return true;
        });
        update(true);
    }

    private void back() { menu.back();update(true); }
    private void update(boolean newPage) {
        dialog.setTitle(menu.title);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(menu.canGoBack()?View.VISIBLE:View.GONE);
        notifyDataSetChanged();
        if(newPage)dialog.getListView().setSelection(0);
    }

    @Override public int getCount(){return menu.rows.size();}
    @Override public Controls.Entry getItem(int index){return menu.rows.get(index);}
    @Override public long getItemId(int index){return index;}
    @Override public View getView(int index,View recycled,ViewGroup parent) {
        Row row=recycled==null?new Row(parent): (Row)recycled;
        Controls.Entry item=getItem(index);
        row.label.setText(item.label);
        row.detail.setText(item.detail);
        row.detail.setVisibility(item.detail.isEmpty()?View.GONE:View.VISIBLE);
        row.arrow.setVisibility(item.group?View.VISIBLE:View.GONE);
        return row;
    }

    private static final class Row extends LinearLayout {
        final TextView label,detail,arrow;
        Row(ViewGroup parent) {
            super(parent.getContext());
            float scale=getResources().getDisplayMetrics().density;
            int x=Math.round(18*scale),y=Math.round(7*scale);
            setPadding(x,y,x,y);
            setMinimumHeight(Math.round(48*scale));
            setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout lines=new LinearLayout(getContext());
            lines.setOrientation(VERTICAL);
            label=new TextView(getContext());
            label.setTextSize(17);
            detail=new TextView(getContext());
            detail.setTextSize(13);
            detail.setAlpha(0.78f);
            lines.addView(label);
            lines.addView(detail);
            addView(lines,new LayoutParams(0,LayoutParams.WRAP_CONTENT,1));
            arrow=new TextView(getContext());
            arrow.setText("›");
            arrow.setTextSize(24);
            arrow.setPadding(y,0,0,0);
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(arrow);
        }
    }
}
