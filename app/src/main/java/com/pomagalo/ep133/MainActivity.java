package com.pomagalo.ep133;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Pomagalo — Native Android USB-C companion for Teenage Engineering EP-133 K.O. II.
 *
 * Tabs:
 *  1. SVIRAJ    — Multi-touch chromatic/scale/chord keyboard, 12 velocity pads (A–D),
 *                 Play/Stop + 24 PPQN MIDI Clock (BPM), FX X (CC12) / FX Y (CC13) / Mod (CC1).
 *  2. SAMPLEOVI — Full 999-slot SysEx library: audition, waveform view, WAV export,
 *                 WAV trim + Mono 46.875 kHz upload, safe delete.
 *  3. PROJEKTI  — Project P01–P09 TAR/ZIP backup & restore with automatic reload.
 */
public final class MainActivity extends Activity {

    private EpMidiBridge bridge;
    private EpFileClient fileClient;
    private LibraryTabController library;

    private View statusDot;
    private TextView statusTxt;

    private Button tabPlayBtn, tabSamplesBtn, tabProjectsBtn;
    private View playTabView, samplesTabView, projectsTabView;

    // Play tab controls
    private int midiChannel = 0; // 0..15 -> Ch 1..16
    private int currentGroup = 0; // 0..3 -> A..D
    private int chordMode = 0;    // 0=Off, 1=Trijada, 2=Septakord
    private boolean showPads = false;

    private Button playStopBtn;
    private TextView bpmTxt;
    private Button chBtn;
    private Button modeSwitchBtn;
    private LinearLayout kbOptionsRow;
    private LinearLayout padGroupRow;
    private MidiKeyboardView keyboardView;
    private Ko2PadsView padsView;
    private Button[] groupBtns = new Button[4];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        bridge = new EpMidiBridge(this, this::onMidiConnectionChanged);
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
        if (keyboardView != null) keyboardView.releaseAll();
        if (padsView != null) padsView.releaseAll();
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

    private void onMidiConnectionChanged(boolean connected, String deviceName) {
        if (connected) {
            statusDot.setBackground(roundBg(Color.parseColor("#27C96F"), 0, 6));
            statusTxt.setText("Spojeno · " + deviceName);
        } else {
            statusDot.setBackground(roundBg(Color.parseColor("#FF5500"), 0, 6));
            statusTxt.setText("Spoji EP-133 K.O. II USB-C kabelom");
            if (playStopBtn != null) {
                playStopBtn.setText("▶ PLAY");
                playStopBtn.setBackground(roundBg(Color.parseColor("#23252C"), Color.parseColor("#383C47"), 8));
            }
        }
    }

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
        b.setTextSize(12f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor("#ECEAE4"));
        b.setBackground(roundBg(
                accent ? Color.parseColor("#FF5500") : Color.parseColor("#23252C"),
                Color.parseColor("#383C47"), 8));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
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
        top.setPadding(dp(12), dp(8), dp(12), dp(8));

        statusDot = new View(this);
        statusDot.setBackground(roundBg(Color.parseColor("#FF5500"), 0, 6));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dLp.setMarginEnd(dp(8));
        top.addView(statusDot, dLp);

        TextView brand = new TextView(this);
        brand.setText("POMAGALO");
        brand.setTextColor(Color.parseColor("#ECEAE4"));
        brand.setTextSize(14f);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.setMarginEnd(dp(10));
        top.addView(brand, bLp);

