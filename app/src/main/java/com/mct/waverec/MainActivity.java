package com.mct.waverec;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 波形レコーダー — record singing, trim it, export a waveform video
 * (9:16 / 1:1 / 16:9 MP4) for Instagram Reels etc. Pure Java, no
 * external dependencies. White base + purple accent UI.
 */
public class MainActivity extends Activity {

    private static final int SAMPLE_RATE = 48_000;
    private static final int MAX_FRAMES = SAMPLE_RATE * 60 * 30; // 30 min cap
    private static final int REQ_RECORD = 1;
    private static final int REQ_IMPORT = 2;

    private static final int PURPLE = Color.rgb(124, 58, 237);
    private static final int PURPLE_DARK = Color.rgb(91, 33, 182);
    private static final int LAVENDER_BG = Color.rgb(245, 243, 255);
    private static final int TEXT_DARK = Color.rgb(36, 27, 58);
    private static final int TEXT_MUTED = Color.rgb(107, 95, 140);

    private final Handler handler = new Handler(Looper.getMainLooper());

    // Views
    private WaveformView waveform;
    private TextView timeLabel;
    private TextView statusLabel;
    private TextView trimLabel;
    private ProgressBar levelBar;
    private Button recordButton;
    private Button pauseRecordButton;
    private Button playButton;
    private Button importButton;
    private SeekBar trimStartBar;
    private SeekBar trimEndBar;
    private EditText titleInput;
    private RadioGroup aspectGroup;
    private Button exportButton;
    private Button cancelExportButton;
    private ProgressBar exportProgress;
    private Button shareVideoButton;
    private Button saveWavButton;
    private Button shareWavButton;
    private ObjectAnimator recordPulse;

    // Recording state
    private AudioRecord audioRecord;
    private Thread recordThread;
    private volatile boolean recording = false;
    private volatile boolean recordPaused = false;
    private AudioImporter.GrowableShorts recordBuffer;
    private volatile float currentLevel = 0f;
    private long lastLiveUpdateMs = 0;

    // Loaded audio state
    private short[] pcm = null;
    private String sourceName = "";
    private Uri lastVideoUri = null;
    private Uri lastWavUri = null;

    // Playback state
    private AudioTrack audioTrack;
    private Thread playThread;
    private volatile boolean playing = false;
    private volatile int playPosFrames = 0;
    private volatile int writerPosFrames = 0;
    private int headBasePosition = 0;   // playbackHeadPosition at segment start
    private int headBaseFrames = 0;     // playPosFrames at segment start

