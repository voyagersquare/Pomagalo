package com.pomagalo.ep133;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Pomagalo — Native Android USB-C companion for Teenage Engineering EP-133 K.O. II.
 *
 * Tabs:
 *  1. SVIRAJ    — Bidirectional 12-pad KO II controller (Groups A–D, notes 36–83) &
 *                 multi-touch chromatic/scale/chord keyboard, dedicated PLAY & STOP,
 *                 continuous 24 PPQN MIDI Clock + Auto KO2 BPM sync, FX X/Y & Mod CCs,
 *                 and live incoming/outgoing MIDI monitor.
 *  2. SAMPLEOVI — Full 999-slot SysEx library: audition, waveform view, WAV export,
 *                 WAV trim + Mono 46.875 kHz upload, safe delete.
 *  3. PROJEKTI  — Project P01–P09 TAR/ZIP backup & restore with automatic reload.
 */
public final class MainActivity extends Activity implements EpMidiBridge.Listener {

    private EpMidiBridge bridge;
    private EpFileClient fileClient;
    private LibraryTabController library;

    private View statusDot;
    private TextView statusTxt;
    private TextView monitorInTxt;
    private TextView monitorOutTxt;

    private Button tabPlayBtn, tabSamplesBtn, tabProjectsBtn;
    private View playTabView, samplesTabView, projectsTabView;

    // Play tab state & controls
    private int midiChannel = 0;  // 0..15 -> Ch 1..16
    private int currentGroup = 0; // 0..3 -> A..D
    private int chordMode = 0;    // 0=Off, 1=Trijada, 2=7th
    private boolean showPads = true; // Start on KO II 12-pad layout

    private Button playBtn;
    private Button stopBtn;
    private TextView bpmTxt;
    private Button clockModeBtn;
    private Button chBtn;
    private Button modeSwitchBtn;
    private LinearLayout kbOptionsRow;
    private LinearLayout padGroupRow;
    private MidiKeyboardView keyboardView;
    private Ko2PadsView padsView;
    private final Button[] groupBtns = new Button[4];

    private SeekBar fxXBar, fxYBar, modBar;
    private TextView fxXLbl, fxYLbl, modLbl;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        bridge = new EpMidiBridge(this, this);
        fileClient = new EpFileClient(bridge);
        library = new LibraryTabController(this, bridge, fileClient);

