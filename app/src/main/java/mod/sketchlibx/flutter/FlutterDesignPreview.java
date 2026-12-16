package mod.sketchlibx.flutter;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.util.*;

/** Native approximation of a saved Flutter layout. Never executes imported Dart. */
public final class FlutterDesignPreview {
    private FlutterDesignPreview() {}

    private static int dp(Context context, int n) {
        return Math.round(n * context.getResources().getDisplayMetrics().density);
    }

    private static LinearLayout group(Context context, boolean row) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        layout.setGravity(row ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        return layout;
    }

    private static void append(Context c, LinearLayout parent, View view, int spacing) {
        boolean row = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                row ? 0 : LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, row ? 1f : 0f);
        if (parent.getChildCount() > 0) {
            if (row) params.setMarginStart(dp(c, spacing));
            else params.topMargin = dp(c, spacing);
        }
        parent.addView(view, params);
    }

    private static TextView text(Context c, String label, FlutterWorkspace.ScreenElement e) {
        TextView view = new TextView(c);
        view.setText(label);
        view.setGravity(Gravity.START);
        if (e.fontSize > 0) view.setTextSize(e.fontSize);
        if (!e.color.isEmpty()) view.setTextColor(Color.parseColor(e.color));
        return view;
    }

    private static String icon(String name) {
        switch (name) {
            case "home": return "⌂";
            case "person": return "●";
            case "settings": return "⚙";
            case "search": return "⌕";
            case "add": return "+";
            case "check": return "✓";
            case "favorite": return "♥";
            case "shopping_cart": return "🛒";
            case "phone": return "☎";
            case "email": return "✉";
            case "info": return "ⓘ";
            case "star": return "★";
            case "menu": return "☰";
            case "close": return "×";
            default: return "◇";
        }
    }

    public static View create(Context context, FlutterWorkspace.ScreenDesign design) throws IOException {
        FlutterWorkspace.designSource(design); // validate groups, styling and actions
        LinearLayout outer = group(context, false);
        TextView notice = new TextView(context);
        notice.setText("Native layout preview — approximate appearance, no Dart execution");
        notice.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        outer.addView(notice);
        TextView toolbar = new TextView(context);
        toolbar.setText(design.title);
        toolbar.setTextSize(20);
        toolbar.setTypeface(null, Typeface.BOLD);
        toolbar.setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14));
        toolbar.setBackgroundColor(0xff37474f);
        toolbar.setTextColor(Color.WHITE);
        outer.addView(toolbar);
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        LinearLayout body = group(context, false);
        int padding = dp(context, design.padding);
        body.setPadding(padding, padding, padding, padding);
        if (!design.background.isEmpty()) body.setBackgroundColor(Color.parseColor(design.background));
        scroll.addView(body);
        outer.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        outer.setMinimumHeight(dp(context, 360));
        Deque<LinearLayout> stack = new ArrayDeque<>();
        stack.push(body);
        List<EditText> inputs = new ArrayList<>();
        List<CompoundButton> toggles = new ArrayList<>();
        for (FlutterWorkspace.ScreenElement e : design.elements) {
            LinearLayout parent = stack.peek();
            switch (e.kind) {
                case ROW_START: case COLUMN_START:
                    LinearLayout child = group(context, e.kind == FlutterWorkspace.WidgetKind.ROW_START);
                    append(context, parent, child, design.spacing);
                    stack.push(child);
                    continue;
                case GROUP_END:
                    stack.pop();
                    continue;
                default: break;
            }
            View view;
            switch (e.kind) {
                case TEXT: view = text(context, e.label, e); break;
                case ICON:
                    TextView glyph = text(context, icon(e.label), e);
                    if (e.fontSize == 0) glyph.setTextSize(24);
                    glyph.setContentDescription(e.label);
                    view = glyph;
                    break;
                case CARD:
                    TextView card = text(context, e.label, e);
                    int inset = dp(context, 16);
                    card.setPadding(inset, inset, inset, inset);
                    GradientDrawable shape = new GradientDrawable();
                    shape.setColor(0x187f7f7f);
                    shape.setCornerRadius(dp(context, 12));
                    card.setBackground(shape);
                    view = card;
                    break;
                case INPUT:
                    EditText input = new EditText(context);
                    input.setHint(e.label);
                    if (!e.color.isEmpty()) input.setTextColor(Color.parseColor(e.color));
                    if (e.fontSize > 0) input.setTextSize(e.fontSize);
                    inputs.add(input);
                    view = input;
                    break;
                case SWITCH: case CHECKBOX:
                    CompoundButton toggle = e.kind == FlutterWorkspace.WidgetKind.SWITCH
                            ? new Switch(context) : new CheckBox(context);
                    toggle.setText(e.label);
                    toggle.setEnabled(design.interactive);
                    if (!e.color.isEmpty()) toggle.setTextColor(Color.parseColor(e.color));
                    if (e.fontSize > 0) toggle.setTextSize(e.fontSize);
                    toggles.add(toggle);
                    view = toggle;
                    break;
                case BUTTON:
                    Button button = new Button(context);
                    button.setText(e.label);
                    button.setAllCaps(false);
                    if (!e.color.isEmpty()) button.setTextColor(Color.parseColor(e.color));
                    if (e.fontSize > 0) button.setTextSize(e.fontSize);
                    button.setEnabled(design.interactive && e.action != FlutterWorkspace.ButtonAction.CALLBACK);
                    button.setOnClickListener(v -> {
                        switch (e.action) {
                            case MESSAGE:
                                Toast.makeText(context, e.actionArgument, Toast.LENGTH_SHORT).show();
                                break;
                            case RESET:
                                for (EditText field : inputs) field.setText("");
                                for (CompoundButton t : toggles) t.setChecked(false);
                                break;
                            case NAVIGATE:
                                Toast.makeText(context, "Preview route: " + e.actionArgument, Toast.LENGTH_SHORT).show();
                                break;
                            default: break;
                        }
                    });
                    view = button;
                    break;
                case DIVIDER:
                    View line = new View(context);
                    line.setMinimumHeight(dp(context, 1));
                    line.setBackgroundColor(e.color.isEmpty() ? 0xff999999 : Color.parseColor(e.color));
                    view = line;
                    break;
                case SPACER:
                    Space space = new Space(context);
                    space.setMinimumHeight(dp(context, 24));
                    view = space;
                    break;
                default: continue;
            }
            if (e.alignment != FlutterWorkspace.ElementAlignment.STRETCH) {
                android.widget.FrameLayout holder = new android.widget.FrameLayout(context);
                int gravity = e.alignment == FlutterWorkspace.ElementAlignment.CENTER ? Gravity.CENTER
                        : e.alignment == FlutterWorkspace.ElementAlignment.END ? Gravity.END : Gravity.START;
                holder.addView(view, new android.widget.FrameLayout.LayoutParams(-2, -2, gravity));
                view = holder;
            }
            append(context, parent, view, design.spacing);
        }
        return outer;
    }
}
