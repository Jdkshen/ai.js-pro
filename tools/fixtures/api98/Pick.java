package org.example.aijspro.k40.actionsd9a3a974;

import android.app.Activity;
import android.content.ClipData;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import static android.view.accessibility.AccessibilityNodeInfo.*;

/** A single accessible composite control for testing unfiltered global actions. */
public final class Pick extends Activity {
    private static final String TAG = "Api98Actions";
    private static final String VALUE = "ABCDEFGH";
    private ViewGroup host;
    private TextView title, item, details, menu, notice, status;
    private EditText editor;
    private SeekBar range;
    private Board board;
    private String op = "idle", nonce = "start";
    private boolean reading, complete;
    // This editor deliberately implements a private clipboard. Never open the system clipboard.
    private ClipData clip;

    private final class Board extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        Board() { super(Pick.this); pen.setTextSize(dp(18)); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            for (int r = 0; r < 5; r++) for (int c = 0; c < 3; c++) {
                int x = c * getWidth(), y = r * getHeight();
                pen.setColor((c + r) % 2 == 0 ? 0xffd9eae0 : 0xffe2e7fe);
                canvas.drawRect(x,y,x+getWidth(),y+getHeight(),pen);
                pen.setColor(0xff17253b);
                canvas.drawText(r == 4 && c == 0 ? "Target" : "Row " + r + "   Column " + c,
                        x + dp(12), y + getHeight() / 2f, pen);
            }
        }
        boolean go(int r, int c) {
            if (r < 0 || r >= 5 || c < 0 || c >= 3 || getWidth() == 0 || getHeight() == 0) return false;
            scrollTo(c * getWidth(), r * getHeight());
            return cell().equals(r + "," + c);
        }
        String cell() {
            return getScrollY()/Math.max(1,getHeight()) + "," + getScrollX()/Math.max(1,getWidth());
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView label(LinearLayout panel, String text) {
        TextView result = new TextView(this);
        result.setTextSize(16);
        result.setText(text);
        result.setPadding(dp(10),dp(5),dp(10),dp(5));
        panel.addView(result, -1, -2);
        return result;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14),dp(32),dp(14),dp(18));
        title = label(panel,"Accessibility fixture 98");
        title.setFocusableInTouchMode(true);
        item = label(panel,"Sample item");
        item.setFocusableInTouchMode(true);
        editor = new EditText(this);
        editor.setShowSoftInputOnFocus(false);
        editor.setFocusable(false);
        editor.setText(VALUE);
        panel.addView(editor,-1,-2);
        range = new SeekBar(this);
        range.setMax(100);
        panel.addView(range,-1,-2);
        board = new Board();
        panel.addView(board,-1,dp(95));
        details = label(panel,"Details of the sample item");
        notice = label(panel,"Dismissible notice");
        menu = label(panel,"Item options    Copy    Move    Share");
        menu.setVisibility(View.GONE);
        item.setOnContextClickListener(new View.OnContextClickListener() {
            @Override public boolean onContextClick(View v) {
                menu.setVisibility(View.VISIBLE);
                return menu.getVisibility() == View.VISIBLE;
            }
        });
        status = label(panel,"Ready");
        setContentView(panel);
        host = (ViewGroup)getWindow().getDecorView();
        // Bare selector actions visit every node, including the decor. Expose
        // the composite at the root and no actionable siblings or descendants.
        for (int i=0; i<host.getChildCount(); i++)
            host.getChildAt(i).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        host.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo n) {
                super.onInitializeAccessibilityNodeInfo(v,n);
                // Services can opt into unimportant views. Keep the composite
                // atomic in that mode too, without changing service settings.
                for(int i=0;i<host.getChildCount();i++) n.removeChild(host.getChildAt(i));
                n.setText(editor.getText().toString());
                n.setContentDescription(description());
                n.setEditable(true);
                n.setTextSelection(editor.getSelectionStart(),editor.getSelectionEnd());
                n.setFocusable(true);
                n.setFocused(item.isFocused());
                n.setAccessibilityFocused(reading);
                n.setSelected(item.isSelected());
                n.setScrollable(true);
                n.setContextClickable(true);
                n.setDismissable(notice.getVisibility()==View.VISIBLE);
                n.setRangeInfo(RangeInfo.obtain(RangeInfo.RANGE_TYPE_INT,0,100,range.getProgress()));
                n.setCollectionInfo(CollectionInfo.obtain(5,3,false));
                n.addAction(AccessibilityAction.ACTION_SET_TEXT);
                if (!complete && actionId(op)>0)
                    n.addAction(new AccessibilityAction(actionId(op),op));
            }
            @Override public boolean performAccessibilityAction(View v,int action,Bundle args) {
                if (action == ACTION_SET_TEXT && args != null) {
                    String command = String.valueOf(args.getCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE));
                    return prepare(command);
                }
                if (complete || action != actionId(op)) return false;
                String old = value();
                boolean applied = change(args == null ? Bundle.EMPTY : args);
                complete = applied && !old.equals(value());
                publish();
                return complete;
            }
        });
    }

    private int actionId(String name) {
        switch (name) {
            case "focus": return ACTION_FOCUS;
            case "clearFocus": return ACTION_CLEAR_FOCUS;
            case "accessibilityFocus": return ACTION_ACCESSIBILITY_FOCUS;
            case "clearAccessibilityFocus": return ACTION_CLEAR_ACCESSIBILITY_FOCUS;
            case "select": return ACTION_SELECT;
            case "collapse": return ACTION_COLLAPSE;
            case "expand": return ACTION_EXPAND;
            case "dismiss": return ACTION_DISMISS;
            case "contextClick": return AccessibilityAction.ACTION_CONTEXT_CLICK.getId();
            case "show": return AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId();
            case "scrollTo": return AccessibilityAction.ACTION_SCROLL_TO_POSITION.getId();
            case "copy": return ACTION_COPY;
            case "cut": return ACTION_CUT;
            case "paste": return ACTION_PASTE;
            case "setSelection": case "selection": return ACTION_SET_SELECTION;
            case "setProgress": case "progress": return AccessibilityAction.ACTION_SET_PROGRESS.getId();
            default: return -1;
        }
    }

    private boolean prepare(String command) {
        String[] parts=command.split("/");
        if(parts.length!=3 || !"A98".equals(parts[0]) || actionId(parts[1])<0 ||
                !parts[2].matches("[a-z0-9]{6,40}") || !board.go(0,0)) return false;
        op=parts[1];
        nonce=parts[2];
        complete=false;
        editor.setText(VALUE);
        editor.setSelection(2,5);
        clip="paste".equals(op)?ClipData.newPlainText("private","XY"):null;
        range.setProgress(17);
        details.setVisibility("expand".equals(op)?View.GONE:View.VISIBLE);
        notice.setVisibility(View.VISIBLE);
        menu.setVisibility(View.GONE);
        item.setSelected(false);
        if ("clearFocus".equals(op)) item.requestFocus(); else title.requestFocus();
        setReading("clearAccessibilityFocus".equals(op));
        publish();
        return true;
    }

    private void setReading(boolean enabled) {
        if (reading==enabled) return;
        reading=enabled;
        item.setBackgroundColor(enabled?0xfff7dc83:0x00000000);
        host.sendAccessibilityEvent(enabled?AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED:
                AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);
    }

    private boolean change(Bundle b) {
        int start=editor.getSelectionStart(),end=editor.getSelectionEnd();
        switch(op) {
            case "focus": return item.requestFocus();
            case "clearFocus": return title.requestFocus() && !item.isFocused();
            case "accessibilityFocus": setReading(true); return reading;
            case "clearAccessibilityFocus": setReading(false); return !reading;
            case "select": item.setSelected(true); return item.isSelected();
            case "collapse": case "expand":
                details.setVisibility("collapse".equals(op)?View.GONE:View.VISIBLE);
                return details.getVisibility()==("collapse".equals(op)?View.GONE:View.VISIBLE);
            case "dismiss": notice.setVisibility(View.GONE); return notice.getVisibility()==View.GONE;
            case "contextClick": return item.performContextClick();
            case "show": return board.go(4,0);
            case "scrollTo": return board.go(b.getInt(ACTION_ARGUMENT_ROW_INT,-1),b.getInt(ACTION_ARGUMENT_COLUMN_INT,-1));
            case "copy": case "cut":
                if(start<0 || end<=start)return false;
                clip=ClipData.newPlainText("private",editor.getText().subSequence(start,end).toString());
                if("cut".equals(op))editor.getText().delete(start,end);
                return clip.getItemAt(0).getText().length()==end-start;
            case "paste":
                if(clip==null || start<0 || end<start)return false;
                editor.getText().replace(start,end,clip.getItemAt(0).getText());
                return editor.length()>0;
            case "setSelection": case "selection":
                int a=b.getInt(ACTION_ARGUMENT_SELECTION_START_INT,-1);
                int z=b.getInt(ACTION_ARGUMENT_SELECTION_END_INT,-1);
                if(a<0 || z<a || z>editor.length())return false;
                editor.setSelection(a,z);
                return editor.getSelectionStart()==a && editor.getSelectionEnd()==z;
            case "setProgress": case "progress":
                float p=b.getFloat(ACTION_ARGUMENT_PROGRESS_VALUE,Float.NaN);
                if(!(p>=0 && p<=range.getMax()))return false;
                range.setProgress(Math.round(p));
                return range.getProgress()==Math.round(p);
            default: return false;
        }
    }

    private String value() {
        switch(op) {
            case "focus": case "clearFocus": return String.valueOf(item.isFocused());
            case "accessibilityFocus": case "clearAccessibilityFocus": return String.valueOf(reading);
            case "select": return String.valueOf(item.isSelected());
            case "collapse": case "expand": return String.valueOf(details.getVisibility()==View.VISIBLE);
            case "contextClick": return String.valueOf(menu.getVisibility()==View.VISIBLE);
            case "dismiss": return String.valueOf(notice.getVisibility()==View.VISIBLE);
            case "scrollTo": case "show": return board.cell();
            case "copy": case "cut": case "paste":
                return editor.getText()+","+(clip==null?"-":clip.getItemAt(0).getText());
            case "setSelection": case "selection": return editor.getSelectionStart()+","+editor.getSelectionEnd();
            case "setProgress": case "progress": return String.valueOf(range.getProgress());
            default: return "idle";
        }
    }

    private String description() {
        return "A98/"+op+"/"+nonce+"/"+(complete?"done":"ready")+"/"+value();
    }
    private void publish() {
        status.setText(op+"   "+value());
        host.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        Log.i(TAG,description());
    }
}