        statusTxt = new TextView(this);
        statusTxt.setText("Spoji EP-133 K.O. II USB-C kabelom");
        statusTxt.setTextColor(Color.parseColor("#8A8D96"));
        statusTxt.setTextSize(11f);
        top.addView(statusTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button scanBtn = makeSmallBtn("Traži USB", false);
        scanBtn.setOnClickListener(v -> bridge.scanAndConnect());
        top.addView(scanBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)));

        root.addView(top);

        // ---- Navigation Tabs ----
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackgroundColor(Color.parseColor("#14161B"));
        tabs.setPadding(dp(8), dp(6), dp(8), dp(6));

        tabPlayBtn = makeSmallBtn("SVIRAJ", true);
        tabSamplesBtn = makeSmallBtn("SAMPLEOVI", false);
        tabProjectsBtn = makeSmallBtn("PROJEKTI", false);

        tabPlayBtn.setOnClickListener(v -> selectTab(0));
        tabSamplesBtn.setOnClickListener(v -> selectTab(1));
        tabProjectsBtn.setOnClickListener(v -> selectTab(2));

        tabs.addView(tabPlayBtn, weightLp(1f, 0, 4));
        tabs.addView(tabSamplesBtn, weightLp(1f, 4, 4));
        tabs.addView(tabProjectsBtn, weightLp(1f, 4, 0));
        root.addView(tabs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));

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

        // Row 1: Transport + BPM + Channel + Mode switch
        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER_VERTICAL);

        playStopBtn = makeSmallBtn("▶ PLAY", false);
        playStopBtn.setOnClickListener(v -> {
            if (bridge.isClockRunning()) {
                bridge.stopClock();
                playStopBtn.setText("▶ PLAY");
                playStopBtn.setBackground(roundBg(Color.parseColor("#23252C"), Color.parseColor("#383C47"), 8));
            } else {
                bridge.startClockAndPlay();
                playStopBtn.setText("■ STOP");
                playStopBtn.setBackground(roundBg(Color.parseColor("#FF5500"), Color.parseColor("#FF7733"), 8));
            }
        });
        transport.addView(playStopBtn, wrapLp(0, 6));

        Button bpmMinus = makeSmallBtn("−", false);
        bpmMinus.setOnClickListener(v -> changeBpm(-5));
        transport.addView(bpmMinus, wrapLp(0, 3));

        bpmTxt = new TextView(this);
        bpmTxt.setText("120 BPM");
        bpmTxt.setTextColor(Color.parseColor("#ECEAE4"));
        bpmTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        bpmTxt.setTextSize(12f);
        bpmTxt.setGravity(Gravity.CENTER);
        transport.addView(bpmTxt, new LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT));

        Button bpmPlus = makeSmallBtn("+", false);
        bpmPlus.setOnClickListener(v -> changeBpm(+5));
        transport.addView(bpmPlus, wrapLp(3, 6));

        chBtn = makeSmallBtn("Ch 1", false);
        chBtn.setOnClickListener(v -> showChannelPicker());
        transport.addView(chBtn, wrapLp(0, 6));

        modeSwitchBtn = makeSmallBtn("Padovi", true);
        modeSwitchBtn.setOnClickListener(v -> {
            showPads = !showPads;
            updatePlayModeUi();
        });
        transport.addView(modeSwitchBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        root.addView(transport, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)));

        // Row 2: FX X (CC12) / FX Y (CC13) / MOD (CC1) compact sliders
        LinearLayout ccRow = new LinearLayout(this);
        ccRow.setOrientation(LinearLayout.HORIZONTAL);
        ccRow.setGravity(Gravity.CENTER_VERTICAL);
        ccRow.setPadding(0, dp(4), 0, dp(4));
        ccRow.addView(makeCcSlider("FX X", 12), weightLp(1f, 0, 4));
        ccRow.addView(makeCcSlider("FX Y", 13), weightLp(1f, 4, 4));
        ccRow.addView(makeCcSlider("MOD", 1), weightLp(1f, 4, 0));
        root.addView(ccRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));

        // Row 3A: Keyboard options (Octave, Scale, Root, Chords)
        kbOptionsRow = new LinearLayout(this);
        kbOptionsRow.setOrientation(LinearLayout.HORIZONTAL);
        kbOptionsRow.setGravity(Gravity.CENTER_VERTICAL);

        Button octMinus = makeSmallBtn("Okt −", false);
        Button octPlus = makeSmallBtn("Okt +", false);
        Button scaleBtn = makeSmallBtn("Kromatska", false);
        Button rootBtn = makeSmallBtn("Ton: C", false);
        Button chordBtn = makeSmallBtn("Akord: Off", false);

        octMinus.setOnClickListener(v -> keyboardView.setOctave(keyboardView.getOctave() - 1));
        octPlus.setOnClickListener(v -> keyboardView.setOctave(keyboardView.getOctave() + 1));
        scaleBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Odaberi ljestvicu")
                .setItems(MidiKeyboardView.SCALE_NAMES, (d, which) -> {
                    keyboardView.setScaleIndex(which);
                    scaleBtn.setText(MidiKeyboardView.SCALE_NAMES[which]);
                }).show());
        rootBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Osnovni ton")
                .setItems(MidiKeyboardView.NOTE_NAMES, (d, which) -> {
                    keyboardView.setRootPc(which);
                    rootBtn.setText("Ton: " + MidiKeyboardView.NOTE_NAMES[which]);
                }).show());
        chordBtn.setOnClickListener(v -> {
            chordMode = (chordMode + 1) % 3;
            keyboardView.setChordMode(chordMode);
            String[] names = { "Akord: Off", "Akord: Trijada", "Akord: 7th" };
            chordBtn.setText(names[chordMode]);
            chordBtn.setBackground(roundBg(
                    chordMode == 0 ? Color.parseColor("#23252C") : Color.parseColor("#FF5500"),
                    Color.parseColor("#383C47"), 8));
        });

        kbOptionsRow.addView(octMinus, wrapLp(0, 4));
        kbOptionsRow.addView(octPlus, wrapLp(0, 6));
        kbOptionsRow.addView(scaleBtn, weightLp(1f, 0, 4));
        kbOptionsRow.addView(rootBtn, wrapLp(0, 4));
        kbOptionsRow.addView(chordBtn, weightLp(1f, 0, 0));
        root.addView(kbOptionsRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)));

        // Row 3B: Pad group buttons (A, B, C, D)
        padGroupRow = new LinearLayout(this);
        padGroupRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] gLabels = { "GRUPA A (36–47)", "GRUPA B (48–59)", "GRUPA C (60–71)", "GRUPA D (72–83)" };
        for (int g = 0; g < 4; g++) {
            final int gi = g;
            Button gb = makeSmallBtn(gLabels[g], g == 0);
            gb.setOnClickListener(v -> {
                currentGroup = gi;
                padsView.setGroupIndex(gi);
                for (int k = 0; k < 4; k++) styleTab(groupBtns[k], k == gi);
            });
            groupBtns[g] = gb;
            padGroupRow.addView(gb, weightLp(1f, g == 0 ? 0 : 3, g == 3 ? 0 : 3));
        }
        root.addView(padGroupRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)));

        // Playable surface (Keyboard or 12 Pads)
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
        surfLp.topMargin = dp(6);
        root.addView(surface, surfLp);

        updatePlayModeUi();
        return root;
    }

    private void updatePlayModeUi() {
        keyboardView.releaseAll();
        padsView.releaseAll();
        keyboardView.setVisibility(showPads ? View.GONE : View.VISIBLE);
        kbOptionsRow.setVisibility(showPads ? View.GONE : View.VISIBLE);
        padsView.setVisibility(showPads ? View.VISIBLE : View.GONE);
        padGroupRow.setVisibility(showPads ? View.VISIBLE : View.GONE);
        modeSwitchBtn.setText(showPads ? "Klavijatura" : "Padovi");
    }

    private View makeCcSlider(String label, int ccNum) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(Color.parseColor("#181A1F"), Color.parseColor("#2B2E38"), 8));
        box.setPadding(dp(8), dp(2), dp(8), dp(2));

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
        box.addView(sb, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(22)));
        return box;
    }

    private void changeBpm(int delta) {
        int next = Math.max(40, Math.min(240, bridge.getClockBpm() + delta));
        bridge.setClockBpm(next);
        bpmTxt.setText(next + " BPM");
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
