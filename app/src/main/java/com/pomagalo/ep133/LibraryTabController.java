package com.pomagalo.ep133;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Manages the Sampleovi (999-slot library + waveform trim/upload/download/delete)
 * and Projekti (P01..P09 TAR/ZIP backup & restore) tabs.
 */
public final class LibraryTabController {

    public static final int REQ_PICK_WAV = 201;
    public static final int REQ_SAVE_WAV = 202;
    public static final int REQ_SAVE_TAR = 203;
    public static final int REQ_SAVE_ALL_ZIP = 204;
    public static final int REQ_PICK_TAR = 205;

    private final Activity activity;
    private final EpMidiBridge bridge;
    private final EpFileClient fileClient;
    private final AudioPreviewPlayer previewPlayer = new AudioPreviewPlayer();
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();

    private final List<EpFileClient.SampleSlot> allSlots = new ArrayList<>();
    private final List<EpFileClient.SampleSlot> visibleSlots = new ArrayList<>();
    private final List<EpFileClient.ProjectEntry> projects = new ArrayList<>();

    private int selectedBank = -1; // -1 = all, 0 = 001..099, 1 = 100..199, ...
    private EpFileClient.SampleSlot selectedSlot;
    private int pendingTargetSlot = 1;
    private int pendingProjectNum = 1;
    private byte[] pendingExportBytes;

    // UI references
    private TextView sampleInfoText;
    private TextView sampleProgressText;
    private WaveformView waveformView;
    private SlotAdapter slotAdapter;

    private TextView projectInfoText;
    private ProjectAdapter projectAdapter;

    public LibraryTabController(Activity activity, EpMidiBridge bridge, EpFileClient fileClient) {
        this.activity = activity;
        this.bridge = bridge;
        this.fileClient = fileClient;
    }

