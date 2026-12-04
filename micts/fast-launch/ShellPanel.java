package dev.padhelper.fastcts;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContextWrapper;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.concurrent.atomic.AtomicBoolean;
import rikka.shizuku.Shizuku;

/** Inline commands tab. The host retains the session; this panel owns only its views and foreground listeners. */
final class ShellPanel extends ContextWrapper {
    private static final int AUTHORIZE = 7310;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ShellSession session;
    final LinearLayout view;
    private ShellHistory history;
    private LinearLayout historyRows, resultCard;
    private EditText input;
    private ImageButton clearInput;
    private TextView connection, execution, output;
    private Button run, connect, stop, copy;
    private int cardColor, fieldColor, primary, secondary, accent;
    private boolean listening, started;
    private final Runnable redraw = () -> { pending.set(false); if (started) render(); };
    private final Shizuku.OnBinderReceivedListener binderUp = this::schedule;
    private final Shizuku.OnBinderDeadListener binderDown;
    private final Shizuku.OnRequestPermissionResultListener permission = (request, result) -> schedule();

    ShellPanel(Activity host, ShellSession session) {
        super(host);
        this.session = session;
        binderDown = () -> { session.stop(); schedule(); };
        history = new ShellHistory(this);
        boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        cardColor = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        fieldColor = night ? 0xFF2C2C2E : 0xFFF1F2F4;
        primary = night ? 0xFFF2F2F2 : 0xFF1C1C1E;
        secondary = night ? 0xFFAAAAAF : 0xFF73767D;
        accent = night ? 0xFF9ABAF5 : 0xFF2563EB;

        LinearLayout body = view = column(); body.setPadding(0,dp(12),0,0);
        body.setFocusableInTouchMode(true);

        LinearLayout link = new LinearLayout(this); link.setGravity(Gravity.CENTER_VERTICAL);
        connection = label("",14,secondary); link.addView(connection,new LinearLayout.LayoutParams(0,-2,1f));
        connect = button("Shizuku 연결",this::connect); link.addView(connect); body.addView(link);
        LinearLayout editor = card(body);
        FrameLayout inputField = new FrameLayout(this); inputField.setBackground(round(fieldColor,16));
        input = new EditText(this); input.setTextSize(15); input.setTypeface(Typeface.MONOSPACE);
        input.setTextColor(primary); input.setHintTextColor(secondary); input.setHint("명령어 또는 여러 줄 스크립트를 입력하세요");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setGravity(Gravity.TOP | Gravity.START); input.setMinLines(5); input.setMaxLines(12);
        input.setPadding(dp(16),dp(16),dp(60),dp(16)); input.setBackgroundColor(0x00000000);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setSaveEnabled(false); // The retained session/bounded draft bundle owns the input, not duplicate view state.
        input.setText(session.draft()); inputField.addView(input,new FrameLayout.LayoutParams(-1,-2));
        clearInput = icon(drawable("ic_shell_close"),"입력 내용 모두 지우기",false,() -> input.setText(""));
        clearInput.setVisibility(View.GONE);
        FrameLayout.LayoutParams clearLayout = new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP | Gravity.END);
        clearLayout.topMargin=dp(4); clearLayout.setMarginEnd(dp(4)); inputField.addView(clearInput,clearLayout);
        editor.addView(inputField,new LinearLayout.LayoutParams(-1,-2));
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) { session.draft(s.toString()); render(); }
            public void afterTextChanged(Editable value) {}
        });
        run = button("실행",this::execute); run.setTextColor(0xFFFFFFFF); run.setBackground(round(0xFF2563EB,24));
        LinearLayout.LayoutParams runLayout = new LinearLayout.LayoutParams(-1,dp(48)); runLayout.topMargin=dp(12);
        editor.addView(run,runLayout);

        resultCard = card(body);
        LinearLayout resultTop = new LinearLayout(this); resultTop.setGravity(Gravity.CENTER_VERTICAL);
        execution = label("",14,secondary); resultTop.addView(execution,new LinearLayout.LayoutParams(0,-2,1f));
        stop = button("중지",() -> session.stop()); resultTop.addView(stop);
        copy = button("복사",this::copy); resultTop.addView(copy); resultCard.addView(resultTop);
        ScrollView resultScroll = new ScrollView(this);
        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        output = label("",14,primary); output.setTypeface(Typeface.MONOSPACE); output.setTextIsSelectable(true);
        output.setPadding(dp(12),dp(12),dp(12),dp(12)); output.setSaveEnabled(false);
        horizontal.addView(output); resultScroll.addView(horizontal);
        resultScroll.setBackground(round(fieldColor,12)); resultCard.addView(resultScroll,new LinearLayout.LayoutParams(-1,dp(220)));
        LinearLayout historyHeader = new LinearLayout(this); historyHeader.setGravity(Gravity.CENTER_VERTICAL);
        historyHeader.addView(label("명령 기록",14,secondary),new LinearLayout.LayoutParams(0,-2,1f));
        historyHeader.addView(button("전체 삭제",this::clearHistory)); body.addView(historyHeader);
        historyRows = column(); body.addView(historyRows);
        renderHistory(); render();
    }

    private void execute() {
        if (!ShizukuSetup.granted()) { connect(); return; }
        String command = input.getText().toString();
        if (command.length() > ShellSession.MAX_COMMAND || command.indexOf('\0') >= 0) {
            toast("명령어는 32,768자 이내로 입력해주세요. NUL 문자는 사용할 수 없습니다."); return;
        }
        if (session.start(command)) {
            if (!history.add(command)) toast("고정된 기록이 가득 차 이 명령은 기록에 저장하지 않았습니다.");
            renderHistory(); render();
        }
    }

    private void render() {
        if (run == null) return;
        boolean granted = ShizukuSetup.granted();
        connection.setText(granted ? "Shizuku 연결됨 · shell 권한" : "Shizuku 연결과 권한이 필요합니다");
        connection.setTextColor(granted ? 0xFF76A53A : secondary);
        connect.setVisibility(granted ? View.GONE : View.VISIBLE);
        ShellSession.State state = session.state();
        String command = input.getText().toString();
        clearInput.setVisibility(command.isEmpty()?View.GONE:View.VISIBLE);
        run.setEnabled(granted && !state.running() && !command.trim().isEmpty()); run.setAlpha(run.isEnabled()?1f:0.4f);
        run.setText(state.running()?"실행 중…":"실행");
        input.setEnabled(!state.running());
        resultCard.setVisibility(state.status().isEmpty()?View.GONE:View.VISIBLE);
        execution.setText(state.status() + (state.truncated()?"\n출력이 길어 앞부분만 표시합니다.":""));
        stop.setVisibility(state.running()?View.VISIBLE:View.GONE); stop.setEnabled(!state.stopping());
        copy.setEnabled(!state.output().isEmpty());
        // Leave selection/scroll alone when a connection callback arrives with unchanged output.
        String text = state.output().isEmpty() ? (state.running()?"출력 대기 중…":"출력 없음") : state.output();
        if (!output.getText().toString().equals(text)) output.setText(text);
    }

    private void connect() {
        try {
            if (ShizukuSetup.running()) Shizuku.requestPermission(AUTHORIZE);
            else {
                Intent manager = getPackageManager().getLaunchIntentForPackage(ShizukuSetup.PACKAGE);
                if (manager != null) startActivity(manager);
                else toast("Shizuku를 설치하고 실행한 뒤 연결해주세요.");
            }
        } catch (RuntimeException | LinkageError unavailable) { toast("Shizuku를 실행한 뒤 다시 연결해주세요."); }
    }

    private void renderHistory() {
        historyRows.removeAllViews();
        if (history.ordered().isEmpty()) { historyRows.addView(label("아직 실행한 명령이 없습니다.",14,secondary)); return; }
        for (ShellHistory.Entry entry : history.ordered()) {
            LinearLayout row = card(historyRows);
            if (!entry.name.isEmpty()) {
                TextView name = label(entry.name,16,primary); name.setTypeface(null,Typeface.BOLD);
                name.setPadding(0,0,0,dp(8)); row.addView(name);
            }
            TextView command = label(entry.command,14,primary); command.setTypeface(Typeface.MONOSPACE);
            command.setMaxLines(6); command.setEllipsize(android.text.TextUtils.TruncateAt.END);
            command.setOnClickListener(v -> edit(entry)); row.addView(command,new LinearLayout.LayoutParams(-1,-2));
            LinearLayout actions = new LinearLayout(this); actions.setGravity(Gravity.END);
            actions.addView(icon(drawable("ic_shell_delete"),"기록 삭제",false,() -> { history.remove(entry); renderHistory(); }));
            actions.addView(icon(drawable("ic_shell_rename"),"명령 이름 지정",false,() -> rename(entry)));
            int pin = drawable("ic_shell_pin");
            actions.addView(icon(pin,entry.pinned?"고정 해제":"기록 고정",entry.pinned,() -> { history.pin(entry); renderHistory(); }));
            actions.addView(icon(drawable("ic_shell_copy"),"명령어 복사",false,() -> copyText("Shell 명령어",entry.command)));
            actions.addView(icon(drawable("ic_shell_paste"),"명령어를 입력창에 붙여넣기",false,() -> edit(entry)));
            row.addView(actions);
        }
    }

    private void edit(ShellHistory.Entry entry) {
        if (session.state().running()) { toast("실행을 마치거나 중지한 뒤 편집해주세요."); return; }
        input.setText(entry.command); input.setSelection(input.length()); input.requestFocus();
        input.requestRectangleOnScreen(new android.graphics.Rect(0,0,input.getWidth(),input.getHeight()),false);
    }
    private void rename(ShellHistory.Entry entry) {
        EditText name = new EditText(this); name.setSingleLine(true); name.setText(entry.name);
        name.setHint("이름을 비우면 명령어만 표시합니다");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(ShellHistory.MAX_NAME)});
        name.setSelectAllOnFocus(true);
        LinearLayout content = column(); content.setPadding(dp(24),dp(8),dp(24),0);
        content.addView(name,new LinearLayout.LayoutParams(-1,-2));
        new AlertDialog.Builder(this).setTitle("명령 이름 지정").setView(content)
            .setPositiveButton("저장",(d,w) -> { history.rename(entry,name.getText().toString()); renderHistory(); })
            .setNegativeButton("취소",null).show();
    }
    private void clearHistory() {
        if (history.ordered().isEmpty()) return;
        new AlertDialog.Builder(this).setTitle("명령 기록 전체 삭제")
            .setMessage("고정된 명령을 포함한 모든 기록을 삭제합니다.")
            .setPositiveButton("삭제",(d,w) -> { history.clear(); renderHistory(); }).setNegativeButton("취소",null).show();
    }
    private void copy() {
        copyText("Shell 실행 결과",session.state().output());
    }
    private void copyText(String label,String text) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label,text));
        if (android.os.Build.VERSION.SDK_INT < 33) toast("복사했습니다.");
    }

    private void schedule() { if (pending.compareAndSet(false,true)) main.postDelayed(redraw,100); }
    void start() {
        if (started) return;
        started = true; session.listen(this::schedule);
        try {
            Shizuku.addBinderReceivedListener(binderUp,main); Shizuku.addBinderDeadListener(binderDown,main);
            Shizuku.addRequestPermissionResultListener(permission,main); listening = true;
        } catch (RuntimeException | LinkageError unavailable) { }
        render();
    }
    void stop() {
        started = false;
        if (session != null) session.listen(null);
        if (listening) try {
            Shizuku.removeBinderReceivedListener(binderUp); Shizuku.removeBinderDeadListener(binderDown);
            Shizuku.removeRequestPermissionResultListener(permission);
        } catch (RuntimeException | LinkageError unavailable) { }
        listening = false; main.removeCallbacks(redraw); pending.set(false);
    }
    void leave() {
        if (!input.hasFocus()) return;
        input.clearFocus();
        getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
    }

    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout v=new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private GradientDrawable round(int color,int radius) { GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private TextView label(String text,int size,int color) {
        TextView v=new TextView(this); v.setText(text); v.setTextSize(size); v.setTextColor(color); return v;
    }
    private LinearLayout card(LinearLayout parent) {
        LinearLayout card=column(); card.setPadding(dp(16),dp(16),dp(16),dp(16)); card.setBackground(round(cardColor,20));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(12); p.bottomMargin=dp(12); parent.addView(card,p); return card;
    }
    private Button button(String label,Runnable action) {
        Button button=new Button(this); button.setText(label); button.setAllCaps(false); button.setTextColor(accent);
        button.setMinHeight(dp(48)); button.setOnClickListener(v -> action.run()); return button;
    }
    private ImageButton icon(int resource,String description,boolean selected,Runnable action) {
        ImageButton button=new ImageButton(this); button.setImageResource(resource); button.setContentDescription(description);
        button.setImageTintList(android.content.res.ColorStateList.valueOf(selected?accent:secondary));
        button.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x332563EB),
            round(selected?fieldColor:0x00000000,24),round(0xFFFFFFFF,24)));
        button.setPadding(dp(12),dp(12),dp(12),dp(12));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48))); button.setOnClickListener(v -> action.run()); return button;
    }
    private int drawable(String name) { return getResources().getIdentifier(name,"drawable",getPackageName()); }
    private void toast(String text) { Toast.makeText(this,text,Toast.LENGTH_LONG).show(); }
}