        setContentView(buildRootUi());
        selectTab(0);
    }

    @Override
    protected void onStart() {
        super.onStart();
        bridge.start();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (keyboardView != null) {
            keyboardView.releaseAll();
            keyboardView.clearExternalNotes();
        }
        if (padsView != null) {
            padsView.releaseAll();
            padsView.clearExternalNotes();
        }
        bridge.stop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        library.shutdown();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        library.onActivityResult(requestCode, resultCode, data);
    }

    // ---- EpMidiBridge.Listener (always delivered on UI thread) ----

    @Override
    public void onConnectionChanged(boolean connected, String deviceName) {
        if (connected) {
            statusDot.setBackground(roundBg(Color.parseColor("#27C96F"), 0, 6));
            statusTxt.setText("Spojeno · " + deviceName);
            monitorInTxt.setText("IN ◀ Spremno (pritisni pad/PLAY/STOP na KO2)");
            monitorInTxt.setTextColor(Color.parseColor("#8A8D96"));
        } else {
            statusDot.setBackground(roundBg(Color.parseColor("#FF5500"), 0, 6));
            statusTxt.setText("Spoji EP-133 K.O. II USB-C kabelom");
            monitorInTxt.setText("IN ◀ Nije spojeno");
            monitorInTxt.setTextColor(Color.parseColor("#8A8D96"));
            if (padsView != null) padsView.clearExternalNotes();
            if (keyboardView != null) keyboardView.clearExternalNotes();
            updateTransportButtons(false);
        }
        updateClockDisplay(bridge.getEffectiveBpm(), bridge.isKo2ClockActive());
    }

    @Override
    public void onIncomingNote(int channel0to15, int note, int velocity, boolean pressed) {
        if (padsView != null) {
            padsView.setExternalNoteState(note, pressed);
            if (pressed && note >= 36 && note <= 83) {
                int grp = (note - 36) / 12;
                if (grp != currentGroup && !padsView.isTouching()) {
                    setActiveGroup(grp);
                }
            }
        }
        if (keyboardView != null) {
            keyboardView.setExternalNoteState(note, pressed);
        }
    }

    @Override
    public void onIncomingCc(int channel0to15, int cc, int value) {
        if (cc == 12 && fxXBar != null) {
            fxXBar.setProgress(value);
            fxXLbl.setText("FX X: " + value);
        } else if (cc == 13 && fxYBar != null) {
            fxYBar.setProgress(value);
            fxYLbl.setText("FX Y: " + value);
        } else if (cc == 1 && modBar != null) {
            modBar.setProgress(value);
            modLbl.setText("MOD: " + value);
        }
    }

    @Override
    public void onTransportChanged(boolean playing, String source) {
        updateTransportButtons(playing);
    }

    @Override
    public void onClockStateChanged(double liveBpm, boolean fromKo2) {
        updateClockDisplay(liveBpm, fromKo2);
    }

    @Override
    public void onMidiMonitor(String direction, String summary) {
        if ("IN".equals(direction)) {
            monitorInTxt.setText("IN ◀ " + summary);
            monitorInTxt.setTextColor(Color.parseColor("#27C96F"));
        } else if ("OUT".equals(direction)) {
            monitorOutTxt.setText("OUT ▶ " + summary);
            monitorOutTxt.setTextColor(Color.parseColor("#FF8844"));
        } else {
            monitorOutTxt.setText("ERR · " + summary);
            monitorOutTxt.setTextColor(Color.parseColor("#FF4444"));
        }
    }

    private void updateTransportButtons(boolean playing) {
        if (playBtn == null || stopBtn == null) return;
        if (playing) {
            playBtn.setBackground(roundBg(Color.parseColor("#27C96F"), Color.parseColor("#7FF2B3"), 8));
            playBtn.setTextColor(Color.parseColor("#0B1610"));
            stopBtn.setBackground(roundBg(Color.parseColor("#FF5500"), Color.parseColor("#FF8844"), 8));
            stopBtn.setTextColor(Color.WHITE);
        } else {
            playBtn.setBackground(roundBg(Color.parseColor("#23252C"), Color.parseColor("#383C47"), 8));
            playBtn.setTextColor(Color.parseColor("#ECEAE4"));
            stopBtn.setBackground(roundBg(Color.parseColor("#23252C"), Color.parseColor("#383C47"), 8));
            stopBtn.setTextColor(Color.parseColor("#ECEAE4"));
        }
    }

    private void updateClockDisplay(double liveBpm, boolean fromKo2) {
        if (bpmTxt == null || clockModeBtn == null) return;
        if (fromKo2 && liveBpm > 0) {
            bpmTxt.setText(String.format(Locale.US, "KO2 %.0f", liveBpm));
            bpmTxt.setTextColor(Color.parseColor("#27C96F"));
        } else {
            bpmTxt.setText(bridge.getClockBpm() + " BPM");
            bpmTxt.setTextColor(Color.parseColor("#ECEAE4"));
        }
        EpMidiBridge.ClockMode m = bridge.getClockMode();
        if (m == EpMidiBridge.ClockMode.AUTO) {
            clockModeBtn.setText(fromKo2 ? "CLK:KO2" : "CLK:Auto");
        } else if (m == EpMidiBridge.ClockMode.APP_MASTER) {
            clockModeBtn.setText("CLK:App");
        } else {
            clockModeBtn.setText("CLK:KO2");
        }
    }

    // ---- UI helpers ----

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private Button makeSmallBtn(String text, boolean accent) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor("#ECEAE4"));
        b.setBackground(roundBg(
                accent ? Color.parseColor("#FF5500") : Color.parseColor("#23252C"),
                Color.parseColor("#383C47"), 8));
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setSingleLine(true);
        return b;
    }

    private View buildRootUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#111214"));

        // ---- Top bar ----
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Color.parseColor("#181A1F"));
        top.setPadding(dp(10), dp(6), dp(10), dp(6));

        statusDot = new View(this);
        statusDot.setBackground(roundBg(Color.parseColor("#FF5500"), 0, 6));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dLp.setMarginEnd(dp(7));
        top.addView(statusDot, dLp);

        TextView brand = new TextView(this);
        brand.setText("POMAGALO");
        brand.setTextColor(Color.parseColor("#ECEAE4"));
        brand.setTextSize(13.5f);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.setMarginEnd(dp(8));
        top.addView(brand, bLp);

        statusTxt = new TextView(this);
        statusTxt.setText("Spoji EP-133 K.O. II USB-C kabelom");
        statusTxt.setTextColor(Color.parseColor("#8A8D96"));
        statusTxt.setTextSize(11f);
        statusTxt.setSingleLine(true);
        statusTxt.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(statusTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button helpBtn = makeSmallBtn("MIDI ?", false);
        helpBtn.setOnClickListener(v -> showMidiDiagnosticsDialog());
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        hLp.setMarginEnd(dp(5));
        top.addView(helpBtn, hLp);

        Button scanBtn = makeSmallBtn("Traži USB", false);
        scanBtn.setOnClickListener(v -> bridge.scanAndConnect());
        top.addView(scanBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)));

        root.addView(top);

        // ---- Live MIDI Monitor Strip (tappable for full diagnostics & EP-133 setup codes) ----
        LinearLayout monitorBar = new LinearLayout(this);
        monitorBar.setOrientation(LinearLayout.HORIZONTAL);
        monitorBar.setGravity(Gravity.CENTER_VERTICAL);
        monitorBar.setBackgroundColor(Color.parseColor("#0D0E11"));
        monitorBar.setPadding(dp(10), dp(3), dp(10), dp(3));
        monitorBar.setOnClickListener(v -> showMidiDiagnosticsDialog());

        monitorInTxt = new TextView(this);
        monitorInTxt.setText("IN ◀ Nije spojeno");
        monitorInTxt.setTextColor(Color.parseColor("#8A8D96"));
        monitorInTxt.setTypeface(Typeface.MONOSPACE);
        monitorInTxt.setTextSize(10f);
        monitorInTxt.setSingleLine(true);
        monitorInTxt.setEllipsize(TextUtils.TruncateAt.END);
        monitorBar.addView(monitorInTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f));

        monitorOutTxt = new TextView(this);
        monitorOutTxt.setText("OUT ▶ —");
        monitorOutTxt.setTextColor(Color.parseColor("#8A8D96"));
        monitorOutTxt.setTypeface(Typeface.MONOSPACE);
        monitorOutTxt.setTextSize(10f);
        monitorOutTxt.setSingleLine(true);
        monitorOutTxt.setEllipsize(TextUtils.TruncateAt.END);
        monitorOutTxt.setGravity(Gravity.END);
        monitorBar.addView(monitorOutTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f));

        root.addView(monitorBar);

        // ---- Navigation Tabs ----
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackgroundColor(Color.parseColor("#14161B"));
        tabs.setPadding(dp(8), dp(5), dp(8), dp(5));

        tabPlayBtn = makeSmallBtn("SVIRAJ", true);
        tabSamplesBtn = makeSmallBtn("SAMPLEOVI", false);
        tabProjectsBtn = makeSmallBtn("PROJEKTI", false);

        tabPlayBtn.setOnClickListener(v -> selectTab(0));
        tabSamplesBtn.setOnClickListener(v -> selectTab(1));
        tabProjectsBtn.setOnClickListener(v -> selectTab(2));

        tabs.addView(tabPlayBtn, weightLp(1f, 0, 4));
        tabs.addView(tabSamplesBtn, weightLp(1f, 4, 4));
        tabs.addView(tabProjectsBtn, weightLp(1f, 4, 0));
        root.addView(tabs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)));

        // ---- Content Container ----
        FrameLayout content = new FrameLayout(this);
        playTabView = buildPlayTab();
        samplesTabView = library.buildSamplesTab();
        projectsTabView = library.buildProjectsTab();

        content.addView(playTabView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        content.addView(samplesTabView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        content.addView(projectsTabView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        root.addView(content, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private void selectTab(int idx) {
        playTabView.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        samplesTabView.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        projectsTabView.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);

        styleTab(tabPlayBtn, idx == 0);
        styleTab(tabSamplesBtn, idx == 1);
        styleTab(tabProjectsBtn, idx == 2);

        if (idx != 0) {
            if (keyboardView != null) keyboardView.releaseAll();
            if (padsView != null) padsView.releaseAll();
        }
    }

    private void styleTab(Button b, boolean active) {
        b.setBackground(roundBg(
                active ? Color.parseColor("#FF5500") : Color.parseColor("#1E2027"),
                active ? Color.parseColor("#FF7733") : Color.parseColor("#2E313B"), 8));
    }

    // ---- TAB 1: SVIRAJ ----
    private View buildPlayTab() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(8), dp(4), dp(8), dp(8));

        // Row 1: Dedicated PLAY + Dedicated STOP + BPM (− / value / +) + Clock Mode
        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER_VERTICAL);

        playBtn = makeSmallBtn("▶ PLAY", false);
        playBtn.setOnClickListener(v -> bridge.sendPlay());
        transport.addView(playBtn, wrapLp(0, 4));

        stopBtn = makeSmallBtn("■ STOP", false);
        stopBtn.setOnClickListener(v -> {
            boolean wasAlreadyStopped = !bridge.isPlaying();
            bridge.sendStop(midiChannel, wasAlreadyStopped);
        });
        transport.addView(stopBtn, wrapLp(0, 6));

        Button bpmMinus = makeSmallBtn("−", false);
        bpmMinus.setOnClickListener(v -> changeBpm(-1));
        bpmMinus.setOnLongClickListener(v -> { changeBpm(-5); return true; });
        transport.addView(bpmMinus, wrapLp(0, 2));

        bpmTxt = new TextView(this);
        bpmTxt.setText("120 BPM");
        bpmTxt.setTextColor(Color.parseColor("#ECEAE4"));
        bpmTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        bpmTxt.setTextSize(11.5f);
        bpmTxt.setGravity(Gravity.CENTER);
        bpmTxt.setBackground(roundBg(Color.parseColor("#181A1F"), Color.parseColor("#2B2E38"), 6));
        bpmTxt.setOnClickListener(v -> promptBpmDialog());
        transport.addView(bpmTxt, new LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.MATCH_PARENT));

        Button bpmPlus = makeSmallBtn("+", false);
        bpmPlus.setOnClickListener(v -> changeBpm(+1));
        bpmPlus.setOnLongClickListener(v -> { changeBpm(+5); return true; });
        transport.addView(bpmPlus, wrapLp(2, 6));

        clockModeBtn = makeSmallBtn("CLK:Auto", false);
        clockModeBtn.setOnClickListener(v -> cycleClockMode());
        transport.addView(clockModeBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        root.addView(transport, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(34)));

        // Row 2: FX X (CC12) / FX Y (CC13) / MOD (CC1) sliders
        LinearLayout ccRow = new LinearLayout(this);
        ccRow.setOrientation(LinearLayout.HORIZONTAL);
        ccRow.setGravity(Gravity.CENTER_VERTICAL);
        ccRow.setPadding(0, dp(4), 0, dp(4));
        ccRow.addView(makeCcSlider("FX X", 12, 0), weightLp(1f, 0, 3));
        ccRow.addView(makeCcSlider("FX Y", 13, 1), weightLp(1f, 3, 3));
        ccRow.addView(makeCcSlider("MOD", 1, 2), weightLp(1f, 3, 0));
        root.addView(ccRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)));

        // Row 3: Channel + Padovi/Klavijatura switch + Group/Keyboard options
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);

        chBtn = makeSmallBtn("Ch 1", false);
        chBtn.setOnClickListener(v -> showChannelPicker());
        modeRow.addView(chBtn, wrapLp(0, 4));

        modeSwitchBtn = makeSmallBtn("Klavijatura", true);
        modeSwitchBtn.setOnClickListener(v -> {
            showPads = !showPads;
            updatePlayModeUi();
        });
        modeRow.addView(modeSwitchBtn, wrapLp(0, 6));

        // 3A: Pad group buttons (A, B, C, D) — triggers EP-133 MIDI notes 36–83 directly
        padGroupRow = new LinearLayout(this);
        padGroupRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] gLabels = { "A (36–47)", "B (48–59)", "C (60–71)", "D (72–83)" };
        for (int g = 0; g < 4; g++) {
            final int gi = g;
            Button gb = makeSmallBtn(gLabels[g], g == 0);
            gb.setOnClickListener(v -> setActiveGroup(gi));
            groupBtns[g] = gb;
            padGroupRow.addView(gb, weightLp(1f, g == 0 ? 0 : 2, g == 3 ? 0 : 2));
        }
        modeRow.addView(padGroupRow, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        // 3B: Keyboard options (Octave, Scale, Root, Chords)
        kbOptionsRow = new LinearLayout(this);
        kbOptionsRow.setOrientation(LinearLayout.HORIZONTAL);
        kbOptionsRow.setGravity(Gravity.CENTER_VERTICAL);

        Button octMinus = makeSmallBtn("Okt−", false);
        Button octPlus = makeSmallBtn("Okt+", false);
        Button scaleBtn = makeSmallBtn("Krom.", false);
        Button rootBtn = makeSmallBtn("C", false);
        Button chordBtn = makeSmallBtn("Akord", false);

        octMinus.setOnClickListener(v -> keyboardView.setOctave(keyboardView.getOctave() - 1));
        octPlus.setOnClickListener(v -> keyboardView.setOctave(keyboardView.getOctave() + 1));
        scaleBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Odaberi ljestvicu")
                .setItems(MidiKeyboardView.SCALE_NAMES, (d, which) -> {
                    keyboardView.setScaleIndex(which);
                    scaleBtn.setText(which == 0 ? "Krom." : MidiKeyboardView.SCALE_NAMES[which]);
                }).show());
        rootBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Osnovni ton")
                .setItems(MidiKeyboardView.NOTE_NAMES, (d, which) -> {
                    keyboardView.setRootPc(which);
                    rootBtn.setText(MidiKeyboardView.NOTE_NAMES[which]);
                }).show());
        chordBtn.setOnClickListener(v -> {
            chordMode = (chordMode + 1) % 3;
            keyboardView.setChordMode(chordMode);
            String[] names = { "Akord", "Trij.", "7th" };
            chordBtn.setText(names[chordMode]);
            chordBtn.setBackground(roundBg(
                    chordMode == 0 ? Color.parseColor("#23252C") : Color.parseColor("#FF5500"),
                    Color.parseColor("#383C47"), 8));
        });

        kbOptionsRow.addView(octMinus, wrapLp(0, 3));
        kbOptionsRow.addView(octPlus, wrapLp(0, 3));
        kbOptionsRow.addView(scaleBtn, weightLp(1f, 0, 3));
        kbOptionsRow.addView(rootBtn, wrapLp(0, 3));
        kbOptionsRow.addView(chordBtn, wrapLp(0, 0));
        modeRow.addView(kbOptionsRow, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        root.addView(modeRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(34)));

        // Playable surface (12 Pads or Multi-touch Keyboard)
        FrameLayout surface = new FrameLayout(this);
        keyboardView = new MidiKeyboardView(this);
        keyboardView.setNoteListener(new MidiKeyboardView.NoteListener() {
            @Override public void onNoteOn(int note, int velocity) { bridge.sendNoteOn(midiChannel, note, velocity); }
            @Override public void onNoteOff(int note) { bridge.sendNoteOff(midiChannel, note); }
        });

        padsView = new Ko2PadsView(this);
        padsView.setPadListener(new Ko2PadsView.PadListener() {
            @Override public void onPadDown(int note, int vel) { bridge.sendNoteOn(midiChannel, note, vel); }
            @Override public void onPadUp(int note) { bridge.sendNoteOff(midiChannel, note); }
        });

        surface.addView(keyboardView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        surface.addView(padsView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams surfLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        surfLp.topMargin = dp(5);
        root.addView(surface, surfLp);

        updatePlayModeUi();
        return root;
    }

    private void setActiveGroup(int groupIndex) {
        currentGroup = Math.max(0, Math.min(3, groupIndex));
        if (padsView != null) padsView.setGroupIndex(currentGroup);
        for (int k = 0; k < 4; k++) {
            if (groupBtns[k] != null) styleTab(groupBtns[k], k == currentGroup);
        }
    }

    private void updatePlayModeUi() {
        keyboardView.releaseAll();
        padsView.releaseAll();
        keyboardView.setVisibility(showPads ? View.GONE : View.VISIBLE);
        kbOptionsRow.setVisibility(showPads ? View.GONE : View.VISIBLE);
        padsView.setVisibility(showPads ? View.VISIBLE : View.GONE);
        padGroupRow.setVisibility(showPads ? View.VISIBLE : View.GONE);
        modeSwitchBtn.setText(showPads ? "Klav." : "Padovi");
    }

    private View makeCcSlider(String label, int ccNum, int slotIdx) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(Color.parseColor("#181A1F"), Color.parseColor("#2B2E38"), 8));
        box.setPadding(dp(7), dp(2), dp(7), dp(2));

        TextView tv = new TextView(this);
        tv.setText(label + ": 0");
        tv.setTextColor(Color.parseColor("#8A8D96"));
        tv.setTextSize(10f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(tv);

        SeekBar sb = new SeekBar(this);
        sb.setMax(127);
        sb.setProgress(0);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tv.setText(label + ": " + progress);
                if (fromUser) bridge.sendCc(midiChannel, ccNum, progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(sb, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(20)));

        if (slotIdx == 0) { fxXBar = sb; fxXLbl = tv; }
        else if (slotIdx == 1) { fxYBar = sb; fxYLbl = tv; }
        else { modBar = sb; modLbl = tv; }
        return box;
    }

    private void changeBpm(int delta) {
        if (bridge.getClockMode() == EpMidiBridge.ClockMode.KO2_SLAVE) {
            bridge.setClockMode(EpMidiBridge.ClockMode.APP_MASTER);
        }
        int next = Math.max(40, Math.min(240, bridge.getClockBpm() + delta));
        bridge.setClockBpm(next);
        updateClockDisplay(next, false);
    }

    private void promptBpmDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(bridge.getClockBpm()));
        new AlertDialog.Builder(this)
                .setTitle("Postavi BPM (40–240)")
                .setMessage("Napomena: da EP-133 prati BPM iz aplikacije, na EP-133 unesi:\nSHIFT + ERASE → 101 → ENTER")
                .setView(input)
                .setPositiveButton("Postavi", (d, w) -> {
                    try {
                        int v = Integer.parseInt(input.getText().toString().trim());
                        if (bridge.getClockMode() == EpMidiBridge.ClockMode.KO2_SLAVE) {
                            bridge.setClockMode(EpMidiBridge.ClockMode.APP_MASTER);
                        }
                        bridge.setClockBpm(v);
                        updateClockDisplay(bridge.getClockBpm(), false);
                    } catch (Exception ignored) {}
                })
                .setNegativeButton("Odustani", null)
                .show();
    }

    private void cycleClockMode() {
        EpMidiBridge.ClockMode cur = bridge.getClockMode();
        EpMidiBridge.ClockMode next;
        String hint;
        if (cur == EpMidiBridge.ClockMode.AUTO) {
            next = EpMidiBridge.ClockMode.APP_MASTER;
            hint = "CLK: App šalje BPM (postavi EP-133 na kod 101)";
        } else if (cur == EpMidiBridge.ClockMode.APP_MASTER) {
            next = EpMidiBridge.ClockMode.KO2_SLAVE;
            hint = "CLK: Prati EP-133 BPM (postavi EP-133 na kod 102)";
        } else {
            next = EpMidiBridge.ClockMode.AUTO;
            hint = "CLK: Automatski (102 ako KO2 šalje, inače App za 101)";
        }
        bridge.setClockMode(next);
        Toast.makeText(this, hint, Toast.LENGTH_SHORT).show();
    }

    private void showChannelPicker() {
        String[] chs = new String[16];
        for (int i = 0; i < 16; i++) chs[i] = "MIDI Kanal " + (i + 1);
        new AlertDialog.Builder(this)
                .setTitle("MIDI Kanal")
                .setItems(chs, (d, which) -> {
                    midiChannel = which;
                    chBtn.setText("Ch " + (which + 1));
                }).show();
    }

    private void showMidiDiagnosticsDialog() {
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(Color.parseColor("#ECEAE4"));

        String guide =
                "OBAVEZNE EP-133 MIDI POSTAVKE (SHIFT + ERASE → kod → ENTER):\n" +
                " • 110 → Svi padovi (A:36–47, B:48–59, C:60–71, D:72–83) + FX X/Y rade!\n" +
                " • 101 → EP-133 prima BPM i PLAY/STOP iz aplikacije (CLK:App)\n" +
                " • 102 → EP-133 šalje svoj BPM i PLAY/STOP u aplikaciju (CLK:KO2)\n" +
                " • Tipka KEYS na EP-133 → kromatska klavijatura i akordi\n\n" +
                "VAŽNO ZA GRUPE A–D:\n" +
                " EP-133 nema MIDI naredbu za prebacivanje LED tipke A/B/C/D na samom\n" +
                " uređaju — ali gumbi A/B/C/D u Pomagalu sviraju padove tih grupa\n" +
                " izravno (note 36–83), a kad stisneš pad na EP-133, Pomagalo\n" +
                " automatski prebaci grupu i osvijetli taj pad zeleno!\n\n" +
                "--- DIJAGNOSTIKA ---\n" +
                bridge.getDiagnosticsText();
        tv.setText(guide);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("MIDI Postavke & Dijagnostika")
                .setView(sv)
                .setNeutralButton("Test SysEx (Identitet)", (d, w) -> runIdentityProbe())
                .setPositiveButton("Zatvori", null)
                .show();
    }

    private void runIdentityProbe() {
        if (!bridge.isConnected()) {
            Toast.makeText(this, "EP-133 nije spojen putem USB-C.", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Provjeravam EP-133 preko SysEx-a...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String result;
            try {
                result = bridge.queryDeviceIdentity(2500);
            } catch (Exception e) {
                result = "Greška: " + e.getMessage();
            }
            String finalRes = result;
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("SysEx Identitet EP-133")
                    .setMessage(finalRes)
                    .setPositiveButton("OK", null)
                    .show());
        }).start();
    }

    private LinearLayout.LayoutParams wrapLp(int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
        lp.leftMargin = dp(l);
        lp.rightMargin = dp(r);
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w, int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w);
        lp.leftMargin = dp(l);
        lp.rightMargin = dp(r);
        return lp;
    }
}