    public void shutdown() {
        previewPlayer.stop();
        ioExec.shutdownNow();
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private Button makeBtn(String text, boolean accent) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor("#ECEAE4"));
        b.setBackground(roundBg(accent ? Color.parseColor("#FF5500") : Color.parseColor("#23252C"),
                Color.parseColor("#383C47"), 8));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    // ---- TAB 2: SAMPLEOVI ----
    public View buildSamplesTab() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(8), dp(6), dp(8), dp(8));

        // Top toolbar: Refresh, Upload WAV, Bank filter
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        Button refreshBtn = makeBtn("Osvježi", true);
        refreshBtn.setOnClickListener(v -> refreshSamples());
        bar.addView(refreshBtn, lpWrap(0, 6));

        Button uploadBtn = makeBtn("⬆ Učitaj WAV", false);
        uploadBtn.setOnClickListener(v -> promptSlotAndPickWav());
        bar.addView(uploadBtn, lpWrap(0, 6));

        Button bankBtn = makeBtn("Banka: Svi", false);
        bankBtn.setOnClickListener(v -> showBankPicker(bankBtn));
        bar.addView(bankBtn, lpWrap(0, 6));

        sampleInfoText = new TextView(activity);
        sampleInfoText.setText("Pritisni Osvježi");
        sampleInfoText.setTextColor(Color.parseColor("#8A8D96"));
        sampleInfoText.setTextSize(11f);
        bar.addView(sampleInfoText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

        // Waveform & selected-slot actions
        waveformView = new WaveformView(activity);
        LinearLayout.LayoutParams wfLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(88));
        wfLp.topMargin = dp(6);
        wfLp.bottomMargin = dp(6);
        root.addView(waveformView, wfLp);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);

        Button playHwBtn = makeBtn("▶ Sviraj KO2", false);
        playHwBtn.setOnClickListener(v -> auditionSelected());
        actionRow.addView(playHwBtn, lpWeight(1f, 0, 4));

        Button dlBtn = makeBtn("⬇ Valni / WAV", false);
        dlBtn.setOnClickListener(v -> downloadAndPreviewSelected());
        actionRow.addView(dlBtn, lpWeight(1f, 4, 4));

        Button delBtn = makeBtn("✕ Obriši", false);
        delBtn.setOnClickListener(v -> confirmDeleteSelected());
        actionRow.addView(delBtn, lpWeight(0.8f, 4, 0));

        root.addView(actionRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36)));

        sampleProgressText = new TextView(activity);
        sampleProgressText.setText("");
        sampleProgressText.setTextColor(Color.parseColor("#FF5500"));
        sampleProgressText.setTextSize(11f);
        sampleProgressText.setPadding(0, dp(3), 0, dp(3));
        root.addView(sampleProgressText);

        // Slot list
        ListView list = new ListView(activity);
        list.setDividerHeight(dp(4));
        list.setDivider(null);
        slotAdapter = new SlotAdapter();
        list.setAdapter(slotAdapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            selectedSlot = visibleSlots.get(pos);
            slotAdapter.notifyDataSetChanged();
            waveformView.clear(String.format(Locale.US, "Slot %03d · %s (%.1f KB) — klikni ⬇ za valni oblik",
                    selectedSlot.slot, displaySlotName(selectedSlot), selectedSlot.byteSize / 1024.0));
        });
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    // ---- TAB 3: PROJEKTI ----
    public View buildProjectsTab() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(8), dp(6), dp(8), dp(8));

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        Button refreshBtn = makeBtn("Osvježi projekte", true);
        refreshBtn.setOnClickListener(v -> refreshProjects());
        bar.addView(refreshBtn, lpWrap(0, 6));

        Button zipAllBtn = makeBtn("⬇ Backup svih (.zip)", false);
        zipAllBtn.setOnClickListener(v -> startBackupAllProjects());
        bar.addView(zipAllBtn, lpWrap(0, 6));

        root.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

        projectInfoText = new TextView(activity);
        projectInfoText.setText("Projekti P01–P09 na EP-133 K.O. II (klikni projekt za Backup ili Restore)");
        projectInfoText.setTextColor(Color.parseColor("#8A8D96"));
        projectInfoText.setTextSize(11f);
        projectInfoText.setPadding(0, dp(6), 0, dp(6));
        root.addView(projectInfoText);

        ListView list = new ListView(activity);
        list.setDividerHeight(dp(6));
        list.setDivider(null);
        projectAdapter = new ProjectAdapter();
        list.setAdapter(projectAdapter);
        list.setOnItemClickListener((p, v, pos, id) -> showProjectActionDialog(projects.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private void showBankPicker(Button bankBtn) {
        String[] labels = {
                "Svi slotovi (001–999)", "001–099", "100–199", "200–299", "300–399",
                "400–499", "500–599", "600–699", "700–799", "800–899", "900–999"
        };
        new AlertDialog.Builder(activity)
                .setTitle("Odaberi banku")
                .setItems(labels, (d, which) -> {
                    selectedBank = which - 1;
                    bankBtn.setText(which == 0 ? "Banka: Svi" : ("Banka: " + labels[which]));
                    applyBankFilter();
                })
                .show();
    }

    private void applyBankFilter() {
        visibleSlots.clear();
        for (EpFileClient.SampleSlot s : allSlots) {
            if (selectedBank < 0) {
                visibleSlots.add(s);
            } else {
                int lo = selectedBank == 0 ? 1 : selectedBank * 100;
                int hi = selectedBank * 100 + 99;
                if (s.slot >= lo && s.slot <= hi) visibleSlots.add(s);
            }
        }
        if (slotAdapter != null) slotAdapter.notifyDataSetChanged();
    }

    public void refreshSamples() {
        if (!bridge.isConnected()) {
            toast("Spoji EP-133 K.O. II putem USB-C kabela.");
            return;
        }
        setSampleProgress("Učitavam popis 999 slotova...");
        ioExec.execute(() -> {
            try {
                List<EpFileClient.SampleSlot> list = fileClient.listSounds();
                long totalBytes = 0;
                for (EpFileClient.SampleSlot s : list) totalBytes += s.byteSize;
                long finalTotal = totalBytes;
                activity.runOnUiThread(() -> {
                    allSlots.clear();
                    allSlots.addAll(list);
                    applyBankFilter();
                    sampleInfoText.setText(String.format(Locale.US, "%d sampleova · %.1f MB",
                            list.size(), finalTotal / (1024.0 * 1024.0)));
                    setSampleProgress("");
                });
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    private void auditionSelected() {
        if (selectedSlot == null) { toast("Prvo odaberi sample na popisu."); return; }
        int slot = selectedSlot.slot;
        ioExec.execute(() -> {
            try {
                fileClient.auditionSound(slot);
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    private void downloadAndPreviewSelected() {
        if (selectedSlot == null) { toast("Prvo odaberi sample na popisu."); return; }
        EpFileClient.SampleSlot slot = selectedSlot;
        setSampleProgress("Preuzimam slot " + slot.slot + "...");
        ioExec.execute(() -> {
            try {
                JSONObject meta = fileClient.getSampleMetadata(slot.slot);
                int sr = meta.optInt("samplerate", EpSysExProtocol.NATIVE_SAMPLE_RATE);
                int ch = meta.optInt("channels", 1);
                String metaName = meta.optString("name", "");
                if (!metaName.isEmpty()) slot.name = metaName;
                slot.sampleRate = sr;
                slot.channels = ch;

                byte[] pcm = fileClient.downloadSoundPcm(slot.slot, (d, t, m) ->
                        setSampleProgress(String.format(Locale.US, "%s %d%%", m, t > 0 ? (d * 100 / t) : 0)));
                WavAudioUtil.DecodedAudio decoded = WavAudioUtil.fromRawS16Le(pcm, sr, ch);
                byte[] wavBytes = WavAudioUtil.encodeWav(pcm, sr, ch);

                activity.runOnUiThread(() -> {
                    setSampleProgress(String.format(Locale.US, "Slot %03d · %d Hz · %s · %.2fs",
                            slot.slot, sr, ch == 2 ? "Stereo" : "Mono", decoded.durationSec()));
                    waveformView.setAudio(decoded, false);
                    slotAdapter.notifyDataSetChanged();
                    previewPlayer.play(pcm, sr, ch);

                    new AlertDialog.Builder(activity)
                            .setTitle(String.format(Locale.US, "Slot %03d — %s", slot.slot, displaySlotName(slot)))
                            .setMessage("Valni oblik je učitan i reproduciran. Želiš li spremiti WAV na uređaj?")
                            .setPositiveButton("Spremi WAV", (dlg, w) -> {
                                pendingExportBytes = wavBytes;
                                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                                i.addCategory(Intent.CATEGORY_OPENABLE);
                                i.setType("audio/wav");
                                i.putExtra(Intent.EXTRA_TITLE, String.format(Locale.US, "%03d_%s.wav",
                                        slot.slot, displaySlotName(slot).replaceAll("[^a-zA-Z0-9_-]", "_")));
                                activity.startActivityForResult(i, REQ_SAVE_WAV);
                            })
                            .setNegativeButton("Zatvori", null)
                            .show();
                });
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    private void confirmDeleteSelected() {
        if (selectedSlot == null) { toast("Prvo odaberi sample na popisu."); return; }
        EpFileClient.SampleSlot slot = selectedSlot;
        new AlertDialog.Builder(activity)
                .setTitle("Obriši slot " + slot.slot + "?")
                .setMessage("Trajno briše sample \"" + displaySlotName(slot) + "\" s EP-133 K.O. II.")
                .setPositiveButton("Obriši", (d, w) -> {
                    setSampleProgress("Brišem slot " + slot.slot + "...");
                    ioExec.execute(() -> {
                        try {
                            fileClient.deleteSound(slot.slot);
                            activity.runOnUiThread(() -> {
                                selectedSlot = null;
                                waveformView.clear("Sample obrisan.");
                                toast("Slot " + slot.slot + " obrisan.");
                                refreshSamples();
                            });
                        } catch (Exception e) {
                            showError(e);
                        }
                    });
                })
                .setNegativeButton("Odustani", null)
                .show();
    }

    private void promptSlotAndPickWav() {
        if (!bridge.isConnected()) {
            toast("Spoji EP-133 K.O. II putem USB-C kabela.");
            return;
        }
        EditText slotInput = new EditText(activity);
        slotInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        int suggested = (selectedSlot != null) ? selectedSlot.slot : findFirstFreeSlot();
        slotInput.setText(String.valueOf(suggested));

        new AlertDialog.Builder(activity)
                .setTitle("Odredišni slot (1–999)")
                .setMessage("Unesi broj slota na EP-133 u koji želiš učitati WAV:")
                .setView(slotInput)
                .setPositiveButton("Odaberi WAV", (d, w) -> {
                    try {
                        int s = Integer.parseInt(slotInput.getText().toString().trim());
                        if (s < 1 || s > 999) { toast("Slot mora biti 1–999."); return; }
                        pendingTargetSlot = s;
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("audio/*");
                        activity.startActivityForResult(i, REQ_PICK_WAV);
                    } catch (Exception e) {
                        toast("Neispravan broj slota.");
                    }
                })
                .setNegativeButton("Odustani", null)
                .show();
    }

    private int findFirstFreeSlot() {
        boolean[] used = new boolean[1000];
        for (EpFileClient.SampleSlot s : allSlots) {
            if (s.slot >= 1 && s.slot <= 999) used[s.slot] = true;
        }
        for (int i = 1; i <= 999; i++) {
            if (!used[i]) return i;
        }
        return 1;
    }

    // ---- PROJECTS ----
    public void refreshProjects() {
        if (!bridge.isConnected()) {
            toast("Spoji EP-133 K.O. II putem USB-C kabela.");
            return;
        }
        projectInfoText.setText("Učitavam projekte...");
        ioExec.execute(() -> {
            try {
                List<EpFileClient.ProjectEntry> list = fileClient.listProjects();
                activity.runOnUiThread(() -> {
                    projects.clear();
                    projects.addAll(list);
                    if (projectAdapter != null) projectAdapter.notifyDataSetChanged();
                    projectInfoText.setText("Pronađeno " + list.size() + " projekata na EP-133.");
                });
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    private void showProjectActionDialog(EpFileClient.ProjectEntry entry) {
        String[] opts = { "⬇ Backup projekta P0" + entry.projectNumber + " (.tar)",
                          "⬆ Vrati (Restore) .tar u P0" + entry.projectNumber };
        new AlertDialog.Builder(activity)
                .setTitle("Projekt P0" + entry.projectNumber)
                .setItems(opts, (d, which) -> {
                    pendingProjectNum = entry.projectNumber;
                    if (which == 0) {
                        downloadProjectForSave(entry.projectNumber);
                    } else {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        activity.startActivityForResult(i, REQ_PICK_TAR);
                    }
                })
                .show();
    }

    private void downloadProjectForSave(int projectNum) {
        projectInfoText.setText("Preuzimam P0" + projectNum + "...");
        ioExec.execute(() -> {
            try {
                byte[] tar = fileClient.readProjectTar(projectNum, (d, t, m) ->
                        activity.runOnUiThread(() -> projectInfoText.setText(
                                String.format(Locale.US, "Preuzimam P0%d... %d%%", projectNum, t > 0 ? d * 100 / t : 0))));
                activity.runOnUiThread(() -> {
                    pendingExportBytes = tar;
                    projectInfoText.setText("P0" + projectNum + " spreman za spremanje (" + (tar.length / 1024) + " KB).");
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("application/x-tar");
                    i.putExtra(Intent.EXTRA_TITLE, String.format(Locale.US, "EP133_P%02d.tar", projectNum));
                    activity.startActivityForResult(i, REQ_SAVE_TAR);
                });
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    private void startBackupAllProjects() {
        if (!bridge.isConnected()) { toast("Spoji EP-133 K.O. II."); return; }
        projectInfoText.setText("Preuzimam sve projekte...");
        ioExec.execute(() -> {
            try {
                List<EpFileClient.ProjectEntry> list = fileClient.listProjects();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ZipOutputStream zos = new ZipOutputStream(bos);
                for (EpFileClient.ProjectEntry pe : list) {
                    activity.runOnUiThread(() -> projectInfoText.setText("Backup P0" + pe.projectNumber + "..."));
                    byte[] tar = fileClient.readProjectTar(pe.projectNumber, null);
                    zos.putNextEntry(new ZipEntry(String.format(Locale.US, "projects/P%02d.tar", pe.projectNumber)));
                    zos.write(tar);
                    zos.closeEntry();
                }
                zos.close();
                byte[] zipBytes = bos.toByteArray();
                activity.runOnUiThread(() -> {
                    pendingExportBytes = zipBytes;
                    projectInfoText.setText("Backup svih projekata spreman (" + (zipBytes.length / 1024) + " KB).");
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("application/zip");
                    i.putExtra(Intent.EXTRA_TITLE, "EP133_Projekti_Backup.zip");
                    activity.startActivityForResult(i, REQ_SAVE_ALL_ZIP);
                });
            } catch (Exception e) {
                showError(e);
            }
        });
    }

    // ---- Activity Result (SAF file pickers / savers) ----
    public void onActivityResult(int reqCode, int resCode, Intent data) {
        if (resCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (reqCode == REQ_SAVE_WAV || reqCode == REQ_SAVE_TAR || reqCode == REQ_SAVE_ALL_ZIP) {
            byte[] bytes = pendingExportBytes;
            pendingExportBytes = null;
            if (bytes == null) return;
            ioExec.execute(() -> {
                try (OutputStream os = activity.getContentResolver().openOutputStream(uri)) {
                    if (os != null) os.write(bytes);
                    activity.runOnUiThread(() -> toast("Datoteka uspješno spremljena!"));
                } catch (Exception e) {
                    showError(e);
                }
            });
        } else if (reqCode == REQ_PICK_WAV) {
            ioExec.execute(() -> {
                try {
                    byte[] raw = readUriBytes(uri);
                    WavAudioUtil.DecodedAudio audio = WavAudioUtil.parseWav(raw);
                    activity.runOnUiThread(() -> openTrimAndUploadDialog(audio, pendingTargetSlot));
                } catch (Exception e) {
                    showError(e);
                }
            });
        } else if (reqCode == REQ_PICK_TAR) {
            ioExec.execute(() -> {
                try {
                    byte[] tar = readUriBytes(uri);
                    activity.runOnUiThread(() -> new AlertDialog.Builder(activity)
                            .setTitle("Vrati projekt P0" + pendingProjectNum + "?")
                            .setMessage("Zamijenit će projekt P0" + pendingProjectNum + " (" + (tar.length / 1024) + " KB) na EP-133.")
                            .setPositiveButton("Vrati", (d, w) -> ioExec.execute(() -> {
                                try {
                                    fileClient.writeProjectTarAndReload(pendingProjectNum, tar, (dn, tt, mm) ->
                                            activity.runOnUiThread(() -> projectInfoText.setText(
                                                    String.format(Locale.US, "Slanje P0%d... %d%%", pendingProjectNum, tt > 0 ? dn * 100 / tt : 0))));
                                    activity.runOnUiThread(() -> {
                                        projectInfoText.setText("Projekt P0" + pendingProjectNum + " vraćen i učitan!");
                                        toast("Projekt vraćen!");
                                        refreshProjects();
                                    });
                                } catch (Exception ex) {
                                    showError(ex);
                                }
                            }))
                            .setNegativeButton("Odustani", null)
                            .show());
                } catch (Exception e) {
                    showError(e);
                }
            });
        }
    }

    private void openTrimAndUploadDialog(WavAudioUtil.DecodedAudio audio, int slot) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(6));

        WaveformView wf = new WaveformView(activity);
        wf.setAudio(audio, true);
        box.addView(wf, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(110)));

        TextView durLbl = new TextView(activity);
        durLbl.setTextColor(Color.parseColor("#ECEAE4"));
        durLbl.setTextSize(12f);
        durLbl.setPadding(0, dp(6), 0, dp(6));
        durLbl.setText(String.format(Locale.US, "Izvor: %d Hz, %s · Trajanje: %.2fs",
                audio.sampleRate, audio.channels == 2 ? "Stereo" : "Mono", audio.durationSec()));
        box.addView(durLbl);

        wf.setTrimListener((s, e) -> {
            float cutSec = audio.durationSec() * (e - s);
            durLbl.setText(String.format(Locale.US, "Odrezano: %.0f%%–%.0f%% · Novo trajanje: %.2fs",
                    s * 100f, e * 100f, cutSec));
        });

        EditText nameInput = new EditText(activity);
        nameInput.setHint("Naziv samplea (do 20 znakova)");
        nameInput.setText(String.format(Locale.US, "SMP_%03d", slot));
        box.addView(nameInput);

        CheckBox monoCheck = new CheckBox(activity);
        monoCheck.setText("Pretvori u Mono 46.875 Hz (štedi 50% memorije)");
        monoCheck.setChecked(true);
        box.addView(monoCheck);

        Button testPlay = makeBtn("▶ Preslušaj odrezano", false);
        testPlay.setOnClickListener(v -> {
            byte[] pcm = WavAudioUtil.prepareForEp133(audio, wf.getStartRatio(), wf.getEndRatio(),
                    monoCheck.isChecked(), EpSysExProtocol.NATIVE_SAMPLE_RATE);
            previewPlayer.play(pcm, EpSysExProtocol.NATIVE_SAMPLE_RATE, monoCheck.isChecked() ? 1 : audio.channels);
        });
        box.addView(testPlay);

        new AlertDialog.Builder(activity)
                .setTitle(String.format(Locale.US, "Uredi i pošalji u Slot %03d", slot))
                .setView(box)
                .setPositiveButton("Pošalji na EP-133", (d, w) -> {
                    previewPlayer.stop();
                    boolean forceMono = monoCheck.isChecked();
                    int outCh = (forceMono || audio.channels == 1) ? 1 : 2;
                    String name = nameInput.getText().toString();
                    float sR = wf.getStartRatio(), eR = wf.getEndRatio();
                    setSampleProgress("Pripremam audio (46.875 Hz)...");
                    ioExec.execute(() -> {
                        try {
                            byte[] pcm = WavAudioUtil.prepareForEp133(
                                    audio, sR, eR, forceMono, EpSysExProtocol.NATIVE_SAMPLE_RATE);
                            fileClient.uploadSoundPcm(slot, pcm, name, EpSysExProtocol.NATIVE_SAMPLE_RATE, outCh,
                                    (dn, tt, mm) -> setSampleProgress(String.format(Locale.US, "%s %d%%",
                                            mm, tt > 0 ? (dn * 100 / tt) : 0)));
                            activity.runOnUiThread(() -> {
                                setSampleProgress("");
                                toast("Sample poslan u slot " + slot + "!");
                                refreshSamples();
                            });
                        } catch (Exception ex) {
                            showError(ex);
                        }
                    });
                })
                .setNegativeButton("Odustani", (d, w) -> previewPlayer.stop())
                .show();
    }

    private byte[] readUriBytes(Uri uri) throws Exception {
        try (InputStream is = activity.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new Exception("Ne mogu otvoriti datoteku.");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private void setSampleProgress(String msg) {
        activity.runOnUiThread(() -> {
            if (sampleProgressText != null) sampleProgressText.setText(msg);
        });
    }

    private void showError(Exception e) {
        activity.runOnUiThread(() -> {
            setSampleProgress("");
            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
            toast(msg);
        });
    }

    private void toast(String msg) {
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
    }

    private static String displaySlotName(EpFileClient.SampleSlot s) {
        if (s.name != null && !s.name.isEmpty()) return s.name;
        return String.format(Locale.US, "Slot %03d", s.slot);
    }

    private LinearLayout.LayoutParams lpWrap(int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
        lp.leftMargin = dp(l);
        lp.rightMargin = dp(r);
        return lp;
    }

    private LinearLayout.LayoutParams lpWeight(float w, int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w);
        lp.leftMargin = dp(l);
        lp.rightMargin = dp(r);
        return lp;
    }

    private final class SlotAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleSlots.size(); }
        @Override public Object getItem(int pos) { return visibleSlots.get(pos); }
        @Override public long getItemId(int pos) { return visibleSlots.get(pos).slot; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            EpFileClient.SampleSlot s = visibleSlots.get(pos);
            boolean sel = (selectedSlot != null && selectedSlot.slot == s.slot);

            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(roundBg(
                    sel ? Color.parseColor("#2E1E17") : Color.parseColor("#1A1C22"),
                    sel ? Color.parseColor("#FF5500") : Color.parseColor("#2B2E38"), 8));

            TextView num = new TextView(activity);
            num.setText(String.format(Locale.US, "%03d", s.slot));
            num.setTextColor(Color.parseColor("#FF5500"));
            num.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            num.setTextSize(14f);
            row.addView(num, new LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView name = new TextView(activity);
            name.setText(displaySlotName(s));
            name.setTextColor(Color.parseColor("#ECEAE4"));
            name.setTextSize(13f);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView sz = new TextView(activity);
            sz.setText(String.format(Locale.US, "%.0f KB", s.byteSize / 1024.0));
            sz.setTextColor(Color.parseColor("#8A8D96"));
            sz.setTextSize(12f);
            row.addView(sz);
            return row;
        }
    }

    private final class ProjectAdapter extends BaseAdapter {
        @Override public int getCount() { return projects.size(); }
        @Override public Object getItem(int pos) { return projects.get(pos); }
        @Override public long getItemId(int pos) { return projects.get(pos).projectNumber; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            EpFileClient.ProjectEntry pe = projects.get(pos);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(14), dp(14), dp(14));
            row.setBackground(roundBg(Color.parseColor("#1A1C22"), Color.parseColor("#2B2E38"), 10));

            TextView title = new TextView(activity);
            title.setText(String.format(Locale.US, "PROJEKT P%02d", pe.projectNumber));
            title.setTextColor(Color.parseColor("#FF5500"));
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextSize(15f);
            row.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView sub = new TextView(activity);
            sub.setText(String.format(Locale.US, "FID %d · Backup / Restore ›", pe.fid));
            sub.setTextColor(Color.parseColor("#ECEAE4"));
            sub.setTextSize(12f);
            row.addView(sub);
            return row;
        }
    }
}