    // Export state
    private final AtomicBoolean exportCancelled = new AtomicBoolean(false);
    private volatile boolean exporting = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        updateControls();
    }

    @Override
    protected void onDestroy() {
        exportCancelled.set(true);
        stopPlayback();
        if (recording) stopRecordingInternal(false);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(32));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("波形レコーダー");
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_DARK);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("録音して、波形動画にして、リールへ。");
        subtitle.setTextSize(14);
        subtitle.setTextColor(TEXT_MUTED);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        waveform = new WaveformView(this);
        waveform.setOnSeekListener(fraction -> {
            if (pcm == null || recording) return;
            int[] trim = currentTrimFrames();
            int target = (int) (fraction * pcm.length);
            target = WaveMath.clamp(target, trim[0], Math.max(trim[0], trim[1] - 1));
            seekTo(target);
        });
        root.addView(waveform, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));

        timeLabel = new TextView(this);
        timeLabel.setText("0:00 / 0:00");
        timeLabel.setTextSize(22);
        timeLabel.setTypeface(Typeface.DEFAULT_BOLD);
        timeLabel.setTextColor(PURPLE_DARK);
        timeLabel.setGravity(Gravity.CENTER);
        timeLabel.setPadding(0, dp(12), 0, dp(2));
        root.addView(timeLabel);

        statusLabel = new TextView(this);
        statusLabel.setText("録音ボタンを押して歌い始めよう");
        statusLabel.setTextSize(13);
        statusLabel.setTextColor(TEXT_MUTED);
        statusLabel.setGravity(Gravity.CENTER);
        root.addView(statusLabel);

        levelBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        levelBar.setMax(100);
        levelBar.setProgress(0);
        levelBar.setProgressTintList(ColorStateList.valueOf(PURPLE));
        levelBar.setProgressBackgroundTintList(
                ColorStateList.valueOf(Color.rgb(221, 214, 254)));
        LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        levelLp.topMargin = dp(12);
        root.addView(levelBar, levelLp);

        // Record row: big round button + pause/resume.
        LinearLayout recordRow = new LinearLayout(this);
        recordRow.setOrientation(LinearLayout.HORIZONTAL);
        recordRow.setGravity(Gravity.CENTER);
        recordRow.setPadding(0, dp(20), 0, dp(4));

        recordButton = new Button(this);
        recordButton.setText("●");
        recordButton.setTextSize(30);
        recordButton.setTextColor(Color.WHITE);
        recordButton.setBackground(ovalBg(PURPLE));
        recordButton.setOnClickListener(v -> onRecordButton());
        addPressMotion(recordButton);
        recordRow.addView(recordButton, new LinearLayout.LayoutParams(dp(84), dp(84)));

        pauseRecordButton = secondaryButton("一時停止");
        pauseRecordButton.setOnClickListener(v -> onPauseRecordButton());
        LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(52));
        pauseLp.leftMargin = dp(16);
        recordRow.addView(pauseRecordButton, pauseLp);
        root.addView(recordRow);

        TextView recordHint = new TextView(this);
        recordHint.setText("● 録音開始 / ■ 停止");
        recordHint.setTextSize(12);
        recordHint.setTextColor(TEXT_MUTED);
        recordHint.setGravity(Gravity.CENTER);
        root.addView(recordHint);

        // Play / import row.
        LinearLayout playRow = new LinearLayout(this);
        playRow.setOrientation(LinearLayout.HORIZONTAL);
        playRow.setPadding(0, dp(18), 0, 0);
        playButton = primaryButton("▶ 再生");
        playButton.setOnClickListener(v -> onPlayButton());
        playRow.addView(playButton, weightedLp(0));
        importButton = secondaryButton("音声を取り込む");
        importButton.setOnClickListener(v -> onImportButton());
        playRow.addView(importButton, weightedLp(dp(12)));
        root.addView(playRow);

        // Trim section.
        root.addView(sectionLabel("トリミング（再生・書き出しに反映）"));
        trimStartBar = trimSeekBar();
        trimEndBar = trimSeekBar();
        trimEndBar.setProgress(1000);
        SeekBar.OnSeekBarChangeListener trimListener =
                new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar bar, int p, boolean user) {
                        if (user) onTrimChanged(bar);
                    }
                    @Override public void onStartTrackingTouch(SeekBar bar) {}
                    @Override public void onStopTrackingTouch(SeekBar bar) {}
                };
        trimStartBar.setOnSeekBarChangeListener(trimListener);
        trimEndBar.setOnSeekBarChangeListener(trimListener);
        root.addView(labeledBar("開始", trimStartBar));
        root.addView(labeledBar("終了", trimEndBar));
        trimLabel = new TextView(this);
        trimLabel.setTextSize(13);
        trimLabel.setTextColor(TEXT_MUTED);
        root.addView(trimLabel);

        // Title input.
        root.addView(sectionLabel("タイトル（動画に入ります）"));
        titleInput = new EditText(this);
        titleInput.setHint("曲名など");
        titleInput.setSingleLine(true);
        titleInput.setInputType(InputType.TYPE_CLASS_TEXT);
        titleInput.setTextColor(TEXT_DARK);
        titleInput.setHintTextColor(TEXT_MUTED);
        titleInput.setBackground(roundedBg(LAVENDER_BG, dp(14)));
        titleInput.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.addView(titleInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Aspect ratio.
        root.addView(sectionLabel("動画サイズ"));
        aspectGroup = new RadioGroup(this);
        aspectGroup.setOrientation(RadioGroup.HORIZONTAL);
        aspectGroup.addView(aspectRadio("9:16 リール", 0, true));
        aspectGroup.addView(aspectRadio("1:1 正方形", 1, false));
        aspectGroup.addView(aspectRadio("16:9 横", 2, false));
        root.addView(aspectGroup);

        // Export.
        exportButton = primaryButton("波形動画を書き出す");
        exportButton.setTextSize(17);
        exportButton.setOnClickListener(v -> onExportButton());
        LinearLayout.LayoutParams exportLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        exportLp.topMargin = dp(22);
        root.addView(exportButton, exportLp);

        exportProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        exportProgress.setMax(1000);
        exportProgress.setProgressTintList(ColorStateList.valueOf(PURPLE));
        exportProgress.setProgressBackgroundTintList(
                ColorStateList.valueOf(Color.rgb(221, 214, 254)));
        exportProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        progLp.topMargin = dp(14);
        root.addView(exportProgress, progLp);

        cancelExportButton = secondaryButton("書き出しをキャンセル");
        cancelExportButton.setVisibility(View.GONE);
        cancelExportButton.setOnClickListener(v -> exportCancelled.set(true));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        cancelLp.topMargin = dp(10);
        root.addView(cancelExportButton, cancelLp);

        // Share / save row.
        LinearLayout shareRow = new LinearLayout(this);
        shareRow.setOrientation(LinearLayout.HORIZONTAL);
        shareRow.setPadding(0, dp(16), 0, 0);
        shareVideoButton = secondaryButton("動画を共有");
        shareVideoButton.setOnClickListener(v -> shareUri(lastVideoUri, "video/mp4"));
        shareRow.addView(shareVideoButton, weightedLp(0));
        saveWavButton = secondaryButton("WAV保存");
        saveWavButton.setOnClickListener(v -> saveWav(false));
        shareRow.addView(saveWavButton, weightedLp(dp(10)));
        shareWavButton = secondaryButton("WAV共有");
        shareWavButton.setOnClickListener(v -> saveWav(true));
        shareRow.addView(shareWavButton, weightedLp(dp(10)));
        root.addView(shareRow);

        TextView footer = new TextView(this);
        footer.setText("動画は Movies/WaveformRecorder、WAVは Music/WaveformRecorder に保存されます。"
                + "波形をタップ／ドラッグでシークできます。");
        footer.setTextSize(12);
        footer.setTextColor(TEXT_MUTED);
        footer.setPadding(0, dp(18), 0, 0);
        root.addView(footer);

        animateIn(root);
        return scroll;
    }

    private void animateIn(LinearLayout root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dp(18));
            child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(i * 45L).setDuration(420)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private void addPressMotion(View view) {
        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160)
                            .setInterpolator(new DecelerateInterpolator()).start();
                    break;
            }
            return false; // let click handling proceed
        });
    }

    private TextView sectionLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(14);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(TEXT_DARK);
        label.setPadding(0, dp(22), 0, dp(8));
        return label;
    }

    private SeekBar trimSeekBar() {
        SeekBar bar = new SeekBar(this);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(PURPLE));
        bar.setProgressBackgroundTintList(
                ColorStateList.valueOf(Color.rgb(221, 214, 254)));
        bar.setThumbTintList(ColorStateList.valueOf(PURPLE));
        return bar;
    }

    private View labeledBar(String label, SeekBar bar) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(13);
        text.setTextColor(TEXT_MUTED);
        row.addView(text, new LinearLayout.LayoutParams(dp(40),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(bar, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private RadioButton aspectRadio(String label, int id, boolean checked) {
        RadioButton radio = new RadioButton(this);
        radio.setId(id + 100);
        radio.setText(label);
        radio.setTextSize(14);
        radio.setTextColor(TEXT_DARK);
        radio.setButtonTintList(ColorStateList.valueOf(PURPLE));
        radio.setChecked(checked);
        radio.setPadding(dp(4), dp(8), dp(14), dp(8));
        return radio;
    }

    private Button primaryButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(roundedBg(PURPLE, dp(16)));
        button.setAllCaps(false);
        addPressMotion(button);
        return button;
    }

    private Button secondaryButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(PURPLE_DARK);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(roundedBg(LAVENDER_BG, dp(16)));
        button.setAllCaps(false);
        addPressMotion(button);
        return button;
    }

    private LinearLayout.LayoutParams weightedLp(int leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, dp(52), 1f);
        lp.leftMargin = leftMargin;
        return lp;
    }

    private GradientDrawable roundedBg(int color, int radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radiusPx);
        return drawable;
    }

    private GradientDrawable ovalBg(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void updateControls() {
        boolean hasAudio = pcm != null && pcm.length > 0;
        pauseRecordButton.setEnabled(recording);
        pauseRecordButton.setAlpha(recording ? 1f : 0.4f);
        playButton.setEnabled(hasAudio && !recording && !exporting);
        playButton.setAlpha(playButton.isEnabled() ? 1f : 0.4f);
        importButton.setEnabled(!recording && !exporting);
        trimStartBar.setEnabled(hasAudio && !recording);
        trimEndBar.setEnabled(hasAudio && !recording);
        exportButton.setEnabled(hasAudio && !recording && !exporting);
        exportButton.setAlpha(exportButton.isEnabled() ? 1f : 0.4f);
        shareVideoButton.setEnabled(lastVideoUri != null && !exporting);
        shareVideoButton.setAlpha(shareVideoButton.isEnabled() ? 1f : 0.4f);
        saveWavButton.setEnabled(hasAudio && !recording && !exporting);
        saveWavButton.setAlpha(saveWavButton.isEnabled() ? 1f : 0.4f);
        shareWavButton.setEnabled(hasAudio && !recording && !exporting);
        shareWavButton.setAlpha(shareWavButton.isEnabled() ? 1f : 0.4f);
        recordButton.setEnabled(!exporting);
        recordButton.setText(recording ? "■" : "●");
        pauseRecordButton.setText(recordPaused ? "再開" : "一時停止");
        playButton.setText(playing ? "⏸ 一時停止" : "▶ 再生");
        updateTrimLabel();
    }

    // ------------------------------------------------------------- recording

    private void onRecordButton() {
        if (recording) {
            stopRecordingInternal(true);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD);
            return;
        }
        startRecording();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording();
        } else if (requestCode == REQ_RECORD) {
            toast("マイク権限が必要です");
        }
    }

    private void startRecording() {
        stopPlayback();
        int minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            toast("この端末では48kHz録音が使えません");
            return;
        }
        // Prefer UNPROCESSED (no AGC/noise suppression — better for singing)
        // only when the device explicitly reports support; else plain MIC.
        // VOICE_RECOGNITION is avoided: it applies speech processing.
        AudioManager audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        boolean unprocessedSupported = audioManager != null && "true".equals(
                audioManager.getProperty(
                        AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        int source = unprocessedSupported
                ? MediaRecorder.AudioSource.UNPROCESSED
                : MediaRecorder.AudioSource.MIC;
        AudioRecord record = createAudioRecord(source, minBuffer);
        if (record == null && source != MediaRecorder.AudioSource.MIC) {
            record = createAudioRecord(MediaRecorder.AudioSource.MIC, minBuffer);
        }
        if (record == null) {
            toast("録音を開始できませんでした");
            return;
        }
        audioRecord = record;
        recordBuffer = new AudioImporter.GrowableShorts();
        recording = true;
        recordPaused = false;
        currentLevel = 0f;
        waveform.setLive(true);
        waveform.setPlayFraction(-1f);
        waveform.setPeaks(new float[0]);
        statusLabel.setText("録音中…");
        startRecordPulse();
        updateControls();

        recordThread = new Thread(() -> {
            short[] chunk = new short[2048];
            try {
                audioRecord.startRecording();
                while (recording) {
                    int read = audioRecord.read(chunk, 0, chunk.length);
                    if (read > 0) {
                        if (!recordPaused) {
                            recordBuffer.addAll(chunk, 0, read);
                            currentLevel = WaveMath.rms(chunk, 0, read);
                            if (recordBuffer.size() >= MAX_FRAMES) {
                                handler.post(() -> {
                                    toast("30分に達したので録音を止めました");
                                    stopRecordingInternal(true);
                                });
                                break;
                            }
                        } else {
                            currentLevel = 0f;
                        }
                        maybePostLiveUpdate();
                    } else if (read < 0) {
                        handler.post(() -> {
                            toast("録音エラーが発生しました");
                            stopRecordingInternal(true);
                        });
                        break;
                    }
                }
            } catch (Exception e) {
                handler.post(() -> {
                    toast("録音エラー: " + e.getMessage());
                    stopRecordingInternal(true);
                });
            }
        }, "recorder");
        recordThread.start();
    }

    private AudioRecord createAudioRecord(int source, int minBuffer) {
        try {
            AudioRecord record = new AudioRecord(source, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuffer * 2, SAMPLE_RATE / 2));
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                return null;
            }
            return record;
        } catch (Exception e) {
            return null;
        }
    }

    private void maybePostLiveUpdate() {
        long now = System.currentTimeMillis();
        if (now - lastLiveUpdateMs < 100) return;
        lastLiveUpdateMs = now;
        handler.post(() -> {
            if (!recording || recordBuffer == null) return;
            double elapsed = recordBuffer.size() / (double) SAMPLE_RATE;
            timeLabel.setText(WaveMath.formatTime(elapsed));
            levelBar.setProgress(Math.min(100, Math.round(currentLevel * 160)));
            // Live waveform: last ~10 seconds.
            short[] tail = recordBuffer.tail(SAMPLE_RATE * 10);
            waveform.setPeaks(WaveMath.peaks(tail, 0, tail.length, 90));
            statusLabel.setText(recordPaused ? "一時停止中" : "録音中…");
        });
    }

    private void onPauseRecordButton() {
        if (!recording) return;
        recordPaused = !recordPaused;
        statusLabel.setText(recordPaused ? "一時停止中" : "録音中…");
        updateControls();
    }

    private void stopRecordingInternal(boolean keepAudio) {
        if (!recording && audioRecord == null) return;
        recording = false;
        recordPaused = false;
        stopRecordPulse();
        if (recordThread != null) {
            try { recordThread.join(1000); } catch (InterruptedException ignored) {}
            recordThread = null;
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
            audioRecord.release();
            audioRecord = null;
        }
        levelBar.setProgress(0);
        waveform.setLive(false);
        if (keepAudio && recordBuffer != null && recordBuffer.size() > SAMPLE_RATE / 4) {
            short[] recorded = recordBuffer.snapshot();
            sourceName = "rec_" + timestamp();
            // Persist as WAV inside the app right away.
            try {
                File dir = new File(getFilesDir(), "recordings");
                if (!dir.exists()) dir.mkdirs();
                writeWav(new File(dir, sourceName + ".wav"),
                        recorded, 0, recorded.length);
            } catch (IOException ignored) {
                // In-memory audio still usable for playback/export.
            }
            setLoadedAudio(recorded, "録音完了。トリミングして書き出そう");
        } else {
            statusLabel.setText(keepAudio ? "短すぎるので破棄しました" : "録音を中止しました");
            if (pcm != null) refreshWaveformForLoaded();
            updateControls();
        }
        recordBuffer = null;
    }

    private void startRecordPulse() {
        stopRecordPulse();
        recordPulse = ObjectAnimator.ofFloat(recordButton, "scaleX", 1f, 1.12f);
        recordPulse.setDuration(550);
        recordPulse.setRepeatMode(ValueAnimator.REVERSE);
        recordPulse.setRepeatCount(ValueAnimator.INFINITE);
        recordPulse.addUpdateListener(anim ->
                recordButton.setScaleY((Float) anim.getAnimatedValue()));
        recordPulse.start();
    }

    private void stopRecordPulse() {
        if (recordPulse != null) {
            recordPulse.cancel();
            recordPulse = null;
        }
        recordButton.setScaleX(1f);
        recordButton.setScaleY(1f);
    }

    // -------------------------------------------------------------- playback

    private void setLoadedAudio(short[] audio, String status) {
        stopPlayback();
        pcm = audio;
        lastVideoUri = null;
        lastWavUri = null;
        trimStartBar.setProgress(0);
        trimEndBar.setProgress(1000);
        playPosFrames = 0;
        refreshWaveformForLoaded();
        statusLabel.setText(status);
        updateControls();
    }

    private void refreshWaveformForLoaded() {
        if (pcm == null) return;
        waveform.setLive(false);
        waveform.setPeaks(WaveMath.peaks(pcm, 0, pcm.length, 120));
        int[] trim = currentTrimFrames();
        waveform.setTrim(trim[0] / (float) pcm.length, trim[1] / (float) pcm.length);
        waveform.setPlayFraction(playPosFrames / (float) pcm.length);
        updateTimeLabel();
    }

    private int[] currentTrimFrames() {
        if (pcm == null) return new int[]{0, 0};
        return WaveMath.trimFrames(pcm.length, trimStartBar.getProgress(),
                trimEndBar.getProgress(), SAMPLE_RATE / 10);
    }

    private void onTrimChanged(SeekBar changed) {
        if (pcm == null) return;
        // Keep at least ~0.1s between the handles.
        int minGap = Math.max(1, 1000 * (SAMPLE_RATE / 10) / Math.max(1, pcm.length));
        if (changed == trimStartBar
                && trimStartBar.getProgress() > trimEndBar.getProgress() - minGap) {
            trimStartBar.setProgress(Math.max(0, trimEndBar.getProgress() - minGap));
        }
        if (changed == trimEndBar
                && trimEndBar.getProgress() < trimStartBar.getProgress() + minGap) {
            trimEndBar.setProgress(Math.min(1000, trimStartBar.getProgress() + minGap));
        }
        int[] trim = currentTrimFrames();
        waveform.setTrim(trim[0] / (float) pcm.length, trim[1] / (float) pcm.length);
        if (playPosFrames < trim[0] || playPosFrames >= trim[1]) {
            seekTo(trim[0]);
        }
        updateTrimLabel();
        updateTimeLabel();
    }

    private void updateTrimLabel() {
        if (pcm == null) {
            trimLabel.setText("");
            return;
        }
        int[] trim = currentTrimFrames();
        trimLabel.setText("範囲 " + WaveMath.formatTime(trim[0] / (double) SAMPLE_RATE)
                + " 〜 " + WaveMath.formatTime(trim[1] / (double) SAMPLE_RATE)
                + "（" + WaveMath.formatTime((trim[1] - trim[0]) / (double) SAMPLE_RATE)
                + "）");
    }

    private void updateTimeLabel() {
        if (recording) return;
        if (pcm == null) {
            timeLabel.setText("0:00 / 0:00");
            return;
        }
        int[] trim = currentTrimFrames();
        double pos = Math.max(0, playPosFrames - trim[0]) / (double) SAMPLE_RATE;
        double total = (trim[1] - trim[0]) / (double) SAMPLE_RATE;
        timeLabel.setText(WaveMath.formatTime(pos) + " / " + WaveMath.formatTime(total));
    }

    private void onPlayButton() {
        if (pcm == null) return;
        if (playing) {
            pausePlayback();
        } else {
            startPlayback();
        }
        updateControls();
    }

    private void ensureAudioTrack() {
        if (audioTrack != null) return;
        int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        audioTrack = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(Math.max(minBuffer * 2, SAMPLE_RATE))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
    }

    private void startPlayback() {
        int[] trim = currentTrimFrames();
        if (playPosFrames < trim[0] || playPosFrames >= trim[1] - 1) {
            playPosFrames = trim[0];
        }
        ensureAudioTrack();
        playing = true;
        writerPosFrames = playPosFrames;
        headBasePosition = audioTrack.getPlaybackHeadPosition();
        headBaseFrames = playPosFrames;
        audioTrack.play();
        statusLabel.setText("再生中…");
        playThread = new Thread(() -> {
            short[] chunk = new short[2048];
            while (playing && pcm != null) {
                int[] t = currentTrimFrames();
                int remaining = t[1] - writerPosFrames;
                if (remaining <= 0) break;
                int n = Math.min(chunk.length, remaining);
                System.arraycopy(pcm, writerPosFrames, chunk, 0, n);
                int written = audioTrack.write(chunk, 0, n);
                if (written > 0) {
                    writerPosFrames += written;
                } else if (written < 0) {
                    break;
                }
            }
        }, "player");
        playThread.start();
        handler.post(playheadUpdater);
    }

    private final Runnable playheadUpdater = new Runnable() {
        @Override
        public void run() {
            if (!playing || pcm == null || audioTrack == null) return;
            int[] trim = currentTrimFrames();
            int head = audioTrack.getPlaybackHeadPosition();
            int audible = headBaseFrames + Math.max(0, head - headBasePosition);
            playPosFrames = WaveMath.clamp(audible, trim[0], trim[1]);
            waveform.setPlayFraction(playPosFrames / (float) pcm.length);
            updateTimeLabel();
            boolean writerDone = writerPosFrames >= trim[1];
            if (writerDone && audible >= trim[1] - SAMPLE_RATE / 20) {
                // Reached the end: stop and rewind to trim start.
                pausePlayback();
                playPosFrames = trim[0];
                waveform.setPlayFraction(playPosFrames / (float) pcm.length);
                updateTimeLabel();
                statusLabel.setText("再生終了");
                updateControls();
                return;
            }
            handler.postDelayed(this, 50);
        }
    };

    private void pausePlayback() {
        playing = false;
        handler.removeCallbacks(playheadUpdater);
        if (audioTrack != null) {
            try {
                audioTrack.pause();
                audioTrack.flush();
            } catch (Exception ignored) {}
        }
        if (playThread != null) {
            try { playThread.join(500); } catch (InterruptedException ignored) {}
            playThread = null;
        }
        if (pcm != null) {
            waveform.setPlayFraction(playPosFrames / (float) pcm.length);
            updateTimeLabel();
        }
    }

    private void stopPlayback() {
        boolean wasPlaying = playing;
        pausePlayback();
        if (audioTrack != null) {
            try { audioTrack.stop(); } catch (Exception ignored) {}
            audioTrack.release();
            audioTrack = null;
        }
        if (wasPlaying) updateControls();
    }

    private void seekTo(int frame) {
        if (pcm == null) return;
        boolean wasPlaying = playing;
        if (wasPlaying) pausePlayback();
        playPosFrames = frame;
        waveform.setPlayFraction(playPosFrames / (float) pcm.length);
        updateTimeLabel();
        if (wasPlaying) startPlayback();
    }

    // ---------------------------------------------------------------- import

    private void onImportButton() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        startActivityForResult(intent, REQ_IMPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        String displayName = queryDisplayName(uri);
        statusLabel.setText("取り込み中…");
        importButton.setEnabled(false);
        new Thread(() -> {
            try {
                short[] decoded = AudioImporter.decode(this, uri);
                handler.post(() -> {
                    sourceName = stripExtension(displayName);
                    if (titleInput.getText().toString().trim().isEmpty()
                            && !sourceName.isEmpty()) {
                        titleInput.setText(sourceName);
                    }
                    setLoadedAudio(decoded, "取り込み完了。トリミングして書き出そう");
                });
            } catch (Exception e) {
                handler.post(() -> {
                    statusLabel.setText("取り込みに失敗しました");
                    toast("取り込み失敗: " + e.getMessage());
                    updateControls();
                });
            }
        }, "importer").start();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null) return name;
            }
        } catch (Exception ignored) {}
        return "";
    }

    private String stripExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // ---------------------------------------------------------------- export

    private void onExportButton() {
        if (pcm == null || exporting) return;
        stopPlayback();
        int[] trim = currentTrimFrames();
        int width, height;
        int checked = aspectGroup.getCheckedRadioButtonId();
        if (checked == 101) { width = 1080; height = 1080; }
        else if (checked == 102) { width = 1920; height = 1080; }
        else { width = 1080; height = 1920; }
        String title = titleInput.getText().toString().trim();
        short[] audio = pcm;
        int start = trim[0], end = trim[1];

        exporting = true;
        exportCancelled.set(false);
        exportProgress.setVisibility(View.VISIBLE);
        exportProgress.setProgress(0);
        cancelExportButton.setVisibility(View.VISIBLE);
        statusLabel.setText("書き出し中…");
        updateControls();

        new Thread(() -> {
            File tmp = new File(getCacheDir(), "waveform-export.mp4");
            try {
                VideoExporter.export(audio, SAMPLE_RATE, start, end, title,
                        width, height, tmp,
                        fraction -> handler.post(() ->
                                exportProgress.setProgress(Math.round(fraction * 1000))),
                        exportCancelled);
                String base = title.isEmpty() ? "waveform_" + timestamp()
                        : sanitizeFileName(title);
                Uri saved = saveToMediaStore(tmp, base + ".mp4", "video/mp4",
                        Environment.DIRECTORY_MOVIES + "/WaveformRecorder", true);
                handler.post(() -> {
                    exporting = false;
                    lastVideoUri = saved;
                    exportProgress.setVisibility(View.GONE);
                    cancelExportButton.setVisibility(View.GONE);
                    statusLabel.setText("書き出し完了！ Movies/WaveformRecorder に保存しました");
                    toast("動画を保存しました");
                    updateControls();
                });
            } catch (VideoExporter.CancelledException e) {
                handler.post(() -> finishExportUi("書き出しをキャンセルしました"));
            } catch (Exception e) {
                handler.post(() -> {
                    finishExportUi("書き出しに失敗しました");
                    toast("書き出し失敗: " + e.getMessage());
                });
            }
        }, "exporter").start();
    }

    private void finishExportUi(String status) {
        exporting = false;
        exportProgress.setVisibility(View.GONE);
        cancelExportButton.setVisibility(View.GONE);
        statusLabel.setText(status);
        updateControls();
    }

    // ------------------------------------------------------------ save/share

    private void saveWav(boolean shareAfter) {
        if (pcm == null) return;
        int[] trim = currentTrimFrames();
        String base = titleInput.getText().toString().trim();
        if (base.isEmpty()) base = sourceName.isEmpty()
                ? "waveform_" + timestamp() : sourceName;
        String fileName = sanitizeFileName(base) + ".wav";
        short[] audio = pcm;
        int start = trim[0], end = trim[1];
        new Thread(() -> {
            try {
                File tmp = new File(getCacheDir(), "waveform-export.wav");
                writeWav(tmp, audio, start, end);
                Uri saved = saveToMediaStore(tmp, fileName, "audio/wav",
                        Environment.DIRECTORY_MUSIC + "/WaveformRecorder", false);
                handler.post(() -> {
                    lastWavUri = saved;
                    statusLabel.setText("WAVを Music/WaveformRecorder に保存しました");
                    toast("WAVを保存しました");
                    updateControls();
                    if (shareAfter) shareUri(saved, "audio/wav");
                });
            } catch (Exception e) {
                handler.post(() -> toast("WAV保存失敗: " + e.getMessage()));
            }
        }, "wav-saver").start();
    }

    /**
     * Copy a file into MediaStore (Movies/… or Music/…) and return its
     * content Uri, which can be shared to Instagram etc. On Android 9 and
     * below, writes to the public directory and registers it instead.
     */
    private Uri saveToMediaStore(File source, String displayName, String mimeType,
                                 String relativePath, boolean isVideo) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = isVideo
                    ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri uri = getContentResolver().insert(collection, values);
            if (uri == null) throw new IOException("MediaStoreへの登録に失敗しました");
            try (OutputStream out = getContentResolver().openOutputStream(uri);
                 FileInputStream in = new FileInputStream(source)) {
                if (out == null) throw new IOException("保存先を開けませんでした");
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, values, null, null);
            return uri;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    isVideo ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC),
                    "WaveformRecorder");
            if (!dir.exists()) dir.mkdirs();
            File dest = new File(dir, displayName);
            try (OutputStream out = new FileOutputStream(dest);
                 FileInputStream in = new FileInputStream(source)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            }
            MediaScannerConnection.scanFile(this,
                    new String[]{dest.getAbsolutePath()},
                    new String[]{mimeType}, null);
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DATA, dest.getAbsolutePath());
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            Uri collection = isVideo
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            Uri uri = getContentResolver().insert(collection, values);
            if (uri == null) throw new IOException("MediaStoreへの登録に失敗しました");
            return uri;
        }
    }

    private void shareUri(Uri uri, String mimeType) {
        if (uri == null) {
            toast("先に書き出してください");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mimeType);
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        String title = titleInput.getText().toString().trim();
        if (!title.isEmpty()) intent.putExtra(Intent.EXTRA_TEXT, title);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "共有"));
    }

    // ------------------------------------------------------------------ misc

    static void writeWav(File file, short[] pcm, int startFrame, int endFrame)
            throws IOException {
        int frames = Math.max(0, endFrame - startFrame);
        int dataSize = frames * 2;
        try (BufferedOutputStream out = new BufferedOutputStream(
                new FileOutputStream(file))) {
            writeAscii(out, "RIFF");
            writeIntLE(out, 36 + dataSize);
            writeAscii(out, "WAVE");
            writeAscii(out, "fmt ");
            writeIntLE(out, 16);
            writeShortLE(out, 1);               // PCM
            writeShortLE(out, 1);               // mono
            writeIntLE(out, SAMPLE_RATE);
            writeIntLE(out, SAMPLE_RATE * 2);   // byte rate
            writeShortLE(out, 2);               // block align
            writeShortLE(out, 16);              // bits per sample
            writeAscii(out, "data");
            writeIntLE(out, dataSize);
            byte[] buffer = new byte[8192];
            int pos = 0;
            for (int i = startFrame; i < endFrame; i++) {
                short s = pcm[i];
                buffer[pos++] = (byte) (s & 0xff);
                buffer[pos++] = (byte) ((s >> 8) & 0xff);
                if (pos == buffer.length) {
                    out.write(buffer);
                    pos = 0;
                }
            }
            if (pos > 0) out.write(buffer, 0, pos);
        }
    }

    private static void writeAscii(OutputStream out, String text) throws IOException {
        for (int i = 0; i < text.length(); i++) out.write(text.charAt(i));
    }

    private static void writeIntLE(OutputStream out, int value) throws IOException {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 24) & 0xff);
    }

    private static void writeShortLE(OutputStream out, int value) throws IOException {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
    }

    private String sanitizeFileName(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim();
        if (cleaned.isEmpty()) cleaned = "waveform_" + timestamp();
        if (cleaned.length() > 60) cleaned = cleaned.substring(0, 60);
        return cleaned;
    }

    private String timestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
