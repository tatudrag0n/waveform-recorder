package com.mct.waverec;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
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
import android.provider.Settings;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.ScrollingMovementMethod;
import android.view.inputmethod.InputMethodManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * utAIte WR-25 — one-screen gadget studio: record, layer,
 * edit (HanautAI-derived pitch correction / harmony), mix
 * (auto-mix, de-esser, saturation, doubler, space, loudness master)
 * and export waveform or scrolling-track video, all without
 * scrolling. Pure Java, no external dependencies, MCP for AI agents
 * (off by default; remote relay URL or LAN, token authenticated).
 */
public class MainActivity extends Activity {

    private static final int SAMPLE_RATE = 48_000;
    private static final int MAX_FRAMES = SAMPLE_RATE * 60 * 30; // 30 min cap
    private static final int MAX_TRACKS = 4;
    private static final int REQ_RECORD = 1;
    private static final int REQ_IMPORT = 2;
    private static final int REQ_HANDOFF_IMPORT = 3;
    private static final int REQ_REFERENCE_IMPORT = 4;
    private static final int REQ_FLOW_BG_IMAGE = 11;
    private static final int REQ_FLOW_CHARACTER = 12;
    private static final int REQ_FLOW_MOUTH = 13;
    private static final String PREFS = "waverec";
    private static final String PREF_THEME = "theme_index";
    private static final String PREF_THEME_BASE = "theme_base_index";
    private static final String PREF_THEME_ACCENT = "theme_accent_index";
    private static final String PREF_LAST_PROJECT = "last_project_id";
    private static final String PREF_LEGACY_MIGRATED = "legacy_migrated";
    private static final String PREF_BG_EFFECT = "bg_effect";
    private static final String PREF_LOOP_DEFAULT = "loop_default";
    private static final String PREF_NORMALIZE_DEFAULT = "normalize_default";
    private static final String PREF_AUTOSAVE = "autosave";
    private static final String PREF_BUFFER = "buffer_size";
    private static final String PREF_COUNTIN_DEFAULT = "countin_default";
    private static final String PREF_ASPECT_DEFAULT = "aspect_default";
    private static final String PREF_AUDIO_FMT_DEFAULT = "audio_fmt_default";
    private static final String PREF_VIDEO_FMT_DEFAULT = "video_fmt_default";
    private static final String PREF_USER_PRESETS = "user_presets";
    private static final String PREF_MCP_ENABLED = "mcp_enabled";
    private static final String PREF_MCP_REMOTE_ENABLED =
            "mcp_remote_enabled";
    private static final String PREF_MCP_REMOTE_ID = "mcp_remote_id";
    private static final String PREF_MCP_REMOTE_TOKEN =
            "mcp_remote_token";
    private static final String PREF_MCP_TOKEN = "mcp_token";
    private static final String PREF_TAB = "current_tab";
    private static final int TAB_RECORD = 0;
    private static final int TAB_MIX = 1;
    private static final int TAB_EXPORT = 2;
    private static final int TAB_HISTORY = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());

    // ---- persistent-ish state (survives UI rebuild on theme change) ----
    private final List<Mixer.Track> tracks = new ArrayList<>();
    private int selectedTrack = -1;
    private final Mixer.Master master = new Mixer.Master();
    private int themeBaseIndex = Themes.BASE_WHITE;
    private int themeAccentIndex = Themes.ACCENT_PURPLE;
    private Themes.Theme composedTheme;
    private String titleText = "";
    private volatile int trimStartPermille = 0;
    private volatile int trimEndPermille = 1000;
    private int aspectId = 100;
    private String audioFormatId = "wav";
    private String videoFormatId = "mp4";
    private boolean countIn = true;
    private boolean bgEffect = false;
    private volatile boolean loopPlayback = false;
    private boolean autosaveEnabled = true;
    private int bufferSizeIndex = 1; // 0 small / 1 standard / 2 large
    private final LiveMixer liveMixer = new LiveMixer(SAMPLE_RATE);
    private volatile double liveNormGain = 1.0;
    private volatile java.util.List<Mixer.Track> playbackSnapshot =
            new ArrayList<>();
    private volatile boolean writerDone = false;
    private long cumulativeWritten = 0;
    private final java.util.ArrayDeque<long[]> playSegments =
            new java.util.ArrayDeque<>();
    private Button loopButton;
    private Button mixPlayButton;
    private Button mixLoopButton;
    private TextView mixTimeLabel;
    private TextView mixStatusLabel;
    private WaveformView mixWaveform;
    private int currentTab = TAB_RECORD;
    private final View[] tabPages = new View[4];
    private final Button[] tabButtons = new Button[4];
    private View recordDot;
    private View exportDot;
    private View settingsPage;
    private View overlayPage;
    private TextView overlayTitle;
    private LinearLayout overlayContainer;
    private LinearLayout editPanelLayout;
    private Button trackEditorButton;
    private LinearLayout detailPanelLayout;
    private LinearLayout detailContainer;
    private LinearLayout exportPanelLayout;
    private LinearLayout projectPanelLayout;
    private Button detailTrackKey;
    private int editorPage = 0;
    private LinearLayout editorPageContainer;
    private Button detailMasterKey;
    private Button detailEditKey;
    private boolean overlayOpen = false;
    // Which panel is open ("" = none): export / project / detail0 /
    // detail1 / settings. Panel keys toggle: pressing the key of the
    // open panel closes it.
    private String openPanel = "";
    private Button exportKeyRef;
    private Button projectKeyRef;
    private Button settingsKeyRef;
    private Button masterKeyRef;
    private String videoStyle = UtaiteFlow.STYLE_CHARACTER; // 6スタイルid（旧waveform/tracks含む）
    // 歌ってみたフロー (v2.13.0)
    private final UtaiteFlow.Settings flow = new UtaiteFlow.Settings();
    private boolean flowOpen = false;
    private boolean flowCharacterMode = false;
    private int flowVideoPage = 0; // 0見た目 1設定・書き出し
    private boolean flowImportAccompaniment = false;
    private boolean flowFinishing = false;
    private UtaiteFlow.Snapshot flowUndoSnapshot;
    private String flowFinishSummary = "";
    private List<PitchEdit.Blob> flowVocalBlobs;
    private Mixer.Track flowBlobsTrack;
    private Bitmap flowBgBitmap;
    private Bitmap flowCharacterBitmap;
    // 背景透過 (v2.15.1): 透過前の元画像と、比較表示の状態。
    private Bitmap flowCharacterOriginal;
    private boolean characterBgRemoved;
    private boolean characterShowOriginal;
    private final List<Bitmap> flowMouthBitmaps = new ArrayList<>();
    private boolean flowImagesDirty = false;
    private Uri lastThumbnailUri = null;
    private Button flowKeyRef;
    private Button flowRecordButton;
    private Button flowFinishButton;
    private Button flowExportButton;
    private ProgressBar flowExportProgress;
    private ImageView flowPreviewView;
    private TextView flowStatusLabel;
    // YouTubeカラオケ (v2.14.0): URL貼り付けと埋め込みプレーヤー。
    // 動画探しはYouTube検索ページをブラウザで開く（APIキー不使用）。
    private String ytUrlInput = "";
    private String ytUrlMessage = "";
    private WebView ytWebView;
    private String ytLoadedVideoId = "";
    private String ytPlayerError = "";
    /** 次の録音開始でプレーヤーを頭出し再生する（歌うステップ）。 */
    private boolean ytSyncArmed = false;
    // YouTubeアプリ内検索 (v2.15.0)
    private boolean ytSearchOpen = false;
    private WebView ytSearchWebView;
    private String ytSearchMessage = "";
    private boolean ytSearchLoading = false;
    private TextView ytSearchStatusLabel;
    // 文字起こし (v2.15.0)
    private boolean transcribeOpen = false;
    private boolean transcribeBusy = false;
    private String transcribeMessage = "";
    private Transcribe.Result transcribeDraft;
    // 歌詞検索 (v2.15.0): LRCLIB候補と検索画面の一時状態。
    private boolean lyricsSearchOpen = false;
    private String lyricsSearchTrack = "";
    private String lyricsSearchArtist = "";
    private String lyricsSearchMessage = "";
    private boolean lyricsSearching = false;
    private List<Lrclib.Record> lyricsCandidates = new ArrayList<>();
    // 長文編集 (v2.15.1): 0なし 1歌詞 2投稿文。全画面で編集する。
    private int textEditorKind = 0;
    private String flowPostDraft = null;
    // Trim mode: pending fractions while handles are being dragged.
    private boolean trimMode = false;
    private int trimBackupStart = 0;
    private int trimBackupEnd = 1000;
    private LinearLayout trimBarLayout;
    private TextView trimRangeLabel;
    private LinearLayout laneAreaLayout;
    private LinearLayout addRowLayout;
    private LinearLayout undoBarLayout;
    private TextView undoLabel;
    private Mixer.Track undoTrack;
    private int undoIndex = -1;
    private int undoSelected = -1;
    private final Runnable undoHideRunnable = () -> {
        if (undoBarLayout != null) undoBarLayout.setVisibility(View.GONE);
        undoTrack = null;
    };
    // Pitch edit state per track (identity-keyed, non-destructive).
    private boolean editMode = false;
    private LinearLayout editBarLayout;
    private TextView editInfoLabel;
    private Button editKeyButton;
    private Button editAbButton;
    private final java.util.Map<Mixer.Track, PitchEdit.Analysis> editAnalyses =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<Mixer.Track, short[]> editOriginals =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<Mixer.Track, short[]> editProcessed =
            new java.util.IdentityHashMap<>();
    private int editKeyRoot = 0;
    private MusicTheory.Scale editScale = MusicTheory.Scale.MAJOR;
    private double editCorrection = 0.75;
    private double editFlexTune = 0.5;
    private LinearLayout editPageFinish;
    private Button editSegFinish;
    private final Button[] editFlexButtons = new Button[3];
    // Record mode: 0 normal / 1 punch-in / 2 loop recording.
    private int recordMode = 0;
    private Button recordModeKeyRef;
    private Takes.LoopRecorder loopRecorder;
    private int punchStartFrame = 0;
    private Mixer.Track recordTargetTrack;
    private double projectBpm = 120;
    private Automation.Param automationParam = Automation.Param.VOLUME_DB;
    private final java.util.Map<Mixer.Track, short[]> cleanupOriginals =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<Mixer.Track, short[]> cleanupProcessed =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<Mixer.Track, Cleanup.Settings> cleanupSettings =
            new java.util.IdentityHashMap<>();
    private boolean editAnalyzing = false;
    private View topBarLayout;
    private View transportLayout;
    private View timeRowLayout;
    private PitchEdit.Blob selectedBlob;
    private int editPage = 0; // 0 = correction, 1 = selected note
    private LinearLayout editPageCorrect;
    private LinearLayout editPageNote;
    private Button editSegCorrect;
    private Button editSegNote;
    private TextView editReadout;
    private Button editPlayButton;
    private Button editFollowButton;
    private Button editLoopButton;
    private Button editMuteButton;
    private final Button[] editStrengthButtons = new Button[3];
    /** Undo snapshots: blob copies + processed PCM before each edit. */
    private static final class EditSnapshot {
        java.util.List<PitchEdit.Blob> blobs;
        short[] processed;
        boolean applied;
    }
    private final java.util.ArrayDeque<EditSnapshot> editUndoStack =
            new java.util.ArrayDeque<>();
    private volatile boolean editRangeActive = false;
    private volatile boolean editRangeLoop = false;
    private volatile int editRangeStartFrame = 0;
    private volatile int editRangeEndFrame = 0;
    private int plateTapCount = 0;
    private long plateTapMs = 0;
    private View tabIndicator;
    private View tabStrip;
    private ObjectAnimator recordDotPulse;
    private boolean settingsOpen = false;
    private CheckBox countInBoxRef;
    private CheckBox normalizeBoxRef;
    private CheckBox bgEffectBoxRef;
    private java.util.List<Presets.Preset> userPresets = new ArrayList<>();

    // Project state (v2.1)
    private String currentProjectId = null;
    private String currentProjectName = "";
    private long currentProjectCreatedAtMs = 0;
    private volatile boolean dirty = false;
    private boolean loadingProject = false;
    private int saveGeneration = 0;
    private final Object saveLock = new Object();
    private boolean librarySortByName = false;
    private String libraryQuery = "";
    private TextView projectLabel;
    private LinearLayout libraryLayout;
    private TextView libraryHeader;
    private TextView autosaveStateLabel;

    // Mixdown state (stereo interleaved PCM16)
    private short[] mixPcm = null;
    private volatile boolean mixStale = false;
    private int mixFrames = 0;
    private volatile boolean rendering = false;
    private final AtomicBoolean renderQueued = new AtomicBoolean(false);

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
    private LinearLayout trackListLayout;
    private LinearLayout trackEditorLayout;
    private EditText titleInput;
    private Button exportButton;
    private Button cancelExportButton;
    private ProgressBar exportProgress;
    private Button shareVideoButton;
    private Button saveAudioButton;
    private Button shareAudioButton;
    private ObjectAnimator recordPulse;
    private TextView pitchNoteLabel;
    private TextView pitchDetailLabel;
    private PitchViews.CentsMeter centsMeter;
    private LinearLayout nextStepRow;
    private TextView exportSummaryLabel;
    private Button mixEmptyCta;
    private Button mixRecordButton;
    private long lastPitchUpdateMs = 0;
    // Noise reduction: original PCM kept per track for A/B + undo.
    private final java.util.Map<Mixer.Track, short[]> nrOriginals =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<Mixer.Track, short[]> nrProcessed =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<Mixer.Track, Integer> nrStrength =
            new java.util.IdentityHashMap<>();

    // Recording state
    private AudioRecord audioRecord;
    private Thread recordThread;
    private volatile boolean recording = false;
    private volatile boolean recordPaused = false;
    private AudioImporter.GrowableShorts recordBuffer;
    private volatile float currentLevel = 0f;
    private long lastLiveUpdateMs = 0;
    private AudioTrack overdubTrack;
    private Thread overdubThread;
    private volatile boolean overdubPlaying = false;

    // Playback state (stereo mix)
    private AudioTrack audioTrack;
    private Thread playThread;
    private volatile boolean playing = false;
    private volatile int playPosFrames = 0;
    private volatile int writerPosFrames = 0;
    private int headBasePosition = 0;
    private int headBaseFrames = 0;

    // Export state
    private final AtomicBoolean exportCancelled = new AtomicBoolean(false);
    private volatile boolean exporting = false;
    private Uri lastVideoUri = null;
    private String lastVideoMime = "video/mp4";
    private Uri lastAudioUri = null;
    private String lastAudioMime = "audio/wav";

    private Themes.Theme theme() {
        if (composedTheme == null
                || composedTheme.baseIndex != themeBaseIndex
                || composedTheme.accentIndex != themeAccentIndex) {
            composedTheme = Themes.compose(
                    themeBaseIndex, themeAccentIndex);
        }
        return composedTheme;
    }

    /** Persist base+accent, plus the closest legacy index. */
    private void persistTheme() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt(PREF_THEME_BASE, themeBaseIndex)
                .putInt(PREF_THEME_ACCENT, themeAccentIndex)
                .putInt(PREF_THEME, Themes.legacyIndexFor(
                        themeBaseIndex, themeAccentIndex))
                .apply();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.contains(PREF_THEME_BASE)
                || prefs.contains(PREF_THEME_ACCENT)) {
            themeBaseIndex = Themes.clampBase(
                    prefs.getInt(PREF_THEME_BASE, Themes.BASE_WHITE));
            themeAccentIndex = Themes.clampAccent(
                    prefs.getInt(PREF_THEME_ACCENT, Themes.ACCENT_PURPLE));
        } else {
            // Pre-v2.15.0 fixed colorway -> base + accent.
            int legacy = prefs.getInt(PREF_THEME, 0);
            themeBaseIndex = Themes.legacyBase(legacy);
            themeAccentIndex = Themes.legacyAccent(legacy);
        }
        bgEffect = prefs.getBoolean(PREF_BG_EFFECT, false);
        countIn = prefs.getBoolean(PREF_COUNTIN_DEFAULT, true);
        loopPlayback = prefs.getBoolean(PREF_LOOP_DEFAULT, false);
        master.normalize = prefs.getBoolean(PREF_NORMALIZE_DEFAULT, true);
        autosaveEnabled = prefs.getBoolean(PREF_AUTOSAVE, true);
        bufferSizeIndex = Math.max(0, Math.min(2, prefs.getInt(PREF_BUFFER, 1)));
        aspectId = prefs.getInt(PREF_ASPECT_DEFAULT, 100);
        audioFormatId = prefs.getString(PREF_AUDIO_FMT_DEFAULT, "wav");
        videoFormatId = prefs.getString(PREF_VIDEO_FMT_DEFAULT, "mp4");
        userPresets = Presets.fromJson(prefs.getString(PREF_USER_PRESETS, "[]"));
        currentTab = Math.max(0, Math.min(3, prefs.getInt(PREF_TAB, TAB_RECORD)));
        setContentView(buildUi());
        updateControls();
        restoreOnLaunch();
        initMcp();
    }

    @Override
    public void onBackPressed() {
        if (trimMode) {
            exitTrimMode(false);
            return;
        }
        if (editMode) {
            exitEditMode();
            return;
        }
        if (textEditorKind != 0 && !transcribeOpen
                && !lyricsSearchOpen) {
            textEditorKind = 0;
            refreshFlowPanel();
            return;
        }
        if (transcribeOpen) {
            transcribeOpen = false;
            refreshFlowPanel();
            return;
        }
        if (ytSearchOpen) {
            if (ytSearchWebView != null && ytSearchWebView.canGoBack()) {
                ytSearchWebView.goBack();
            } else {
                closeYtSearch();
            }
            return;
        }
        if (settingsOpen) {
            closeSettings();
            return;
        }
        if (flowCharacterMode) {
            flowCharacterMode = false;
            refreshFlowPanel();
            return;
        }
        if (overlayOpen) {
            closeOverlay();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Flush any pending edit so a kill after this point loses nothing.
        if (dirty && autosaveEnabled) saveCurrentProjectAsync(false, null);
    }

    @Override
    protected void onDestroy() {
        exportCancelled.set(true);
        stopPlayback();
        stopOverdub();
        if (recording) stopRecordingInternal(false);
        destroyYtPlayer();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private TextView tabHeader(String text) {
        TextView header = new TextView(this);
        header.setText(text);
        header.setTextSize(18);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setLetterSpacing(0.06f);
        header.setTextColor(theme().text);
        return header;
    }

    /** Silk-printed micro label on the chassis. */
    private TextView silkLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(10);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setLetterSpacing(0.18f);
        label.setTextColor(theme().muted);
        return label;
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    /**
     * One-screen studio (v2.5.0): no tabs. The work is one flow —
     * record, layer, adjust, export — so there is one LCD, one
     * transport fixed in the thumb zone, track lanes in the middle
     * (empty lanes folded away), and detail/export/project/settings
     * as panels that swap the centre while transport stays put.
     * The LCD flexes: lanes growing shrinks the LCD, never the keys.
     */
    private View buildUi() {
        Themes.Theme t = theme();
        overlayOpen = false;
        mixWaveform = null;
        mixPlayButton = null;
        mixLoopButton = null;
        mixRecordButton = null;
        mixTimeLabel = null;
        mixStatusLabel = null;
        mixEmptyCta = null;
        nextStepRow = null;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(6), dp(16), dp(6));

        // ---- LCD unit (waveform idle/playback, tuner while recording).
        waveform = new WaveformView(this);
        waveform.setTheme(t);
        waveform.setContentDescription("波形表示。タップでシーク");
        waveform.setOnSeekListener(fraction -> {
            if (tracks.isEmpty() || recording) return;
            int[] trim = currentTrimFrames();
            int target = (int) (fraction * timelineFrames());
            target = WaveMath.clamp(target, trim[0], Math.max(trim[0], trim[1] - 1));
            seekTo(target);
        });
        waveform.setOnTrimListener((start, end, finished) -> {
            // Live-update the pending trim; 適用 commits, 取消 restores.
            trimStartPermille = Math.round(start * 1000);
            trimEndPermille = Math.round(end * 1000);
            updateTrimRangeLabel();
            updateTimeLabel();
        });
        waveform.setOnBlobListener(new WaveformView.OnBlobListener() {
            @Override public void onBlobEdited(PitchEdit.Blob blob,
                                               int previousMidi) {
                selectedBlob = blob;
                int next = blob.targetMidi;
                blob.targetMidi = previousMidi;
                pushEditUndo();
                blob.targetMidi = next;
                applyPitchEdit(false);
            }
            @Override public void onBlobSelected(PitchEdit.Blob blob) {
                selectBlob(blob, true);
            }
        });
        // LCD floor: lanes compress before the LCD does (v2.8.0).
        waveform.setMinimumHeight(dp(120));
        root.addView(waveform, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- Display row: time, status, pitch note.
        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        timeRow.setPadding(0, dp(4), 0, 0);
        timeLabel = new TextView(this);
        setTimeText("0:00 / 0:00");
        timeLabel.setTextSize(22);
        timeLabel.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        timeLabel.setTextColor(t.text);
        timeRow.addView(timeLabel);
        statusLabel = new TextView(this);
        setStatusText(tracks.isEmpty() ? "RECで録音開始"
                : "トラック " + tracks.size() + " 本");
        statusLabel.setTextSize(12);
        statusLabel.setTextColor(t.muted);
        statusLabel.setSingleLine(true);
        statusLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusLabel.setGravity(Gravity.END);
        statusLabel.setPadding(dp(10), 0, dp(8), 0);
        timeRow.addView(statusLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pitchNoteLabel = new TextView(this);
        pitchNoteLabel.setText("--");
        pitchNoteLabel.setTextSize(18);
        pitchNoteLabel.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        pitchNoteLabel.setTextColor(t.text);
        pitchNoteLabel.setGravity(Gravity.END);
        timeRow.addView(pitchNoteLabel, new LinearLayout.LayoutParams(
                dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        timeRowLayout = timeRow;
        root.addView(timeRow);
        // Cents meter lives in the detail panel; the LCD tuner is the
        // recording display. Keep the view for pitch updates.
        centsMeter = new PitchViews.CentsMeter(this);
        centsMeter.setTheme(t);
        centsMeter.setVisibility(View.GONE);
        pitchDetailLabel = new TextView(this);
        pitchDetailLabel.setVisibility(View.GONE);

        levelBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        levelBar.setMax(100);
        levelBar.setProgress(0);
        levelBar.setProgressDrawable(segmentMeterBg());
        levelBar.setContentDescription("入力レベル");
        LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(11));
        levelLp.topMargin = dp(3);
        root.addView(levelBar, levelLp);

        // ---- Track lanes (only used lanes + one add key).
        laneAreaLayout = new LinearLayout(this);
        laneAreaLayout.setOrientation(LinearLayout.VERTICAL);
        root.addView(laneAreaLayout);
        trackListLayout = new LinearLayout(this);
        trackListLayout.setOrientation(LinearLayout.VERTICAL);
        trackListLayout.setPadding(0, dp(6), 0, 0);
        laneAreaLayout.addView(trackListLayout);
        LinearLayout addRow = new LinearLayout(this);
        addRowLayout = addRow;
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setPadding(0, dp(6), 0, 0);
        importButton = secondaryButton("＋ トラック追加");
        importButton.setTextSize(14);
        importButton.setSingleLine(true);
        importButton.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        importButton.setContentDescription("トラックを追加。録音または取り込み");
        importButton.setOnClickListener(v -> {
            String[] items = {"録音する", "音声を取り込む（伴奏など）"};
            new AlertDialog.Builder(this)
                    .setTitle("トラック追加")
                    .setItems(items, (d, which) -> {
                        if (which == 0) onRecordButton();
                        else onImportButton();
                    })
                    .show();
        });
        addRow.addView(importButton, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        Button modeButton = secondaryButton(recordModeLabel());
        recordModeKeyRef = modeButton;
        modeButton.setTextSize(12);
        modeButton.setSingleLine(true);
        modeButton.setContentDescription(
                "録音方式を切り替える。通常、パンチイン、ループ録音");
        modeButton.setOnClickListener(v -> cycleRecordMode());
        LinearLayout.LayoutParams modeLp =
                new LinearLayout.LayoutParams(dp(104), dp(48));
        modeLp.leftMargin = dp(8);
        addRow.addView(modeButton, modeLp);
        Button masterButton = secondaryButton("全体");
        masterKeyRef = masterButton;
        masterButton.setTextSize(13);
        masterButton.setSingleLine(true);
        masterButton.setContentDescription("全体の音とトリミングを開く。再度押すと閉じる");
        masterButton.setOnClickListener(v -> toggleDetail(1));
        LinearLayout.LayoutParams masterLp =
                new LinearLayout.LayoutParams(dp(96), dp(48));
        masterLp.leftMargin = dp(8);
        addRow.addView(masterButton, masterLp);
        laneAreaLayout.addView(addRow);
        root.addView(buildTrimBar());
        root.addView(buildEditBar());
        root.addView(buildUndoBar());
        trackEditorLayout = new LinearLayout(this);
        trackEditorLayout.setOrientation(LinearLayout.VERTICAL);
        rebuildTrackUi();

        // ---- Detail panel: track editor / master+trim, centre swap.
        // ---- Detail panel: track editor / master, centre swap.
        editPanelLayout = buildMasterPanel(t);

        detailPanelLayout = new LinearLayout(this);
        detailPanelLayout.setOrientation(LinearLayout.VERTICAL);
        LinearLayout detailSeg = new LinearLayout(this);
        detailSeg.setOrientation(LinearLayout.HORIZONTAL);
        detailSeg.setBackground(Material.channel(t, density(), dp(4)));
        detailSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        detailTrackKey = new Button(this);
        detailTrackKey.setText("トラック");
        detailTrackKey.setTextSize(13);
        detailTrackKey.setAllCaps(false);
        detailTrackKey.setSingleLine(true);
        flatButton(detailTrackKey);
        detailTrackKey.setOnClickListener(v -> showDetail(0));
        addPressMotion(detailTrackKey);
        detailSeg.addView(detailTrackKey, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        detailEditKey = new Button(this);
        detailEditKey.setText("ピッチ編集");
        detailEditKey.setTextSize(13);
        detailEditKey.setAllCaps(false);
        detailEditKey.setSingleLine(true);
        flatButton(detailEditKey);
        detailEditKey.setContentDescription("ピッチ編集を開く");
        detailEditKey.setOnClickListener(v -> enterEditMode());
        addPressMotion(detailEditKey);
        detailSeg.addView(detailEditKey, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        detailMasterKey = new Button(this);
        detailMasterKey.setText("全体");
        detailMasterKey.setTextSize(13);
        detailMasterKey.setAllCaps(false);
        detailMasterKey.setSingleLine(true);
        flatButton(detailMasterKey);
        detailMasterKey.setOnClickListener(v -> showDetail(1));
        addPressMotion(detailMasterKey);
        detailSeg.addView(detailMasterKey, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        detailPanelLayout.addView(detailSeg);
        detailContainer = new LinearLayout(this);
        detailContainer.setOrientation(LinearLayout.VERTICAL);
        detailPanelLayout.addView(detailContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- Export sheet. Height budget (v2.8.0): summary card,
        // four compact option rows, one reason line, then the
        // secondary share row and the primary export key anchored
        // at the panel bottom via the spacer. The primary key can
        // never fall off-screen again.
        exportPanelLayout = new LinearLayout(this);
        exportPanelLayout.setOrientation(LinearLayout.VERTICAL);
        LinearLayout summaryCard = new LinearLayout(this);
        summaryCard.setOrientation(LinearLayout.VERTICAL);
        summaryCard.setBackground(inputBg());
        summaryCard.setPadding(dp(14), dp(8), dp(14), dp(8));
        TextView summaryTitle = new TextView(this);
        summaryTitle.setText("書き出す内容");
        summaryTitle.setTextSize(13);
        summaryTitle.setTypeface(Typeface.DEFAULT_BOLD);
        summaryTitle.setTextColor(t.text);
        summaryCard.addView(summaryTitle);
        exportSummaryLabel = new TextView(this);
        exportSummaryLabel.setTextSize(14);
        exportSummaryLabel.setTypeface(Typeface.DEFAULT_BOLD);
        exportSummaryLabel.setTextColor(t.text);
        exportSummaryLabel.setSingleLine(true);
        exportSummaryLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        summaryCard.addView(exportSummaryLabel);
        LinearLayout.LayoutParams summaryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
        summaryLp.bottomMargin = dp(6);
        exportPanelLayout.addView(summaryCard, summaryLp);
        RadioGroup aspectGroup = new RadioGroup(this);
        aspectGroup.setOrientation(RadioGroup.HORIZONTAL);
        aspectGroup.addView(aspectRadio("9:16 リール", 100));
        aspectGroup.addView(aspectRadio("1:1 正方形", 101));
        aspectGroup.addView(aspectRadio("16:9 横", 102));
        aspectGroup.check(aspectId);
        aspectGroup.setOnCheckedChangeListener((g, id) -> {
            aspectId = id;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt(PREF_ASPECT_DEFAULT, id).apply();
            markDirty();
            updateControls();
        });
        exportPanelLayout.addView(exportOptionRow("動画サイズ", aspectGroup));
        exportPanelLayout.addView(exportOptionRow("動画形式", videoFormatGroup()));
        exportPanelLayout.addView(exportOptionRow("音声形式", audioFormatGroup()));
        TextView formatReason = reasonLabel(
                "⊘はこの端末にエンコーダがなく書き出せません");
        formatReason.setPadding(dp(84), 0, 0, 0);
        exportPanelLayout.addView(formatReason, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
        LinearLayout extraExportRow = new LinearLayout(this);
        extraExportRow.setOrientation(LinearLayout.HORIZONTAL);
        Button stemsButton = secondaryButton("トラック別");
        stemsButton.setTextSize(13);
        stemsButton.setSingleLine(true);
        stemsButton.setContentDescription("トラックごとに分けて書き出す");
        stemsButton.setOnClickListener(v -> exportStems());
        extraExportRow.addView(stemsButton, weightedLp48(0));
        Button midiButton = secondaryButton("MIDI書き出し");
        midiButton.setTextSize(13);
        midiButton.setSingleLine(true);
        midiButton.setContentDescription("選択トラックの音符をMIDIにする");
        midiButton.setOnClickListener(v -> exportMidi());
        extraExportRow.addView(midiButton, weightedLp48(dp(8)));
        Button normalizedButton = secondaryButton("音量そろえ");
        normalizedButton.setTextSize(13);
        normalizedButton.setSingleLine(true);
        normalizedButton.setContentDescription(
                "ラウドネスを目標値にそろえて音声を書き出す");
        normalizedButton.setOnClickListener(v -> exportNormalizedAudio());
        extraExportRow.addView(normalizedButton, weightedLp48(dp(8)));
        exportPanelLayout.addView(extraExportRow);
        View exportSpacer = new View(this);
        exportPanelLayout.addView(exportSpacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        exportProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        exportProgress.setMax(1000);
        exportProgress.setProgressDrawable(grooveBg(t.text, dp(6)));
        exportProgress.setVisibility(View.GONE);
        progressRow.addView(exportProgress, new LinearLayout.LayoutParams(
                0, dp(12), 1f));
        cancelExportButton = secondaryButton("キャンセル");
        cancelExportButton.setTextSize(13);
        cancelExportButton.setVisibility(View.GONE);
        cancelExportButton.setOnClickListener(v -> exportCancelled.set(true));
        LinearLayout.LayoutParams cancelLp =
                new LinearLayout.LayoutParams(dp(118), dp(48));
        cancelLp.leftMargin = dp(8);
        progressRow.addView(cancelExportButton, cancelLp);
        exportPanelLayout.addView(progressRow);
        LinearLayout shareRow = new LinearLayout(this);
        shareRow.setOrientation(LinearLayout.HORIZONTAL);
        shareRow.setPadding(0, dp(6), 0, 0);
        shareVideoButton = secondaryButton("動画を共有");
        shareVideoButton.setTextSize(13);
        shareVideoButton.setSingleLine(true);
        shareVideoButton.setOnClickListener(v -> shareUri(lastVideoUri, lastVideoMime));
        shareRow.addView(shareVideoButton, weightedLp48(0));
        saveAudioButton = secondaryButton("音声保存");
        saveAudioButton.setTextSize(13);
        saveAudioButton.setSingleLine(true);
        saveAudioButton.setOnClickListener(v -> saveAudio(false));
        shareRow.addView(saveAudioButton, weightedLp48(dp(8)));
        shareAudioButton = secondaryButton("音声共有");
        shareAudioButton.setTextSize(13);
        shareAudioButton.setSingleLine(true);
        shareAudioButton.setOnClickListener(v -> saveAudio(true));
        shareRow.addView(shareAudioButton, weightedLp48(dp(8)));
        exportPanelLayout.addView(shareRow);
        exportButton = primaryButton("動画を書き出す");
        exportButton.setTextSize(17);
        exportButton.setSingleLine(true);
        exportButton.setOnClickListener(v -> onExportVideoButton());
        LinearLayout.LayoutParams exportLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60));
        exportLp.topMargin = dp(8);
        exportPanelLayout.addView(exportButton, exportLp);

        // ---- Project panel: actions + history list (internal scroll).
        // Duplicate lives on each project row only; the top row is
        // new / save-as / save-now, with the autosave state stated.
        projectPanelLayout = new LinearLayout(this);
        projectPanelLayout.setOrientation(LinearLayout.VERTICAL);
        LinearLayout projectActions = new LinearLayout(this);
        projectActions.setOrientation(LinearLayout.HORIZONTAL);
        String[] actionLabels = {"新規", "別名で保存", "今すぐ保存"};
        for (int i = 0; i < actionLabels.length; i++) {
            final int which = i;
            Button action = secondaryButton(actionLabels[i]);
            action.setTextSize(13);
            action.setSingleLine(true);
            action.setOnClickListener(v -> {
                if (which == 0) onNewProject();
                else if (which == 1) onSaveAsButton();
                else onSaveButton();
            });
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    0, dp(48), 1f);
            if (i > 0) alp.leftMargin = dp(6);
            projectActions.addView(action, alp);
        }
        projectPanelLayout.addView(projectActions);
        LinearLayout handoffRow = new LinearLayout(this);
        handoffRow.setOrientation(LinearLayout.HORIZONTAL);
        handoffRow.setPadding(0, dp(6), 0, 0);
        Button handoffExport = secondaryButton("受け渡し書き出し");
        handoffExport.setTextSize(13);
        handoffExport.setSingleLine(true);
        handoffExport.setContentDescription(
                "HanautAIと受け渡しできる形式で書き出す");
        handoffExport.setOnClickListener(v -> exportHandoff());
        handoffRow.addView(handoffExport, weightedLp48(0));
        Button handoffImport = secondaryButton("受け渡し読み込み");
        handoffImport.setTextSize(13);
        handoffImport.setSingleLine(true);
        handoffImport.setContentDescription(
                "受け渡し形式のプロジェクトを読み込む");
        handoffImport.setOnClickListener(v -> importHandoff());
        handoffRow.addView(handoffImport, weightedLp48(dp(8)));
        projectPanelLayout.addView(handoffRow);
        autosaveStateLabel = new TextView(this);
        autosaveStateLabel.setTextSize(12);
        autosaveStateLabel.setTextColor(t.muted);
        autosaveStateLabel.setSingleLine(true);
        autosaveStateLabel.setPadding(0, dp(6), 0, 0);
        projectPanelLayout.addView(autosaveStateLabel);
        LinearLayout libraryTools = new LinearLayout(this);
        libraryTools.setOrientation(LinearLayout.HORIZONTAL);
        libraryTools.setGravity(Gravity.CENTER_VERTICAL);
        libraryTools.setPadding(0, dp(6), 0, 0);
        EditText searchInput = new EditText(this);
        searchInput.setHint("プロジェクトを検索");
        searchInput.setSingleLine(true);
        searchInput.setText(libraryQuery);
        searchInput.setTextSize(14);
        searchInput.setTextColor(t.text);
        searchInput.setHintTextColor(t.muted);
        searchInput.setBackground(inputBg());
        searchInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                libraryQuery = s.toString();
                rebuildLibrary();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        libraryTools.addView(searchInput, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button sortButton = secondaryButton(librarySortByName ? "名前順" : "更新順");
        sortButton.setTextSize(13);
        sortButton.setSingleLine(true);
        sortButton.setOnClickListener(v -> {
            librarySortByName = !librarySortByName;
            sortButton.setText(librarySortByName ? "名前順" : "更新順");
            rebuildLibrary();
        });
        LinearLayout.LayoutParams sortLp = new LinearLayout.LayoutParams(dp(92), dp(48));
        sortLp.leftMargin = dp(8);
        libraryTools.addView(sortButton, sortLp);
        projectPanelLayout.addView(libraryTools);
        libraryHeader = silkLabel("プロジェクト");
        libraryHeader.setPadding(0, dp(8), 0, dp(6));
        projectPanelLayout.addView(libraryHeader);
        ScrollView libraryScroll = new ScrollView(this);
        libraryScroll.setFillViewport(true);
        libraryLayout = new LinearLayout(this);
        libraryLayout.setOrientation(LinearLayout.VERTICAL);
        libraryScroll.addView(libraryLayout, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        projectPanelLayout.addView(libraryScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        rebuildLibrary();

        if (mixPcm != null) refreshWaveformForMix();
        updateLoopButton();

        // Settings panel: one fixed screen, no scrolling.
        LinearLayout settingsRoot = new LinearLayout(this);
        settingsRoot.setOrientation(LinearLayout.VERTICAL);
        settingsRoot.setBackground(Material.faceplate(t, density(), dp(4)));
        settingsRoot.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout settingsHeader = new LinearLayout(this);
        settingsHeader.setOrientation(LinearLayout.HORIZONTAL);
        settingsHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView settingsTitle = tabHeader("設定");
        settingsHeader.addView(settingsTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsSegBasic = secondaryButton("基本");
        settingsSegBasic.setTextSize(13);
        settingsSegBasic.setSingleLine(true);
        settingsSegBasic.setOnClickListener(v -> showSettingsPage(0));
        LinearLayout.LayoutParams segLp =
                new LinearLayout.LayoutParams(dp(72), dp(48));
        segLp.rightMargin = dp(6);
        settingsHeader.addView(settingsSegBasic, segLp);
        settingsSegMcp = secondaryButton("AI連携");
        settingsSegMcp.setTextSize(13);
        settingsSegMcp.setSingleLine(true);
        settingsSegMcp.setContentDescription("AI連携（MCP接続）の設定");
        settingsSegMcp.setOnClickListener(v -> showSettingsPage(1));
        LinearLayout.LayoutParams segLp2 =
                new LinearLayout.LayoutParams(dp(84), dp(48));
        segLp2.rightMargin = dp(8);
        settingsHeader.addView(settingsSegMcp, segLp2);
        Button closeSettingsButton = secondaryButton("✕ 閉じる");
        closeSettingsButton.setTextSize(13);
        closeSettingsButton.setSingleLine(true);
        closeSettingsButton.setOnClickListener(v -> closeSettings());
        settingsHeader.addView(closeSettingsButton,
                new LinearLayout.LayoutParams(dp(104), dp(48)));
        settingsRoot.addView(settingsHeader);
        buildSettingsSection(settingsRoot);
        settingsPage = settingsRoot;
        settingsPage.setVisibility(settingsOpen ? View.VISIBLE : View.GONE);

        // Overlay panel swaps the centre; transport stays fixed below.
        LinearLayout overlayRoot = new LinearLayout(this);
        overlayRoot.setOrientation(LinearLayout.VERTICAL);
        overlayRoot.setBackground(Material.faceplate(t, density(), dp(4)));
        overlayRoot.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout overlayHeader = new LinearLayout(this);
        overlayHeader.setOrientation(LinearLayout.HORIZONTAL);
        overlayHeader.setGravity(Gravity.CENTER_VERTICAL);
        overlayTitle = tabHeader("");
        overlayHeader.addView(overlayTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeOverlayButton = secondaryButton("✕ 閉じる");
        closeOverlayButton.setTextSize(13);
        closeOverlayButton.setSingleLine(true);
        closeOverlayButton.setOnClickListener(v -> closeOverlay());
        overlayHeader.addView(closeOverlayButton,
                new LinearLayout.LayoutParams(dp(104), dp(48)));
        overlayRoot.addView(overlayHeader);
        overlayContainer = new LinearLayout(this);
        overlayContainer.setOrientation(LinearLayout.VERTICAL);
        overlayRoot.addView(overlayContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        overlayPage = overlayRoot;
        overlayPage.setVisibility(View.GONE);

        // Shell: header, centre (studio / panels), fixed transport.
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Color.TRANSPARENT);
        topBarLayout = buildTopBar();
        outer.addView(topBarLayout);
        FrameLayout content = new FrameLayout(this);
        content.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(overlayPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(settingsPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        outer.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        transportLayout = buildTransport();
        outer.addView(transportLayout);

        FrameLayout shell = new FrameLayout(this);
        shell.setBackground(groundBg());
        shell.addView(outer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        applyWindowInsets(shell);
        return shell;
    }

    /**
     * Master panel: auto-mix first (the HanautAI way), then manual
     * master bus, trim entry (waveform handles, not seconds), title.
     */
    private LinearLayout buildMasterPanel(Themes.Theme t) {
        // Height budget (detail area 485dp): auto-mix 52 + section 32
        // + two stacked toggles 96 + three sliders 144 + trim section
        // (range folded into the label) 32 + trim keys 48 + title 48
        // = 452dp. Nothing clips at the panel bottom.
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        Button autoMixButton = primaryButton("おまかせミックス");
        autoMixButton.setTextSize(15);
        autoMixButton.setSingleLine(true);
        autoMixButton.setContentDescription(
                "全トラックを解析して役割別にバランスと効果を自動調整");
        autoMixButton.setOnClickListener(v -> onAutoMix());
        autoRow.addView(autoMixButton, new LinearLayout.LayoutParams(
                0, dp(52), 1f));
        Button masteringButton = secondaryButton("マスタリング");
        masteringButton.setTextSize(13);
        masteringButton.setSingleLine(true);
        masteringButton.setContentDescription(
                "AIマスタリングとリファレンス合わせ");
        masteringButton.setOnClickListener(v -> showMasteringDialog());
        LinearLayout.LayoutParams masteringLp =
                new LinearLayout.LayoutParams(dp(124), dp(52));
        masteringLp.leftMargin = dp(8);
        autoRow.addView(masteringButton, masteringLp);
        panel.addView(autoRow);
        panel.addView(sectionLabel("マスター"));
        CheckBox loudnessBox = new CheckBox(this);
        loudnessBox.setText("ラウドネス正規化（目標はマスタリングで変更）");
        loudnessBox.setSingleLine(true);
        loudnessBox.setChecked(master.loudness);
        styleToggle(loudnessBox);
        loudnessBox.setOnCheckedChangeListener((b, checked) -> {
            master.loudness = checked;
            if (checked) master.limiter = true;
            scheduleRender();
        });
        panel.addView(loudnessBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        CheckBox normalizeBox = new CheckBox(this);
        normalizeBoxRef = normalizeBox;
        normalizeBox.setText("音量正規化 -1dB");
        normalizeBox.setSingleLine(true);
        normalizeBox.setChecked(master.normalize);
        styleToggle(normalizeBox);
        normalizeBox.setOnCheckedChangeListener((b, checked) -> {
            master.normalize = checked;
            scheduleRender();
        });
        panel.addView(normalizeBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        panel.addView(sliderRow("グルーコンプ", 0, 100,
                (int) Math.round(master.glue * 100),
                v -> v + "%",
                v -> { master.glue = v / 100.0; scheduleRender(); }));
        panel.addView(sliderRow("フェードイン", 0, 50,
                (int) Math.round(master.fadeInSec * 10),
                v -> String.format(Locale.US, "%.1f秒", v / 10.0),
                v -> { master.fadeInSec = v / 10.0; scheduleRender(); }));
        panel.addView(sliderRow("フェードアウト", 0, 50,
                (int) Math.round(master.fadeOutSec * 10),
                v -> String.format(Locale.US, "%.1f秒", v / 10.0),
                v -> { master.fadeOutSec = v / 10.0; scheduleRender(); }));
        trimLabel = sectionLabel("トリミング");
        panel.addView(trimLabel);
        LinearLayout trimRow = new LinearLayout(this);
        trimRow.setOrientation(LinearLayout.HORIZONTAL);
        Button trimButton = secondaryButton("波形でトリミング");
        trimButton.setTextSize(14);
        trimButton.setSingleLine(true);
        trimButton.setContentDescription("波形のハンドルで範囲を指定");
        trimButton.setOnClickListener(v -> enterTrimMode());
        trimRow.addView(trimButton, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button silenceButton = secondaryButton("無音カット");
        silenceButton.setTextSize(13);
        silenceButton.setSingleLine(true);
        silenceButton.setContentDescription("無音を自動カットしてトリミングに反映");
        silenceButton.setOnClickListener(v -> onSilenceCut());
        LinearLayout.LayoutParams silenceLp =
                new LinearLayout.LayoutParams(dp(118), dp(48));
        silenceLp.leftMargin = dp(8);
        trimRow.addView(silenceButton, silenceLp);
        panel.addView(trimRow);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(8), 0, 0);
        TextView titleName = new TextView(this);
        titleName.setText("タイトル");
        titleName.setTextSize(13);
        titleName.setTypeface(Typeface.DEFAULT_BOLD);
        titleName.setTextColor(t.text);
        titleName.setSingleLine(true);
        titleRow.addView(titleName, new LinearLayout.LayoutParams(
                dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        titleInput = new EditText(this);
        titleInput.setHint("曲名など（動画に入ります）");
        titleInput.setSingleLine(true);
        titleInput.setInputType(InputType.TYPE_CLASS_TEXT);
        titleInput.setText(titleText);
        titleInput.setTextColor(t.text);
        titleInput.setHintTextColor(t.muted);
        titleInput.setBackground(inputBg());
        titleInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        titleInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                titleText = s.toString();
                if (!loadingProject) markDirty();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        titleRow.addView(titleInput, new LinearLayout.LayoutParams(0, dp(48), 1f));
        panel.addView(titleRow);
        updateTrimLabel();
        return panel;
    }

    private void onAutoMix() {
        if (tracks.isEmpty()) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        AutoMix.Result result = AutoMix.apply(tracks, master);
        if (result == null) {
            toast("音のあるトラックがありません");
            return;
        }
        // Rebuild the master panel so toggles/sliders show new values.
        LinearLayout fresh = buildMasterPanel(theme());
        if (editPanelLayout.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) editPanelLayout.getParent();
            int index = parent.indexOfChild(editPanelLayout);
            parent.removeView(editPanelLayout);
            editPanelLayout = fresh;
            parent.addView(fresh, index);
        } else {
            editPanelLayout = fresh;
        }
        rebuildTrackUi();
        scheduleRender();
        setStatusText(result.summary);
        toast(result.summary);
    }

    /** Trim bar shown under the LCD while trimming (lanes hidden). */
    private View buildTrimBar() {
        Themes.Theme t = theme();
        trimBarLayout = new LinearLayout(this);
        trimBarLayout.setOrientation(LinearLayout.VERTICAL);
        trimBarLayout.setVisibility(View.GONE);
        trimRangeLabel = new TextView(this);
        trimRangeLabel.setTextSize(14);
        trimRangeLabel.setTypeface(Typeface.MONOSPACE);
        trimRangeLabel.setTextColor(t.text);
        trimRangeLabel.setGravity(Gravity.CENTER);
        trimRangeLabel.setPadding(0, dp(8), 0, dp(4));
        trimBarLayout.addView(trimRangeLabel);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button preview = secondaryButton("▶ 試聴");
        preview.setTextSize(14);
        preview.setContentDescription("トリミング範囲を試聴");
        preview.setOnClickListener(v -> {
            int[] trim = currentTrimFrames();
            seekTo(trim[0]);
            if (!playing) startPlayback();
            updateControls();
        });
        row.addView(preview, new LinearLayout.LayoutParams(0, dp(52), 1f));
        Button cancel = secondaryButton("取消");
        cancel.setTextSize(14);
        cancel.setOnClickListener(v -> exitTrimMode(false));
        LinearLayout.LayoutParams cancelLp =
                new LinearLayout.LayoutParams(0, dp(52), 1f);
        cancelLp.leftMargin = dp(8);
        row.addView(cancel, cancelLp);
        Button apply = primaryButton("適用");
        apply.setTextSize(15);
        apply.setOnClickListener(v -> exitTrimMode(true));
        LinearLayout.LayoutParams applyLp =
                new LinearLayout.LayoutParams(0, dp(52), 1.2f);
        applyLp.leftMargin = dp(8);
        row.addView(apply, applyLp);
        trimBarLayout.addView(row);
        return trimBarLayout;
    }

    private void enterTrimMode() {
        if (tracks.isEmpty() || timelineFrames() <= 0) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        closeOverlay();
        trimMode = true;
        trimBackupStart = trimStartPermille;
        trimBackupEnd = trimEndPermille;
        waveform.setMode(WaveformView.Mode.TRIM);
        float total = Math.max(1, timelineFrames());
        int[] trim = currentTrimFrames();
        waveform.setTrim(trim[0] / total, trim[1] / total);
        if (laneAreaLayout != null) laneAreaLayout.setVisibility(View.GONE);
        trimBarLayout.setVisibility(View.VISIBLE);
        updateTrimRangeLabel();
        setStatusText("ハンドルをドラッグ");
    }

    private void exitTrimMode(boolean apply) {
        if (!trimMode) return;
        trimMode = false;
        if (!apply) {
            trimStartPermille = trimBackupStart;
            trimEndPermille = trimBackupEnd;
        } else {
            // Enforce minimum length 0.1 s.
            int total = Math.max(1, timelineFrames());
            int minPermille = Math.max(1,
                    (int) Math.round(1000.0 * (SAMPLE_RATE / 10) / total));
            if (trimEndPermille - trimStartPermille < minPermille) {
                trimEndPermille = Math.min(1000, trimStartPermille + minPermille);
                trimStartPermille = Math.max(0, trimEndPermille - minPermille);
            }
            markDirty();
        }
        waveform.setMode(WaveformView.Mode.WAVE);
        if (laneAreaLayout != null) laneAreaLayout.setVisibility(View.VISIBLE);
        trimBarLayout.setVisibility(View.GONE);
        if (mixPcm != null) refreshWaveformForMix();
        int[] trim = currentTrimFrames();
        if (playPosFrames < trim[0] || playPosFrames >= trim[1]) {
            seekTo(trim[0]);
        }
        updateTrimLabel();
        updateTimeLabel();
        updateControls();
    }

    private void updateTrimRangeLabel() {
        if (trimRangeLabel == null) return;
        int[] trim = currentTrimFrames();
        trimRangeLabel.setText(WaveMath.formatTime(trim[0] / (double) SAMPLE_RATE)
                + " 〜 " + WaveMath.formatTime(trim[1] / (double) SAMPLE_RATE)
                + "（" + WaveMath.formatTime(
                        (trim[1] - trim[0]) / (double) SAMPLE_RATE) + "）");
    }

    /**
     * Edit controls in the thumb zone. Edit is a full-screen mode:
     * header, time row, level meter and the studio transport hide so
     * the pitch grid gets the height, and this bar carries everything
     * editing needs. Two pages (correction / selected note) plus a
     * fixed edit transport row. Every key is 48dp or taller.
     */
    private View buildEditBar() {
        Themes.Theme t = theme();
        editBarLayout = new LinearLayout(this);
        editBarLayout.setOrientation(LinearLayout.VERTICAL);
        editBarLayout.setVisibility(View.GONE);
        editBarLayout.setPadding(0, dp(6), 0, 0);

        // Segment + readout + close.
        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Material.channel(t, density(), dp(4)));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        editSegCorrect = new Button(this);
        editSegCorrect.setText("補正");
        editSegCorrect.setTextSize(13);
        editSegCorrect.setPadding(0, 0, 0, 0);
        editSegCorrect.setAllCaps(false);
        flatButton(editSegCorrect);
        editSegCorrect.setOnClickListener(v -> showEditPage(0));
        addPressMotion(editSegCorrect);
        seg.addView(editSegCorrect, new LinearLayout.LayoutParams(
                dp(64), dp(44)));
        editSegNote = new Button(this);
        editSegNote.setText("音符");
        editSegNote.setTextSize(13);
        editSegNote.setPadding(0, 0, 0, 0);
        editSegNote.setAllCaps(false);
        flatButton(editSegNote);
        editSegNote.setOnClickListener(v -> showEditPage(1));
        addPressMotion(editSegNote);
        seg.addView(editSegNote, new LinearLayout.LayoutParams(
                dp(64), dp(44)));
        editSegFinish = new Button(this);
        editSegFinish.setText("仕上げ");
        editSegFinish.setTextSize(13);
        editSegFinish.setPadding(0, 0, 0, 0);
        editSegFinish.setAllCaps(false);
        flatButton(editSegFinish);
        editSegFinish.setOnClickListener(v -> showEditPage(2));
        addPressMotion(editSegFinish);
        seg.addView(editSegFinish, new LinearLayout.LayoutParams(
                dp(64), dp(44)));
        segRow.addView(seg);
        editReadout = new TextView(this);
        editReadout.setTextSize(17);
        editReadout.setTypeface(Typeface.create(
                Typeface.MONOSPACE, Typeface.BOLD));
        editReadout.setTextColor(t.text);
        editReadout.setGravity(Gravity.CENTER);
        editReadout.setSingleLine(true);
        segRow.addView(editReadout, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeEdit = primaryButton("完了");
        closeEdit.setTextSize(14);
        closeEdit.setContentDescription("編集を終えてスタジオへ戻る");
        closeEdit.setOnClickListener(v -> exitEditMode());
        segRow.addView(closeEdit, new LinearLayout.LayoutParams(
                dp(64), dp(48)));
        editBarLayout.addView(segRow);

        // ---- Page 0: correction (auto first, harmony one tap away).
        editPageCorrect = new LinearLayout(this);
        editPageCorrect.setOrientation(LinearLayout.VERTICAL);
        LinearLayout crow1 = editRow();
        editKeyButton = secondaryButton("キー判定中…");
        editKeyButton.setTextSize(13);
        editKeyButton.setContentDescription("キーとスケール。押すと変更");
        editKeyButton.setOnClickListener(v -> showKeyScaleDialog());
        crow1.addView(editKeyButton, weightedLp(0));
        Button correctButton = primaryButton("自動補正");
        correctButton.setTextSize(16);
        correctButton.setContentDescription("スケールに吸着してピッチ補正");
        correctButton.setOnClickListener(v -> applyPitchEdit(true));
        crow1.addView(correctButton, weightedLp(dp(8)));
        editAbButton = secondaryButton("原音");
        editAbButton.setTextSize(13);
        editAbButton.setContentDescription("原音と補正後の聴き比べ");
        editAbButton.setOnClickListener(v -> togglePitchAb());
        crow1.addView(editAbButton, weightedLp(dp(8)));
        editPageCorrect.addView(crow1);

        LinearLayout crow2 = editRow();
        TextView strengthLabel = silkLabel("強さ");
        crow2.addView(strengthLabel, new LinearLayout.LayoutParams(
                dp(40), ViewGroup.LayoutParams.WRAP_CONTENT));
        String[] strengthNames = {"弱 50%", "中 75%", "強 90%"};
        double[] strengthValues = {0.5, 0.75, 0.9};
        for (int i = 0; i < 3; i++) {
            final double value = strengthValues[i];
            Button b = secondaryButton(strengthNames[i]);
            b.setTextSize(13);
            b.setOnClickListener(v -> {
                editCorrection = value;
                updateEditBarState();
            });
            editStrengthButtons[i] = b;
            crow2.addView(b, weightedLp(i == 0 ? 0 : dp(6)));
        }
        editInfoLabel = new TextView(this);
        editInfoLabel.setTextSize(13);
        editInfoLabel.setTypeface(Typeface.MONOSPACE);
        editInfoLabel.setTextColor(t.muted);
        editInfoLabel.setGravity(Gravity.END);
        editInfoLabel.setSingleLine(true);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                dp(92), ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.leftMargin = dp(6);
        crow2.addView(editInfoLabel, infoLp);
        editPageCorrect.addView(crow2);

        LinearLayout crow3 = editRow();
        Button harmony = secondaryButton("ハモリ");
        harmony.setTextSize(13);
        harmony.setContentDescription("ハモリレーンを生成");
        harmony.setOnClickListener(v -> showHarmonyDialog());
        crow3.addView(harmony, weightedLp(0));
        Button guideAlign = secondaryButton("ガイド整列");
        guideAlign.setTextSize(13);
        guideAlign.setSingleLine(true);
        guideAlign.setContentDescription("ガイドレーンの音符位置に自動でそろえる");
        guideAlign.setOnClickListener(v -> alignToGuide());
        crow3.addView(guideAlign, weightedLp(dp(8)));
        Button midiKey = secondaryButton("MIDI");
        midiKey.setTextSize(13);
        midiKey.setSingleLine(true);
        midiKey.setContentDescription("音符をMIDIファイルに書き出す");
        midiKey.setOnClickListener(v -> exportMidi());
        crow3.addView(midiKey, weightedLp(dp(8)));
        Button undoCorrect = secondaryButton("取り消し");
        undoCorrect.setTextSize(13);
        undoCorrect.setContentDescription("直前の編集を取り消す");
        undoCorrect.setOnClickListener(v -> undoEditStep());
        LinearLayout.LayoutParams undoCLp = new LinearLayout.LayoutParams(
                0, dp(52), 1.2f);
        undoCLp.leftMargin = dp(8);
        crow3.addView(undoCorrect, undoCLp);
        editPageCorrect.addView(crow3);
        editBarLayout.addView(editPageCorrect);

        // ---- Page 1: selected note, big keys only.
        editPageNote = new LinearLayout(this);
        editPageNote.setOrientation(LinearLayout.VERTICAL);
        LinearLayout nrow1 = editRow();
        Button prevNote = secondaryButton("◀ 前");
        prevNote.setTextSize(14);
        prevNote.setContentDescription("前の音符");
        prevNote.setOnClickListener(v -> stepBlob(-1));
        nrow1.addView(prevNote, weightedLp(0));
        Button downSemi = secondaryButton("−半音");
        downSemi.setTextSize(14);
        downSemi.setOnClickListener(v -> nudgeBlob(-1, 0));
        nrow1.addView(downSemi, weightedLp(dp(8)));
        Button upSemi = secondaryButton("+半音");
        upSemi.setTextSize(14);
        upSemi.setOnClickListener(v -> nudgeBlob(1, 0));
        nrow1.addView(upSemi, weightedLp(dp(8)));
        Button nextNote = secondaryButton("次 ▶");
        nextNote.setTextSize(14);
        nextNote.setContentDescription("次の音符");
        nextNote.setOnClickListener(v -> stepBlob(1));
        nrow1.addView(nextNote, weightedLp(dp(8)));
        editPageNote.addView(nrow1);

        LinearLayout nrow2 = editRow();
        Button downCent = secondaryButton("−10¢");
        downCent.setTextSize(14);
        downCent.setOnClickListener(v -> nudgeBlob(0, -10));
        nrow2.addView(downCent, weightedLp(0));
        Button upCent = secondaryButton("+10¢");
        upCent.setTextSize(14);
        upCent.setOnClickListener(v -> nudgeBlob(0, 10));
        nrow2.addView(upCent, weightedLp(dp(8)));
        Button splitNote = secondaryButton("分割");
        splitNote.setTextSize(14);
        splitNote.setContentDescription("選択音符を再生位置か中央で分割");
        splitNote.setOnClickListener(v -> splitSelectedBlob());
        nrow2.addView(splitNote, weightedLp(dp(8)));
        editMuteButton = secondaryButton("無音化");
        editMuteButton.setTextSize(14);
        editMuteButton.setOnClickListener(v -> toggleMuteBlob());
        nrow2.addView(editMuteButton, weightedLp(dp(8)));
        editPageNote.addView(nrow2);

        LinearLayout nrow3 = editRow();
        Button audition = secondaryButton("選択を再生");
        audition.setTextSize(13);
        audition.setContentDescription("選択音符だけ再生");
        audition.setOnClickListener(v -> auditionBlob(selectedBlob));
        nrow3.addView(audition, weightedLp(0));
        editLoopButton = secondaryButton("選択ループ");
        editLoopButton.setTextSize(13);
        editLoopButton.setOnClickListener(v -> toggleEditLoop());
        nrow3.addView(editLoopButton, weightedLp(dp(8)));
        Button undoNote = secondaryButton("取り消し");
        undoNote.setTextSize(13);
        undoNote.setOnClickListener(v -> undoEditStep());
        nrow3.addView(undoNote, weightedLp(dp(8)));
        editPageNote.addView(nrow3);
        editBarLayout.addView(editPageNote);

        // ---- Page 2: finish (Flex-Tune, note timing, guide, MIDI).
        editPageFinish = new LinearLayout(this);
        editPageFinish.setOrientation(LinearLayout.VERTICAL);
        LinearLayout frow1 = editRow();
        TextView flexLabel = silkLabel("自然さ");
        frow1.addView(flexLabel, new LinearLayout.LayoutParams(
                dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        String[] flexNames = {"弱", "中", "強"};
        double[] flexValues = {0.0, 0.5, 1.0};
        for (int i = 0; i < 3; i++) {
            final double value = flexValues[i];
            Button b = secondaryButton(flexNames[i]);
            b.setTextSize(13);
            b.setContentDescription(
                    "自然さ（合っている音は補正を弱める）" + flexNames[i]);
            b.setOnClickListener(v -> {
                editFlexTune = value;
                updateEditBarState();
            });
            editFlexButtons[i] = b;
            frow1.addView(b, weightedLp(dp(6)));
        }
        editPageFinish.addView(frow1);
        LinearLayout frow2 = editRow();
        Button earlier = secondaryButton("音符を前へ");
        earlier.setTextSize(13);
        earlier.setSingleLine(true);
        earlier.setOnClickListener(v -> nudgeBlobTiming(-0.01, 1));
        frow2.addView(earlier, weightedLp(0));
        Button later = secondaryButton("音符を後ろへ");
        later.setTextSize(13);
        later.setSingleLine(true);
        later.setOnClickListener(v -> nudgeBlobTiming(0.01, 1));
        frow2.addView(later, weightedLp(dp(8)));
        Button shorter = secondaryButton("短く");
        shorter.setTextSize(13);
        shorter.setOnClickListener(v -> nudgeBlobTiming(0, 0.95));
        frow2.addView(shorter, weightedLp(dp(8)));
        Button longer = secondaryButton("長く");
        longer.setTextSize(13);
        longer.setOnClickListener(v -> nudgeBlobTiming(0, 1.05));
        frow2.addView(longer, weightedLp(dp(8)));
        editPageFinish.addView(frow2);
        LinearLayout frow3 = editRow();
        Button guide2 = secondaryButton("ガイド整列");
        guide2.setTextSize(13);
        guide2.setSingleLine(true);
        guide2.setOnClickListener(v -> alignToGuide());
        frow3.addView(guide2, weightedLp(0));
        Button timingReset = secondaryButton("タイミング取消");
        timingReset.setTextSize(13);
        timingReset.setSingleLine(true);
        timingReset.setOnClickListener(v -> resetBlobTiming());
        frow3.addView(timingReset, weightedLp(dp(8)));
        Button undoFinish = secondaryButton("取り消し");
        undoFinish.setTextSize(13);
        undoFinish.setOnClickListener(v -> undoEditStep());
        frow3.addView(undoFinish, weightedLp(dp(8)));
        editPageFinish.addView(frow3);
        editBarLayout.addView(editPageFinish);

        // ---- Edit transport: play, zoom, fit, follow.
        LinearLayout trow = editRow();
        editPlayButton = primaryButton("▶ 再生");
        editPlayButton.setTextSize(15);
        editPlayButton.setOnClickListener(v -> {
            editRangeActive = false;
            editRangeLoop = false;
            onPlayButton();
            updateEditBarState();
        });
        trow.addView(editPlayButton, new LinearLayout.LayoutParams(
                0, dp(54), 1.3f));
        Button zoomOut = secondaryButton("縮小");
        zoomOut.setTextSize(13);
        zoomOut.setContentDescription("タイムラインを縮小");
        zoomOut.setOnClickListener(v -> {
            waveform.zoomEdit(0.5);
            updateEditBarState();
        });
        trow.addView(zoomOut, editKeyLp());
        Button zoomIn = secondaryButton("拡大");
        zoomIn.setTextSize(13);
        zoomIn.setContentDescription("タイムラインを拡大");
        zoomIn.setOnClickListener(v -> {
            waveform.zoomEdit(2.0);
            updateEditBarState();
        });
        trow.addView(zoomIn, editKeyLp());
        Button fit = secondaryButton("全体");
        fit.setTextSize(13);
        fit.setContentDescription("全体表示");
        fit.setOnClickListener(v -> {
            waveform.fitEdit();
            updateEditBarState();
        });
        trow.addView(fit, editKeyLp());
        editFollowButton = secondaryButton("追従");
        editFollowButton.setTextSize(12);
        editFollowButton.setSingleLine(true);
        editFollowButton.setContentDescription("再生位置に追従");
        editFollowButton.setOnClickListener(v -> {
            waveform.setFollowPlayhead(!waveform.isFollowPlayhead());
            updateEditBarState();
        });
        trow.addView(editFollowButton, editKeyLp());
        editBarLayout.addView(trow);
        showEditPage(0);
        return editBarLayout;
    }

    private LinearLayout editRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, 0);
        return row;
    }

    private LinearLayout.LayoutParams editKeyLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(56), dp(54));
        lp.leftMargin = dp(8);
        return lp;
    }

    private void showEditPage(int page) {
        editPage = page;
        if (editPageCorrect != null) {
            editPageCorrect.setVisibility(
                    page == 0 ? View.VISIBLE : View.GONE);
        }
        if (editPageNote != null) {
            editPageNote.setVisibility(
                    page == 1 ? View.VISIBLE : View.GONE);
        }
        if (editPageFinish != null) {
            editPageFinish.setVisibility(
                    page == 2 ? View.VISIBLE : View.GONE);
        }
        updateEditBarState();
    }

    /** Refresh segment, strength, follow/loop/play and readout states. */
    private void updateEditBarState() {
        Themes.Theme t = theme();
        if (editSegCorrect != null) {
            editSegCorrect.setBackground(chipBg(editPage == 0));
            editSegCorrect.setTextColor(buttonTextColors(
                    editPage == 0 ? t.onInk : t.keyText));
            flatButton(editSegCorrect);
        }
        if (editSegNote != null) {
            editSegNote.setBackground(chipBg(editPage == 1));
            editSegNote.setTextColor(buttonTextColors(
                    editPage == 1 ? t.onInk : t.keyText));
            flatButton(editSegNote);
        }
        if (editSegFinish != null) {
            editSegFinish.setBackground(chipBg(editPage == 2));
            editSegFinish.setTextColor(buttonTextColors(
                    editPage == 2 ? t.onInk : t.keyText));
            flatButton(editSegFinish);
        }
        double[] flexValues = {0.0, 0.5, 1.0};
        for (int i = 0; i < editFlexButtons.length; i++) {
            Button b = editFlexButtons[i];
            if (b == null) continue;
            boolean on = Math.abs(editFlexTune - flexValues[i]) < 0.01;
            b.setBackground(chipBg(on));
            b.setTextColor(buttonTextColors(on ? t.onInk : t.keyText));
            flatButton(b);
        }
        double[] values = {0.5, 0.75, 0.9};
        for (int i = 0; i < editStrengthButtons.length; i++) {
            Button b = editStrengthButtons[i];
            if (b == null) continue;
            boolean on = Math.abs(editCorrection - values[i]) < 0.01;
            b.setBackground(chipBg(on));
            b.setTextColor(buttonTextColors(on ? t.onInk : t.keyText));
            flatButton(b);
        }
        if (editFollowButton != null && waveform != null) {
            boolean on = waveform.isFollowPlayhead();
            editFollowButton.setText(on ? "追従中" : "追従");
            editFollowButton.setBackground(chipBg(on));
            editFollowButton.setTextColor(buttonTextColors(
                    on ? t.onInk : t.keyText));
            flatButton(editFollowButton);
        }
        if (editLoopButton != null) {
            editLoopButton.setBackground(chipBg(editRangeLoop));
            editLoopButton.setTextColor(buttonTextColors(
                    editRangeLoop ? t.onInk : t.keyText));
            flatButton(editLoopButton);
        }
        if (editMuteButton != null) {
            boolean muted = selectedBlob != null && selectedBlob.muted;
            editMuteButton.setText(muted ? "無音中" : "無音化");
            editMuteButton.setBackground(chipBg(muted));
            editMuteButton.setTextColor(buttonTextColors(
                    muted ? t.onInk : t.keyText));
            flatButton(editMuteButton);
        }
        if (editPlayButton != null) {
            editPlayButton.setText(playing ? "❚❚ 停止" : "▶ 再生");
        }
        updateEditReadout();
    }

    private void updateEditReadout() {
        if (editReadout == null) return;
        if (selectedBlob == null) {
            Mixer.Track track = editTrack();
            editReadout.setText(track == null ? "" : track.name);
            return;
        }
        int cents = (int) Math.round(
                (selectedBlob.rawMidi - selectedBlob.targetPitch()) * 100);
        editReadout.setText(MusicTheory.midiToName(selectedBlob.targetMidi)
                + (cents == 0 ? " ±0¢" : String.format(" %+d¢", cents))
                + (selectedBlob.muted ? " 無音" : ""));
    }

    private View buildUndoBar() {
        Themes.Theme t = theme();
        undoBarLayout = new LinearLayout(this);
        undoBarLayout.setOrientation(LinearLayout.HORIZONTAL);
        undoBarLayout.setGravity(Gravity.CENTER_VERTICAL);
        undoBarLayout.setBackground(Material.faceplate(t, density(), dp(3)));
        undoBarLayout.setPadding(dp(12), dp(4), dp(8), dp(4));
        undoBarLayout.setVisibility(View.GONE);
        undoLabel = new TextView(this);
        undoLabel.setTextSize(13);
        undoLabel.setTextColor(t.text);
        undoLabel.setSingleLine(true);
        undoLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        undoBarLayout.addView(undoLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button undoButton = secondaryButton("戻す");
        undoButton.setTextSize(14);
        undoButton.setOnClickListener(v -> restoreDeletedLane());
        undoBarLayout.addView(undoButton,
                new LinearLayout.LayoutParams(dp(84), dp(48)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        undoBarLayout.setLayoutParams(lp);
        return undoBarLayout;
    }

    // ---------------------------------------------------------- pitch edit

    private Mixer.Track editTrack() {
        if (selectedTrack < 0 || selectedTrack >= tracks.size()) return null;
        return tracks.get(selectedTrack);
    }

    /** Synthetic detuned vocal melody so Edit can be tried without a take. */
    private void addDemoVocalLane() {
        if (tracks.size() >= MAX_TRACKS) {
            toast("トラックは最大" + MAX_TRACKS + "本です");
            return;
        }
        int[] notes = {60, 64, 67, 64, 69, 67, 64, 62,
                60, 62, 64, 65, 67, 69, 67, 64, 62, 60};
        int[] detune = {35, -42, 28, 12, -38, 45, -20, 30,
                -15, 40, -35, 22, -48, 18, 38, -28, 25, -10};
        double noteSec = 1.1;
        double gapSec = 0.18;
        int total = (int) ((noteSec + gapSec) * notes.length * SAMPLE_RATE);
        short[] pcm = new short[total];
        for (int n = 0; n < notes.length; n++) {
            double freq = MusicTheory.midiToFreq(
                    notes[n] + detune[n] / 100.0);
            int start = (int) (n * (noteSec + gapSec) * SAMPLE_RATE);
            int len = (int) (noteSec * SAMPLE_RATE);
            double phase = 0;
            for (int i = 0; i < len && start + i < total; i++) {
                double t = i / (double) SAMPLE_RATE;
                double vib = 1.0 + 0.006 * Math.sin(2 * Math.PI * 5.2 * t)
                        * Math.min(1, t / 0.25);
                phase += 2 * Math.PI * freq * vib / SAMPLE_RATE;
                double env = Math.min(1, t / 0.06)
                        * Math.min(1, (noteSec - t) / 0.12);
                double v = Math.sin(phase) * 0.62
                        + Math.sin(phase * 2) * 0.24
                        + Math.sin(phase * 3) * 0.10
                        + Math.sin(phase * 4) * 0.04;
                pcm[start + i] = (short) Math.round(
                        Math.max(-1, Math.min(1, v * env)) * 20000);
            }
        }
        Mixer.Track demo = new Mixer.Track("デモボーカル", pcm);
        demo.role = TrackRole.VOCAL;
        tracks.add(demo);
        selectedTrack = tracks.size() - 1;
        rebuildTrackUi();
        scheduleRender();
        updateControls();
        markDirty();
        toast("デモボーカルを追加しました（編集を試せます）");
    }

    private void enterEditMode() {
        Mixer.Track track = editTrack();
        if (track == null) {
            toast("先にトラックを選んでください");
            return;
        }
        if (!TrackRole.isVocalLike(track.role)) {
            toast("「" + track.name + "」は" + TrackRole.label(track.role)
                    + "レーンなのでピッチ補正しません（役割はトラック調整で変更）");
            return;
        }
        closeOverlay();
        closeSettings();
        editMode = true;
        editUndoStack.clear();
        selectedBlob = null;
        editRangeActive = false;
        editRangeLoop = false;
        waveform.setMode(WaveformView.Mode.EDIT);
        // Full-screen edit: everything not editing hides so the
        // pitch grid gets the height and the thumb zone is all edit.
        if (laneAreaLayout != null) laneAreaLayout.setVisibility(View.GONE);
        if (topBarLayout != null) topBarLayout.setVisibility(View.GONE);
        if (timeRowLayout != null) timeRowLayout.setVisibility(View.GONE);
        if (levelBar != null) levelBar.setVisibility(View.GONE);
        if (transportLayout != null) {
            transportLayout.setVisibility(View.GONE);
        }
        editBarLayout.setVisibility(View.VISIBLE);
        showEditPage(0);
        if (editReadout != null) editReadout.setText("解析中…");
        analyzeForEdit(track);
    }

    private void exitEditMode() {
        if (!editMode) return;
        editMode = false;
        editRangeActive = false;
        editRangeLoop = false;
        waveform.setMode(WaveformView.Mode.WAVE);
        if (laneAreaLayout != null) laneAreaLayout.setVisibility(View.VISIBLE);
        if (topBarLayout != null) topBarLayout.setVisibility(View.VISIBLE);
        if (timeRowLayout != null) timeRowLayout.setVisibility(View.VISIBLE);
        if (levelBar != null) levelBar.setVisibility(View.VISIBLE);
        if (transportLayout != null) {
            transportLayout.setVisibility(View.VISIBLE);
        }
        editBarLayout.setVisibility(View.GONE);
        if (mixPcm != null) refreshWaveformForMix();
        updateControls();
    }

    private void updateEditInfo(String text) {
        if (editInfoLabel != null) editInfoLabel.setText(text);
        setStatusText(text);
    }

    private void analyzeForEdit(Mixer.Track track) {
        short[] source = editOriginals.getOrDefault(track, track.pcm);
        PitchEdit.Analysis cached = editAnalyses.get(track);
        if (cached != null) {
            showEditAnalysis(track, cached);
            return;
        }
        if (editAnalyzing) return;
        editAnalyzing = true;
        new Thread(() -> {
            PitchEdit.Analysis analysis = PitchEdit.analyze(
                    source, SAMPLE_RATE, editKeyRoot, editScale);
            MusicTheory.KeyResult key = MusicTheory.detectKey(analysis.blobs);
            handler.post(() -> {
                editAnalyzing = false;
                if (key.confidence > 0.3) {
                    editKeyRoot = key.keyRoot;
                    editScale = key.scale;
                    PitchEdit.resnap(analysis, editKeyRoot, editScale);
                }
                editAnalyses.put(track, analysis);
                if (editMode && editTrack() == track) {
                    showEditAnalysis(track, analysis);
                }
            });
        }, "pitch-edit-analyze").start();
    }

    private void showEditAnalysis(Mixer.Track track, PitchEdit.Analysis analysis) {
        waveform.setEditData(analysis.blobs, analysis.frames,
                analysis.duration, editKeyRoot, editScale);
        waveform.setPlayFraction(playPosFrames
                / (float) Math.max(1, timelineFrames()));
        if (editKeyButton != null) {
            editKeyButton.setText("キー " + MusicTheory.NOTE_NAMES[editKeyRoot]
                    + " " + editScale.label);
        }
        boolean applied = editProcessed.containsKey(track)
                && track.pcm == editProcessed.get(track);
        if (editAbButton != null) {
            editAbButton.setText(applied ? "原音" : "補正後");
            editAbButton.setVisibility(editProcessed.containsKey(track)
                    ? View.VISIBLE : View.GONE);
        }
        if (selectedBlob == null && !analysis.blobs.isEmpty()) {
            selectedBlob = analysis.blobs.get(0);
        }
        waveform.setSelectedBlob(selectedBlob);
        updateEditInfo("平均"
                + Math.round(analysis.meanDeviationCents()) + "¢");
        updateEditBarState();
    }

    private void showKeyScaleDialog() {
        String[] roots = MusicTheory.NOTE_NAMES;
        new AlertDialog.Builder(this)
                .setTitle("キーの主音")
                .setItems(roots, (d, which) -> {
                    editKeyRoot = which;
                    String[] scales = {"メジャー", "マイナー",
                            "ハーモニックマイナー", "メジャーペンタ",
                            "マイナーペンタ", "平調子", "クロマチック"};
                    MusicTheory.Scale[] values = MusicTheory.Scale.values();
                    new AlertDialog.Builder(this)
                            .setTitle("スケール")
                            .setItems(scales, (d2, which2) -> {
                                editScale = values[which2];
                                Mixer.Track track = editTrack();
                                PitchEdit.Analysis analysis =
                                        editAnalyses.get(track);
                                if (analysis != null) {
                                    PitchEdit.resnap(analysis, editKeyRoot,
                                            editScale);
                                    showEditAnalysis(track, analysis);
                                }
                            })
                            .show();
                })
                .show();
    }

    /**
     * Apply pitch correction (or a blob drag) non-destructively:
     * original PCM is kept, processed PCM swaps in, A/B toggles.
     */
    private void applyPitchEdit(boolean fromButton) {
        Mixer.Track track = editTrack();
        if (track == null) return;
        if (!TrackRole.isVocalLike(track.role)) {
            toast("伴奏レーンにはピッチ補正をかけません");
            return;
        }
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis == null) {
            analyzeForEdit(track);
            toast("解析が終わったらもう一度押してください");
            return;
        }
        short[] source = editOriginals.getOrDefault(track, track.pcm);
        if (fromButton) pushEditUndo();
        double strength = fromButton ? editCorrection : 1.0;
        updateEditInfo("補正中…");
        new Thread(() -> {
            short[] processed = PitchEdit.synthesize(
                    source, analysis, analysis.blobs, strength, 25,
                    editFlexTune);
            handler.post(() -> {
                editOriginals.put(track, source);
                editProcessed.put(track, processed);
                track.pcm = processed;
                track.pcmDirty = true;
                rebuildTrackUi();
                scheduleRender();
                showEditAnalysis(track, analysis);
                updateEditInfo("適用済"); toast("補正を適用しました（原音は保持）");
            });
        }, "pitch-edit-apply").start();
    }

    private void togglePitchAb() {
        Mixer.Track track = editTrack();
        if (track == null || !editProcessed.containsKey(track)) return;
        boolean applied = track.pcm == editProcessed.get(track);
        track.pcm = applied ? editOriginals.get(track) : editProcessed.get(track);
        track.pcmDirty = true;
        rebuildTrackUi();
        scheduleRender();
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis != null) showEditAnalysis(track, analysis);
        updateEditInfo(applied ? "原音" : "補正後");
    }

    /** Snapshot blobs + processed PCM before an edit step. */
    private void pushEditUndo() {
        Mixer.Track track = editTrack();
        if (track == null) return;
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis == null) return;
        EditSnapshot snap = new EditSnapshot();
        snap.blobs = new java.util.ArrayList<>();
        for (PitchEdit.Blob b : analysis.blobs) snap.blobs.add(b.copy());
        snap.processed = editProcessed.get(track);
        snap.applied = snap.processed != null
                && track.pcm == snap.processed;
        editUndoStack.push(snap);
        while (editUndoStack.size() > 20) editUndoStack.removeLast();
    }

    private void undoEditStep() {
        Mixer.Track track = editTrack();
        if (track == null) return;
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis == null || editUndoStack.isEmpty()) {
            // Fall back to removing the correction entirely.
            if (editOriginals.containsKey(track)) {
                track.pcm = editOriginals.get(track);
                track.pcmDirty = true;
                editProcessed.remove(track);
                rebuildTrackUi();
                scheduleRender();
                if (analysis != null) showEditAnalysis(track, analysis);
                updateEditInfo("取消済");
            } else {
                toast("取り消す編集がありません");
            }
            return;
        }
        EditSnapshot snap = editUndoStack.pop();
        analysis.blobs = snap.blobs;
        if (snap.processed != null) {
            editProcessed.put(track, snap.processed);
            track.pcm = snap.applied ? snap.processed
                    : editOriginals.getOrDefault(track, track.pcm);
        } else {
            editProcessed.remove(track);
            if (editOriginals.containsKey(track)) {
                track.pcm = editOriginals.get(track);
            }
        }
        track.pcmDirty = true;
        selectedBlob = analysis.blobs.isEmpty() ? null
                : analysis.blobs.get(0);
        rebuildTrackUi();
        scheduleRender();
        showEditAnalysis(track, analysis);
        updateEditInfo("取消済");
    }

    // ------------------------------------------------------ note editing

    private void selectBlob(PitchEdit.Blob blob, boolean audition) {
        if (blob == null) return;
        selectedBlob = blob;
        waveform.setSelectedBlob(blob);
        waveform.revealBlob(blob);
        showEditPage(1);
        if (audition) auditionBlob(blob);
    }

    private void stepBlob(int delta) {
        Mixer.Track track = editTrack();
        PitchEdit.Analysis analysis =
                track == null ? null : editAnalyses.get(track);
        if (analysis == null || analysis.blobs.isEmpty()) return;
        int idx = selectedBlob == null ? 0
                : analysis.blobs.indexOf(selectedBlob);
        if (idx < 0) idx = 0;
        int next = Math.max(0, Math.min(analysis.blobs.size() - 1,
                idx + delta));
        selectBlob(analysis.blobs.get(next), true);
    }

    private void nudgeBlob(int semitones, int cents) {
        if (selectedBlob == null) {
            toast("先に音符を選んでください");
            return;
        }
        pushEditUndo();
        selectedBlob.targetMidi = Math.max(24, Math.min(108,
                selectedBlob.targetMidi + semitones));
        selectedBlob.centsOffset = Math.max(-50, Math.min(50,
                selectedBlob.centsOffset + cents));
        waveform.invalidate();
        updateEditBarState();
        applyPitchEdit(false);
    }

    private void splitSelectedBlob() {
        Mixer.Track track = editTrack();
        PitchEdit.Analysis analysis =
                track == null ? null : editAnalyses.get(track);
        if (analysis == null || selectedBlob == null) return;
        double playSec = playPosFrames / (double) SAMPLE_RATE
                - track.offsetMs / 1000.0;
        double at = playSec > selectedBlob.startTime + 0.05
                && playSec < selectedBlob.endTime - 0.05
                ? playSec
                : (selectedBlob.startTime + selectedBlob.endTime) / 2;
        pushEditUndo();
        PitchEdit.Blob right = PitchEdit.splitBlob(
                analysis.blobs, selectedBlob, at);
        if (right == null) {
            editUndoStack.poll();
            toast("この音符は分割できません");
            return;
        }
        selectedBlob = right;
        waveform.setSelectedBlob(right);
        showEditAnalysis(track, analysis);
        applyPitchEdit(false);
    }

    private void toggleMuteBlob() {
        if (selectedBlob == null) {
            toast("先に音符を選んでください");
            return;
        }
        pushEditUndo();
        selectedBlob.muted = !selectedBlob.muted;
        waveform.invalidate();
        updateEditBarState();
        applyPitchEdit(false);
    }

    /** Play just the selected note (range-limited playback). */
    private void auditionBlob(PitchEdit.Blob blob) {
        Mixer.Track track = editTrack();
        if (track == null || blob == null) return;
        int offset = track.offsetMs * SAMPLE_RATE / 1000;
        editRangeStartFrame = Math.max(0,
                (int) Math.round(blob.startTime * SAMPLE_RATE) + offset);
        editRangeEndFrame = Math.max(editRangeStartFrame + 1,
                (int) Math.round(blob.endTime * SAMPLE_RATE) + offset);
        editRangeActive = true;
        editRangeLoop = false;
        if (playing) pausePlayback();
        playPosFrames = editRangeStartFrame;
        startPlayback();
        updateEditBarState();
    }

    private void toggleEditLoop() {
        if (selectedBlob == null) {
            toast("先に音符を選んでください");
            return;
        }
        if (editRangeLoop) {
            editRangeLoop = false;
            editRangeActive = false;
            updateEditBarState();
            return;
        }
        Mixer.Track track = editTrack();
        if (track == null) return;
        int offset = track.offsetMs * SAMPLE_RATE / 1000;
        editRangeStartFrame = Math.max(0,
                (int) Math.round(selectedBlob.startTime * SAMPLE_RATE)
                        + offset);
        editRangeEndFrame = Math.max(editRangeStartFrame + 1,
                (int) Math.round(selectedBlob.endTime * SAMPLE_RATE)
                        + offset);
        editRangeActive = true;
        editRangeLoop = true;
        if (playing) pausePlayback();
        playPosFrames = editRangeStartFrame;
        startPlayback();
        updateEditBarState();
    }

    /** Effective playback range: edit selection range wins over trim. */
    private int[] effectivePlayRange() {
        if (editRangeActive && editRangeEndFrame > editRangeStartFrame) {
            return new int[]{editRangeStartFrame, editRangeEndFrame};
        }
        return currentTrimFrames();
    }

    private boolean effectiveLoop() {
        return editRangeActive ? editRangeLoop : loopPlayback;
    }

    // ---------------------------------------------------------- lane delete

    private void deleteLane(int idx) {
        if (idx < 0 || idx >= tracks.size()) return;
        Mixer.Track removed = tracks.remove(idx);
        undoTrack = removed;
        undoIndex = idx;
        undoSelected = selectedTrack;
        if (selectedTrack >= tracks.size()) selectedTrack = tracks.size() - 1;
        if (editMode && tracks.isEmpty()) exitEditMode();
        rebuildTrackUi();
        scheduleRender();
        updateControls();
        if (undoLabel != null) {
            undoLabel.setText("「" + removed.name + "」を削除しました");
        }
        if (undoBarLayout != null) undoBarLayout.setVisibility(View.VISIBLE);
        handler.removeCallbacks(undoHideRunnable);
        handler.postDelayed(undoHideRunnable, 6000);
        markDirty();
    }

    private void restoreDeletedLane() {
        if (undoTrack == null) return;
        handler.removeCallbacks(undoHideRunnable);
        int at = Math.max(0, Math.min(undoIndex, tracks.size()));
        tracks.add(at, undoTrack);
        selectedTrack = Math.max(0, Math.min(undoSelected, tracks.size() - 1));
        undoTrack = null;
        if (undoBarLayout != null) undoBarLayout.setVisibility(View.GONE);
        rebuildTrackUi();
        scheduleRender();
        updateControls();
        markDirty();
    }

    /** Fixed transport in the thumb zone: always visible, one copy. */
    private View buildTransport() {
        Themes.Theme t = theme();
        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.VERTICAL);
        transport.setBackground(tabBarBg());
        transport.setElevation(dp(3));
        transport.setPadding(dp(16), dp(8), dp(16), dp(12));

        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        Button flowKey = primaryButton("歌ってみたを作る");
        flowKeyRef = flowKey;
        flowKey.setTextSize(14);
        flowKey.setSingleLine(true);
        flowKey.setContentDescription("歌ってみたを作るフローを開く");
        flowKey.setOnClickListener(v -> openFlow(flow.step));
        // 空状態では大きなCTAが入口。重複させないため、トラックが
        // あるときだけここに出す（updateControlsで切替）。
        flowKey.setVisibility(tracks.isEmpty()
                ? View.GONE : View.VISIBLE);
        subRow.addView(flowKey, new LinearLayout.LayoutParams(0, dp(48), 1.2f));
        Button exportKey = secondaryButton("書き出し");
        exportKeyRef = exportKey;
        exportKey.setTextSize(13);
        exportKey.setSingleLine(true);
        exportKey.setContentDescription("書き出しシートを開く。再度押すと閉じる");
        exportKey.setOnClickListener(v -> togglePanel("export"));
        LinearLayout.LayoutParams exportLp =
                new LinearLayout.LayoutParams(0, dp(48), 0.8f);
        exportLp.leftMargin = dp(8);
        subRow.addView(exportKey, exportLp);
        Button projectKey = secondaryButton("プロジェクト");
        projectKeyRef = projectKey;
        projectKey.setTextSize(13);
        projectKey.setSingleLine(true);
        projectKey.setContentDescription("プロジェクトを開く。再度押すと閉じる");
        projectKey.setOnClickListener(v -> togglePanel("project"));
        LinearLayout.LayoutParams projectLp =
                new LinearLayout.LayoutParams(0, dp(48), 0.9f);
        projectLp.leftMargin = dp(8);
        subRow.addView(projectKey, projectLp);
        transport.addView(subRow);

        LinearLayout recordRow = new LinearLayout(this);
        recordRow.setOrientation(LinearLayout.HORIZONTAL);
        recordRow.setGravity(Gravity.CENTER_VERTICAL);
        recordRow.setPadding(0, dp(8), 0, 0);
        playButton = primaryButton("▶ 再生");
        playButton.setTextSize(15);
        playButton.setOnClickListener(v -> onPlayButton());
        recordRow.addView(playButton,
                new LinearLayout.LayoutParams(0, dp(64), 1.4f));
        pauseRecordButton = secondaryButton("一時停止");
        pauseRecordButton.setTextSize(13);
        pauseRecordButton.setOnClickListener(v -> onPauseRecordButton());
        LinearLayout.LayoutParams pauseLp =
                new LinearLayout.LayoutParams(dp(72), dp(64));
        pauseLp.leftMargin = dp(8);
        recordRow.addView(pauseRecordButton, pauseLp);
        recordButton = new Button(this);
        recordButton.setText("");
        recordButton.setContentDescription("録音を開始");
        recordButton.setBackground(recordButtonBg(false));
        recordButton.setPadding(0, 0, 0, 0);
        recordButton.setIncludeFontPadding(false);
        recordButton.setGravity(Gravity.CENTER);
        flatButton(recordButton);
        recordButton.setOnClickListener(v -> onRecordButton());
        addPressMotion(recordButton);
        LinearLayout.LayoutParams recLp =
                new LinearLayout.LayoutParams(dp(108), dp(108));
        recLp.leftMargin = dp(10);
        recLp.rightMargin = dp(10);
        recordRow.addView(recordButton, recLp);
        loopButton = secondaryButton("");
        loopButton.setOnClickListener(v -> {
            loopPlayback = !loopPlayback;
            updateLoopButton();
            markDirty();
        });
        loopButton.setTextSize(12);
        recordRow.addView(loopButton,
                new LinearLayout.LayoutParams(dp(84), dp(64)));
        transport.addView(recordRow);
        updateLoopButton();
        return transport;
    }

    /** Detail key toggle: same key again closes the panel. */
    private void toggleDetail(int which) {
        String id = "detail" + which;
        if (id.equals(openPanel)) {
            closeOverlay();
            return;
        }
        showDetail(which);
    }

    private void showDetail(int which) {
        if (which == 0 && (selectedTrack < 0 || selectedTrack >= tracks.size())) {
            toast("先にトラックを選んでください");
            return;
        }
        if (which == 0) rebuildTrackEditor();
        // Both contents stay attached; only visibility swaps. Removing
        // and re-adding views forced a full relayout of the panel on
        // every open, which read as a screen cut.
        ensureDetailChildren();
        trackEditorLayout.setVisibility(which == 0 ? View.VISIBLE : View.GONE);
        editPanelLayout.setVisibility(which == 1 ? View.VISIBLE : View.GONE);
        Themes.Theme t = theme();
        detailTrackKey.setBackground(which == 0
                ? Material.selectorKnob(t, density())
                : rippleBg(Color.TRANSPARENT, dp(3)));
        detailTrackKey.setTextColor(which == 0 ? t.keyText : t.muted);
        detailTrackKey.setTypeface(which == 0
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        detailMasterKey.setBackground(which == 1
                ? Material.selectorKnob(t, density())
                : rippleBg(Color.TRANSPARENT, dp(3)));
        detailMasterKey.setTextColor(which == 1 ? t.keyText : t.muted);
        detailMasterKey.setTypeface(which == 1
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        detailEditKey.setBackground(rippleBg(Color.TRANSPARENT, dp(3)));
        detailEditKey.setTextColor(t.muted);
        detailEditKey.setTypeface(Typeface.DEFAULT);
        openPanel = "detail" + which;
        String title = which == 0
                ? "「" + tracks.get(selectedTrack).name + "」の調整"
                : "全体の音・トリミング";
        showOverlay(title, detailPanelLayout);
    }

    private void ensureDetailChildren() {
        if (trackEditorLayout.getParent() != detailContainer) {
            if (trackEditorLayout.getParent() instanceof ViewGroup) {
                ((ViewGroup) trackEditorLayout.getParent())
                        .removeView(trackEditorLayout);
            }
            detailContainer.addView(trackEditorLayout,
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (editPanelLayout.getParent() != detailContainer) {
            if (editPanelLayout.getParent() instanceof ViewGroup) {
                ((ViewGroup) editPanelLayout.getParent())
                        .removeView(editPanelLayout);
            }
            detailContainer.addView(editPanelLayout,
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    /**
     * Panel keys toggle. EXPORT / プロジェクト / 設定: pressing the
     * key of the panel that is already open closes it — nobody should
     * have to reach for a close button at the top of the screen.
     */
    private void togglePanel(String id) {
        if (id.equals(openPanel)) {
            if ("settings".equals(id)) closeSettings();
            else closeOverlay();
            return;
        }
        if ("settings".equals(id)) {
            openSettings();
        } else if ("export".equals(id)) {
            openPanel = id;
            showOverlay("書き出し", exportPanelLayout);
        } else if ("project".equals(id)) {
            rebuildLibrary();
            openPanel = id;
            showOverlay("プロジェクト", projectPanelLayout);
        }
        updatePanelKeyStates();
    }

    /** Engaged panel keys read as pressed-in (ink + lit index line). */
    private void updatePanelKeyStates() {
        if (exportKeyRef != null) {
            boolean on = "export".equals(openPanel);
            exportKeyRef.setBackground(Material.key(theme(), on ? 2 : 0,
                    density()));
            exportKeyRef.setTextColor(buttonTextColors(
                    on ? theme().onInk : theme().keyText));
        }
        if (projectKeyRef != null) {
            boolean on = "project".equals(openPanel);
            projectKeyRef.setBackground(Material.key(theme(), on ? 2 : 0,
                    density()));
            projectKeyRef.setTextColor(buttonTextColors(
                    on ? theme().onInk : theme().keyText));
        }
        if (masterKeyRef != null) {
            boolean on = "detail1".equals(openPanel);
            masterKeyRef.setBackground(Material.key(theme(), on ? 2 : 0,
                    density()));
            masterKeyRef.setTextColor(buttonTextColors(
                    on ? theme().onInk : theme().keyText));
        }
        if (settingsKeyRef != null) {
            boolean on = "settings".equals(openPanel);
            settingsKeyRef.setBackground(Material.key(theme(), on ? 2 : 0,
                    density()));
            settingsKeyRef.setTextColor(buttonTextColors(
                    on ? theme().onInk : theme().keyText));
        }
    }

    // targetSdk 35 forces edge-to-edge, so without this the tab bar
    // slides under the status bar and the punch-hole camera. Pad the
    // shell by status bar + display cutout + navigation bar insets;
    // the shell background still fills the whole window behind them.
    private void applyWindowInsets(View shell) {
        shell.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.statusBars()
                                | WindowInsets.Type.navigationBars()
                                | WindowInsets.Type.displayCutout());
                left = bars.left;
                top = bars.top;
                right = bars.right;
                bottom = bars.bottom;
                // キーボード表示時はIMEの高さ分だけ下を空け、
                // 主操作（完了・次へ）が隠れないようにする。
                int ime = insets.getInsets(
                        WindowInsets.Type.ime()).bottom;
                bottom = Math.max(bottom, ime);
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 28
                        && insets.getDisplayCutout() != null) {
                    android.view.DisplayCutout cutout = insets.getDisplayCutout();
                    left = Math.max(left, cutout.getSafeInsetLeft());
                    top = Math.max(top, cutout.getSafeInsetTop());
                    right = Math.max(right, cutout.getSafeInsetRight());
                    bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                }
            }
            v.setPadding(left, top, right, bottom);
            return insets;
        });
        // Status bar icons must contrast with the theme background
        // that now shows through behind them. Deferred via post:
        // getInsetsController() needs the decor view, which does not
        // exist until setContentView has run.
        shell.post(() -> applySystemBarsAppearance());
        shell.requestApplyInsets();
    }

    private void applySystemBarsAppearance() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller =
                    getWindow().getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(
                        theme().dark ? 0 : mask, mask);
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (theme().dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void showOverlay(String title, View content) {
        if (overlayPage == null || content == null) return;
        if (!flowOpen) updateFlowChrome(false);
        if (settingsOpen) closeSettings();
        if (content.getParent() != overlayContainer) {
            if (content.getParent() instanceof ViewGroup) {
                ((ViewGroup) content.getParent()).removeView(content);
            }
            overlayContainer.removeAllViews();
            overlayContainer.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        overlayTitle.setText(title);
        overlayOpen = true;
        // Opaque from the first frame, small rise only. The old
        // alpha 0 -> 1 fade showed the studio through the panel for
        // ~180 ms, which is exactly the "screen cuts for an instant"
        // the user reported on every panel open.
        overlayPage.animate().cancel();
        overlayPage.setAlpha(1f);
        overlayPage.setVisibility(View.VISIBLE);
        overlayPage.setTranslationY(dp(14));
        overlayPage.animate().translationY(0f).setDuration(130)
                .setInterpolator(new DecelerateInterpolator()).start();
        updatePanelKeyStates();
    }

    private void closeOverlay() {
        if (overlayPage == null) return;
        destroyYtPlayer();
        updateFlowChrome(false);
        overlayOpen = false;
        flowOpen = false;
        flowCharacterMode = false;
        ytSearchOpen = false;
        destroyYtSearchWebView();
        transcribeOpen = false;
        lyricsSearchOpen = false;
        textEditorKind = 0;
        openPanel = "";
        overlayPage.animate().cancel();
        overlayPage.setTranslationY(0f);
        overlayPage.setAlpha(1f);
        overlayPage.setVisibility(View.GONE);
        updatePanelKeyStates();
    }

    /** Header plate: model silk, project name, settings key, screws. */
    private View buildTopBar() {
        Themes.Theme t = theme();
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(tabBarBg());
        bar.setElevation(dp(2));
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));
        View screwL = new View(this);
        screwL.setBackground(Material.screw(t, density(), 32f));
        bar.addView(screwL, new LinearLayout.LayoutParams(dp(14), dp(14)));
        TextView plate = silkLabel("utAIte WR-25");
        plate.setPadding(dp(10), 0, dp(8), 0);
        plate.setTextSize(12);
        // Hidden demo entry: tap the model plate 5 times to generate a
        // synthetic detuned vocal lane (for trying Edit without a take).
        plate.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - plateTapMs > 2500) plateTapCount = 0;
            plateTapMs = now;
            if (++plateTapCount >= 5) {
                plateTapCount = 0;
                addDemoVocalLane();
            }
        });
        bar.addView(plate);
        projectLabel = new TextView(this);
        projectLabel.setTextSize(11);
        projectLabel.setTextColor(t.muted);
        projectLabel.setSingleLine(true);
        projectLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        projectLabel.setGravity(Gravity.END);
        projectLabel.setPadding(dp(6), 0, dp(8), 0);
        bar.addView(projectLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        updateProjectLabel();
        Button hamburger = new Button(this);
        hamburger.setText("設定");
        hamburger.setTextSize(13);
        hamburger.setAllCaps(false);
        hamburger.setTextColor(buttonTextColors(t.keyText));
        hamburger.setBackground(secondaryBg());
        flatButton(hamburger);
        hamburger.setPadding(0, 0, 0, dp(4));
        settingsKeyRef = hamburger;
        hamburger.setContentDescription("設定を開く。再度押すと閉じる");
        hamburger.setOnClickListener(v -> togglePanel("settings"));
        addPressMotion(hamburger);
        bar.addView(hamburger, new LinearLayout.LayoutParams(dp(76), dp(48)));
        View screwR = new View(this);
        screwR.setBackground(Material.screw(t, density(), 97f));
        LinearLayout.LayoutParams screwLp =
                new LinearLayout.LayoutParams(dp(14), dp(14));
        screwLp.leftMargin = dp(8);
        bar.addView(screwR, screwLp);
        return bar;
    }

    /** Tabs are gone; kept only so old call sites open the right panel. */
    private void selectTab(int idx, boolean animate) {
        currentTab = Math.max(0, Math.min(3, idx));
        if (currentTab == TAB_HISTORY) {
            togglePanel("project");
        } else if (currentTab == TAB_EXPORT) {
            togglePanel("export");
        }
    }

    private void openSettings() {
        if (settingsPage == null) return;
        if (overlayOpen) closeOverlay();
        settingsOpen = true;
        openPanel = "settings";
        settingsPage.animate().cancel();
        settingsPage.setAlpha(1f);
        settingsPage.setVisibility(View.VISIBLE);
        settingsPage.setTranslationX(dp(24));
        settingsPage.animate().translationX(0f).setDuration(140)
                .setInterpolator(new DecelerateInterpolator()).start();
        updatePanelKeyStates();
    }

    private void closeSettings() {
        if (settingsPage == null) return;
        settingsOpen = false;
        if ("settings".equals(openPanel)) openPanel = "";
        settingsPage.animate().cancel();
        settingsPage.setTranslationX(0f);
        settingsPage.setAlpha(1f);
        settingsPage.setVisibility(View.GONE);
        updatePanelKeyStates();
    }

    // ---- duplicated record/MIX display sync helpers ----

    private WaveformView[] waveforms() {
        if (mixWaveform == null) return new WaveformView[]{waveform};
        return new WaveformView[]{waveform, mixWaveform};
    }

    private void setWaveformPeaks(float[] peaks) {
        for (WaveformView w : waveforms()) if (w != null) w.setPeaks(peaks);
    }

    private void setWaveformPlayFraction(float fraction) {
        for (WaveformView w : waveforms()) if (w != null) w.setPlayFraction(fraction);
    }

    private void setWaveformTrim(float start, float end) {
        for (WaveformView w : waveforms()) if (w != null) w.setTrim(start, end);
    }

    private void setWaveformLive(boolean live) {
        for (WaveformView w : waveforms()) if (w != null) w.setLive(live);
    }

    private void setTimeText(String text) {
        if (timeLabel != null) timeLabel.setText(text);
        if (mixTimeLabel != null) mixTimeLabel.setText(text);
    }

    private void setStatusText(String text) {
        // Record-tab status only. MIX has its own label (updated in
        // updateControls) so it never shows record-only instructions.
        if (statusLabel != null) statusLabel.setText(text);
    }

    private void applyTheme(int baseIndex, int accentIndex) {
        int base = Themes.clampBase(baseIndex);
        int accent = Themes.clampAccent(accentIndex);
        if (base == themeBaseIndex && accent == themeAccentIndex) return;
        themeBaseIndex = base;
        themeAccentIndex = accent;
        persistTheme();
        if (!loadingProject) markDirty();
        boolean wasPlaying = playing;
        int pos = playPosFrames;
        if (wasPlaying) pausePlayback();
        boolean wasFlowOpen = flowOpen;
        setContentView(buildUi());
        playPosFrames = pos;
        if (mixPcm != null) refreshWaveformForMix();
        updateControls();
        if (wasFlowOpen) openFlow(flow.step);
        if (wasPlaying) startPlayback();
    }

    /** Export option row: fixed silk label + LED radio group. */
    private View exportOptionRow(String label, View group) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(13);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(theme().text);
        name.setSingleLine(true);
        row.addView(name, new LinearLayout.LayoutParams(
                dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(group, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setMinimumHeight(dp(56));
        return row;
    }

    private LinearLayout.LayoutParams weightedLp48(int leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        lp.leftMargin = leftMargin;
        return lp;
    }

    private View videoFormatGroup() {
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.HORIZONTAL);
        List<Formats.VideoFormatInfo> formats = Formats.videoFormats();
        String firstAvailable = null;
        for (int i = 0; i < formats.size(); i++) {
            Formats.VideoFormatInfo f = formats.get(i);
            if (f.available && firstAvailable == null) firstAvailable = f.id;
            RadioButton radio = formatRadio(
                    f.available ? f.label : f.label + "⊘", 300 + i, f.available);
            group.addView(radio);
            if (f.id.equals(videoFormatId) && f.available) group.check(300 + i);
        }
        if (group.getCheckedRadioButtonId() == -1 && firstAvailable != null) {
            videoFormatId = firstAvailable;
            for (int i = 0; i < formats.size(); i++) {
                if (formats.get(i).id.equals(firstAvailable)) group.check(300 + i);
            }
        }
        group.setOnCheckedChangeListener((g, id) -> {
            videoFormatId = formats.get(id - 300).id;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(PREF_VIDEO_FMT_DEFAULT, videoFormatId)
                    .apply();
            markDirty();
            updateControls();
        });
        return group;
    }

    private View audioFormatGroup() {
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.HORIZONTAL);
        List<Formats.AudioFormatInfo> formats = Formats.audioFormats();
        String firstAvailable = null;
        for (int i = 0; i < formats.size(); i++) {
            Formats.AudioFormatInfo f = formats.get(i);
            if (f.available && firstAvailable == null) firstAvailable = f.id;
            RadioButton radio = formatRadio(
                    f.available ? f.label : f.label + "⊘", 200 + i, f.available);
            group.addView(radio);
            if (f.id.equals(audioFormatId) && f.available) group.check(200 + i);
        }
        if (group.getCheckedRadioButtonId() == -1 && firstAvailable != null) {
            audioFormatId = firstAvailable;
            for (int i = 0; i < formats.size(); i++) {
                if (formats.get(i).id.equals(firstAvailable)) group.check(200 + i);
            }
        }
        group.setOnCheckedChangeListener((g, id) -> {
            audioFormatId = formats.get(id - 200).id;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(PREF_AUDIO_FMT_DEFAULT, audioFormatId)
                    .apply();
            markDirty();
            updateControls();
        });
        return group;
    }

    private TextView reasonLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(13);
        label.setTextColor(theme().muted);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return label;
    }

    private RadioButton formatRadio(String label, int id, boolean enabled) {
        RadioButton radio = new RadioButton(this);
        radio.setId(id);
        radio.setText(label);
        radio.setTextSize(13);
        radio.setSingleLine(true);
        radio.setTextColor(buttonTextColors(theme().text));
        styleRadio(radio);
        radio.setEnabled(enabled);
        radio.setPadding(dp(2), dp(12), dp(8), dp(12));
        radio.setMinimumHeight(dp(48));
        markCheckedRadio(radio);
        return radio;
    }

    /** Checked radio reads bold + underlined, never by LED colour alone. */
    private void markCheckedRadio(RadioButton radio) {
        radio.setOnCheckedChangeListener((b, checked) -> {
            b.setTypeface(checked ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            b.setPaintFlags(checked
                    ? b.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    : b.getPaintFlags() & ~android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        });
    }

    private RadioButton aspectRadio(String label, int id) {
        RadioButton radio = new RadioButton(this);
        radio.setId(id);
        radio.setText(label);
        radio.setTextSize(13);
        radio.setSingleLine(true);
        radio.setTextColor(buttonTextColors(theme().text));
        styleRadio(radio);
        radio.setPadding(dp(2), dp(12), dp(8), dp(12));
        radio.setMinimumHeight(dp(48));
        markCheckedRadio(radio);
        return radio;
    }

    // ---------------------------------------------------------- track UI

    /**
     * Track lanes: only used lanes exist. Each lane is a channel
     * strip — REC arm (selected lane lit red), mini waveform, mute /
     * solo keys, and an inline volume fader that is never hidden
     * behind a mode switch. Detail editing expands from the lane.
     */
    private void rebuildTrackUi() {
        if (trackListLayout == null) return;
        playbackSnapshot = new ArrayList<>(tracks);
        Themes.Theme t = theme();
        trackListLayout.removeAllViews();
        // LCD sizing (v2.8.0): empty state caps the LCD and gives the
        // area to start actions + recent projects; with lanes the
        // LCD flexes but never below its 120dp floor because lanes
        // compress first (see below).
        if (waveform != null && waveform.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams wlp =
                    (LinearLayout.LayoutParams) waveform.getLayoutParams();
            if (tracks.isEmpty()) {
                wlp.height = dp(216);
                wlp.weight = 0;
            } else {
                wlp.height = 0;
                wlp.weight = 1f;
            }
            waveform.setLayoutParams(wlp);
        }
        if (tracks.isEmpty()) {
            buildEmptyState(t);
            if (addRowLayout != null) addRowLayout.setVisibility(View.GONE);
            rebuildTrackEditor();
            return;
        }
        if (addRowLayout != null) addRowLayout.setVisibility(View.VISIBLE);
        if (selectedTrack < 0 || selectedTrack >= tracks.size()) selectedTrack = 0;
        // With 3-4 lanes only the selected lane carries the volume
        // fader row; the rest are single 52dp strips. That keeps
        // four lanes + add row inside the screen with a real LCD.
        boolean compact = tracks.size() >= 3;

        for (int i = 0; i < tracks.size(); i++) {
            final int idx = i;
            Mixer.Track track = tracks.get(i);
            boolean selected = idx == selectedTrack;
            boolean expanded = !compact || selected;
            LinearLayout lane = new LinearLayout(this);
            lane.setOrientation(LinearLayout.VERTICAL);
            lane.setBackground(cardBg(selected));
            lane.setPadding(dp(8), dp(2), dp(8), dp(2));
            LinearLayout.LayoutParams laneLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) laneLp.topMargin = dp(5);

            LinearLayout row1 = new LinearLayout(this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setGravity(Gravity.CENTER_VERTICAL);
            Button arm = new Button(this);
            arm.setText("● " + (idx + 1));
            arm.setTextSize(14);
            arm.setTypeface(Typeface.DEFAULT_BOLD);
            arm.setAllCaps(false);
            arm.setSingleLine(true);
            if (selected) {
                arm.setPaintFlags(arm.getPaintFlags()
                        | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            }
            arm.setTextColor(buttonTextColors(selected
                    ? Color.rgb(255, 92, 76) : t.keyText));
            arm.setBackground(chipBg(selected));
            arm.setContentDescription("レーン" + (idx + 1) + "を選択"
                    + (selected ? "中" : ""));
            flatButton(arm);
            arm.setOnClickListener(v -> {
                selectedTrack = idx;
                rebuildTrackUi();
            });
            addPressMotion(arm);
            row1.addView(arm, new LinearLayout.LayoutParams(dp(52), dp(48)));
            TextView name = new TextView(this);
            name.setText(track.name + "\n"
                    + TrackRole.label(track.role) + " "
                    + WaveMath.formatTime(track.pcm.length / (double) SAMPLE_RATE));
            name.setMaxLines(2);
            name.setTextSize(11);
            name.setTypeface(selected ? Typeface.DEFAULT_BOLD
                    : Typeface.DEFAULT);
            name.setTextColor(t.text);
            name.setSingleLine(false);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(dp(6), 0, dp(2), 0);
            name.setOnClickListener(v -> {
                selectedTrack = idx;
                rebuildTrackUi();
            });
            row1.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            WaveformView mini = new WaveformView(this);
            mini.setTheme(t);
            mini.setMini(true);
            mini.setPeaks(WaveMath.rmsPeaks(track.pcm, 72));
            mini.setContentDescription(track.name + "の波形");
            mini.setOnClickListener(v -> {
                selectedTrack = idx;
                rebuildTrackUi();
            });
            LinearLayout.LayoutParams miniLp =
                    new LinearLayout.LayoutParams(dp(56), dp(40));
            miniLp.leftMargin = dp(4);
            row1.addView(mini, miniLp);
            Button mute = toggleChip("M", track.mute);
            mute.setContentDescription(track.name + "をミュート"
                    + (track.mute ? "中" : ""));
            mute.setOnClickListener(v -> {
                track.mute = !track.mute;
                rebuildTrackUi();
                scheduleRender();
            });
            LinearLayout.LayoutParams muteLp =
                    new LinearLayout.LayoutParams(dp(48), dp(48));
            muteLp.leftMargin = dp(5);
            row1.addView(mute, muteLp);
            Button solo = toggleChip("S", track.solo);
            solo.setContentDescription(track.name + "をソロ"
                    + (track.solo ? "中" : ""));
            solo.setOnClickListener(v -> {
                track.solo = !track.solo;
                rebuildTrackUi();
                scheduleRender();
            });
            LinearLayout.LayoutParams soloLp =
                    new LinearLayout.LayoutParams(dp(48), dp(48));
            soloLp.leftMargin = dp(5);
            row1.addView(solo, soloLp);
            Button delete = toggleChip("✕", false);
            delete.setTextSize(14);
            delete.setContentDescription(track.name + "のレーンを削除");
            delete.setOnClickListener(v -> deleteLane(idx));
            LinearLayout.LayoutParams deleteLp =
                    new LinearLayout.LayoutParams(dp(48), dp(48));
            deleteLp.leftMargin = dp(5);
            row1.addView(delete, deleteLp);
            lane.addView(row1);
            lane.setOnLongClickListener(v -> {
                String[] items = {"レーンを削除", "役割を変更（現在: "
                        + TrackRole.label(track.role) + "）", "編集を開く"};
                new AlertDialog.Builder(this)
                        .setTitle(track.name)
                        .setItems(items, (d, which) -> {
                            if (which == 0) {
                                deleteLane(idx);
                            } else if (which == 1) {
                                track.role = TrackRole.next(track.role);
                                rebuildTrackUi();
                                scheduleRender();
                            } else {
                                selectedTrack = idx;
                                rebuildTrackUi();
                                enterEditMode();
                            }
                        })
                        .show();
                return true;
            });

            if (expanded) {
                // Inline volume fader on the working lane.
                LinearLayout row2 = new LinearLayout(this);
                row2.setOrientation(LinearLayout.HORIZONTAL);
                row2.setGravity(Gravity.CENTER_VERTICAL);
                TextView volLabel = silkLabel("VOL");
                row2.addView(volLabel, new LinearLayout.LayoutParams(
                        dp(34), ViewGroup.LayoutParams.WRAP_CONTENT));
                SeekBar vol = new SeekBar(this);
                vol.setMax(72);
                vol.setProgress((int) Math.round((track.gainDb + 24) * 2));
                styleSeekBar(vol);
                vol.setPadding(dp(14), dp(11), dp(14), dp(11));
                vol.setContentDescription(track.name + "の音量");
                TextView volValue = new TextView(this);
                volValue.setText(String.format(Locale.US, "%+.1f dB", track.gainDb));
                volValue.setTextSize(12);
                volValue.setTypeface(Typeface.MONOSPACE);
                volValue.setTextColor(t.text);
                volValue.setGravity(Gravity.END);
                volValue.setSingleLine(true);
                vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                        track.gainDb = p / 2.0 - 24;
                        volValue.setText(String.format(Locale.US, "%+.1f dB",
                                track.gainDb));
                        if (user) scheduleRender();
                    }
                    @Override public void onStartTrackingTouch(SeekBar b) {}
                    @Override public void onStopTrackingTouch(SeekBar b) {}
                });
                row2.addView(vol, new LinearLayout.LayoutParams(
                        0, dp(48), 1f));
                row2.addView(volValue, new LinearLayout.LayoutParams(
                        dp(60), ViewGroup.LayoutParams.WRAP_CONTENT));
                if (TrackRole.isVocalLike(track.role)) {
                    Button editKey = secondaryButton("ピッチ");
                    editKey.setTextSize(13);
                    editKey.setSingleLine(true);
                    editKey.setContentDescription(track.name + "のピッチ編集を開く");
                    editKey.setOnClickListener(v -> {
                        selectedTrack = idx;
                        rebuildTrackUi();
                        enterEditMode();
                    });
                    LinearLayout.LayoutParams editLp =
                            new LinearLayout.LayoutParams(dp(56), dp(48));
                    editLp.leftMargin = dp(6);
                    row2.addView(editKey, editLp);
                }
                Button adjust = secondaryButton("調整");
                adjust.setTextSize(13);
                adjust.setSingleLine(true);
                adjust.setContentDescription(track.name + "の詳細調整を開く");
                adjust.setOnClickListener(v -> {
                    boolean sameLaneOpen = "detail0".equals(openPanel)
                            && selectedTrack == idx;
                    selectedTrack = idx;
                    rebuildTrackUi();
                    if (sameLaneOpen) closeOverlay();
                    else showDetail(0);
                });
                LinearLayout.LayoutParams adjLp =
                        new LinearLayout.LayoutParams(dp(60), dp(48));
                adjLp.leftMargin = dp(6);
                row2.addView(adjust, adjLp);
                lane.addView(row2);
            }
            trackListLayout.addView(lane, laneLp);
        }
        rebuildTrackEditor();
    }

    /**
     * Empty studio: REC in the transport is the one record key, so
     * the centre offers the other two ways in — import an
     * accompaniment, or reopen a recent project — with no void.
     */
    private void buildEmptyState(Themes.Theme t) {
        Button flowStart = primaryButton("歌ってみたを作る");
        flowStart.setTextSize(17);
        flowStart.setSingleLine(true);
        flowStart.setContentDescription(
                "伴奏から投稿用動画まで一気通貫で作る");
        flowStart.setOnClickListener(v -> openFlow(0));
        LinearLayout.LayoutParams flowStartLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        flowStartLp.bottomMargin = dp(8);
        trackListLayout.addView(flowStart, flowStartLp);
        List<ProjectStore.ProjectInfo> recent =
                ProjectStore.listProjects(projectsRoot(), false);
        trackListLayout.addView(sectionLabel("最近のプロジェクト"));
        if (recent.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("保存済みプロジェクトなし\n"
                    + "「歌ってみたを作る」か、下のRECで録音を"
                    + "始められます");
            none.setLineSpacing(0f, 1.4f);
            none.setTextSize(13);
            none.setTextColor(t.muted);
            none.setSingleLine(true);
            none.setPadding(0, dp(6), 0, dp(10));
            trackListLayout.addView(none);
            return;
        }
        SimpleDateFormat dateFmt =
                new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN);
        int shown = Math.min(3, recent.size());
        for (int i = 0; i < shown; i++) {
            ProjectStore.ProjectInfo info = recent.get(i);
            final String id = info.data.id;
            Button row = secondaryButton(info.data.name + "　"
                    + dateFmt.format(new Date(info.data.updatedAtMs))
                    + "・トラック" + info.data.tracks.size() + "本");
            row.setTextSize(13);
            row.setSingleLine(true);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            row.setPadding(dp(14), 0, dp(14), 0);
            row.setContentDescription(info.data.name + "を開く");
            row.setOnClickListener(v -> onOpenProject(id));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            if (i > 0) rowLp.topMargin = dp(6);
            trackListLayout.addView(row, rowLp);
        }
    }

    /** Mute/solo toggle: ink-filled when active so state reads at a glance. */
    private Button toggleChip(String text, boolean active) {
        Themes.Theme t = theme();
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(16);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setAllCaps(false);
        button.setTextColor(buttonTextColors(active ? t.onInk : t.keyText));
        button.setBackground(chipBg(active));
        if (active) {
            button.setPaintFlags(button.getPaintFlags()
                    | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        }
        flatButton(button);
        addPressMotion(button);
        return button;
    }

    /** Editor slider row that shares leftover page height. */
    private void addEditorSlider(View row) {
        editorPageContainer.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void rebuildTrackEditor() {
        trackEditorLayout.removeAllViews();
        if (selectedTrack < 0 || selectedTrack >= tracks.size()) return;
        Mixer.Track track = tracks.get(selectedTrack);
        Themes.Theme t = theme();
        // Two pages, balanced against the 485dp detail budget
        // (v2.8.0): page 1 = presets (2 rows of 4) + volume/pan/EQ,
        // page 2 = finish/space sliders + noise reduction. The role
        // key shares the segment row; lane deletion lives on the
        // lane's own ✕ key only. The overlay title names the track.
        if ("detail0".equals(openPanel) && overlayTitle != null) {
            overlayTitle.setText("「" + track.name + "」の調整");
        }
        if (editorPage > 2) editorPage = 0;
        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setGravity(Gravity.CENTER_VERTICAL);
        segRow.setPadding(0, dp(6), 0, 0);
        LinearLayout editorSeg = new LinearLayout(this);
        editorSeg.setOrientation(LinearLayout.HORIZONTAL);
        editorSeg.setBackground(Material.channel(t, density(), dp(4)));
        editorSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] editorLabels = {"基本", "効果", "自動化"};
        for (int i = 0; i < 3; i++) {
            final int page = i;
            Button key = new Button(this);
            key.setText(editorLabels[i]);
            key.setTextSize(13);
            key.setAllCaps(false);
            key.setSingleLine(true);
            flatButton(key);
            boolean active = editorPage == page;
            key.setBackground(active ? Material.selectorKnob(t, density())
                    : rippleBg(Color.TRANSPARENT, dp(3)));
            key.setTextColor(active ? t.keyText : t.muted);
            key.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            key.setOnClickListener(v -> {
                editorPage = page;
                rebuildTrackEditor();
            });
            addPressMotion(key);
            editorSeg.addView(key, new LinearLayout.LayoutParams(0, dp(48), 1f));
        }
        segRow.addView(editorSeg, new LinearLayout.LayoutParams(0, dp(54), 1f));
        Button roleKey = secondaryButton("役割: " + TrackRole.label(track.role));
        roleKey.setTextSize(12);
        roleKey.setSingleLine(true);
        roleKey.setContentDescription("役割を変更。伴奏はピッチ補正対象外");
        roleKey.setOnClickListener(v -> {
            track.role = TrackRole.next(track.role);
            rebuildTrackUi();
            scheduleRender();
        });
        LinearLayout.LayoutParams roleLp =
                new LinearLayout.LayoutParams(dp(118), dp(48));
        roleLp.leftMargin = dp(8);
        segRow.addView(roleKey, roleLp);
        trackEditorLayout.addView(segRow);
        editorPageContainer = new LinearLayout(this);
        editorPageContainer.setOrientation(LinearLayout.VERTICAL);
        trackEditorLayout.addView(editorPageContainer,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (editorPage == 0) {
            // Presets: built-ins + user presets + save key, 4 per row.
            // At most two rows (8 keys) so the page can never overflow;
            // extra user presets stay saved and rotate in by recency
            // of the list order (newest last, shown first).
            java.util.List<Button> presetKeys = new java.util.ArrayList<>();
            for (Presets.Preset preset : Presets.builtIns()) {
                presetKeys.add(presetChip(preset, false));
            }
            java.util.List<Presets.Preset> userShown =
                    new java.util.ArrayList<>(userPresets);
            java.util.Collections.reverse(userShown);
            for (Presets.Preset preset : userShown) {
                if (presetKeys.size() >= 7) break;
                presetKeys.add(presetChip(preset, true));
            }
            Button savePreset = new Button(this);
            savePreset.setText("＋ 保存");
            savePreset.setTextSize(13);
            savePreset.setAllCaps(false);
            savePreset.setSingleLine(true);
            savePreset.setContentDescription("現在の設定をプリセットとして保存");
            savePreset.setTextColor(buttonTextColors(t.keyText));
            savePreset.setBackground(secondaryBg());
            flatButton(savePreset);
            savePreset.setOnClickListener(v -> showNameDialog("プリセット名",
                    track.name + "の設定", name -> {
                        Presets.Preset preset = Presets.Preset.fromTrack(name, track);
                        userPresets.removeIf(pr -> pr.name.equals(name));
                        userPresets.add(preset);
                        persistUserPresets();
                        rebuildTrackEditor();
                        toast("プリセット「" + name + "」を保存しました");
                    }));
            addPressMotion(savePreset);
            presetKeys.add(savePreset);
            for (int i = 0; i < presetKeys.size(); i += 4) {
                LinearLayout presetRow = new LinearLayout(this);
                presetRow.setOrientation(LinearLayout.HORIZONTAL);
                presetRow.setPadding(0, dp(6), 0, 0);
                for (int j = i; j < Math.min(i + 4, presetKeys.size()); j++) {
                    Button key = presetKeys.get(j);
                    key.setSingleLine(true);
                    key.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            0, dp(48), 1f);
                    if (j > i) lp.leftMargin = dp(6);
                    presetRow.addView(key, lp);
                }
                editorPageContainer.addView(presetRow);
            }
            addEditorSlider(bigSliderRow("音量", 0, 72,
                    (int) Math.round((track.gainDb + 24) * 2),
                    v -> String.format(Locale.US, "%+.1f dB", v / 2.0 - 24),
                    v -> { track.gainDb = v / 2.0 - 24; scheduleRender(); }));
            addEditorSlider(bigSliderRow("パン", 0, 100,
                    (int) Math.round(track.pan * 50) + 50,
                    v -> v == 50 ? "中央" : (v < 50 ? "L" + (50 - v) : "R" + (v - 50)),
                    v -> { track.pan = (v - 50) / 50.0; scheduleRender(); }));
            addEditorSlider(sliderRow("低音", 0, 24,
                    (int) Math.round(track.eqLowDb) + 12,
                    v -> String.format(Locale.US, "%+d dB", v - 12),
                    v -> { track.eqLowDb = v - 12; scheduleRender(); }));
            addEditorSlider(sliderRow("中音", 0, 24,
                    (int) Math.round(track.eqMidDb) + 12,
                    v -> String.format(Locale.US, "%+d dB", v - 12),
                    v -> { track.eqMidDb = v - 12; scheduleRender(); }));
            addEditorSlider(sliderRow("高音", 0, 24,
                    (int) Math.round(track.eqHighDb) + 12,
                    v -> String.format(Locale.US, "%+d dB", v - 12),
                    v -> { track.eqHighDb = v - 12; scheduleRender(); }));
            addEditorSlider(sliderRow("開始位置", 0, 100,
                    track.offsetMs / 10 + 50,
                    v -> String.format(Locale.US, "%+d ms", (v - 50) * 10),
                    v -> { track.offsetMs = (v - 50) * 10; scheduleRender(); }));
        } else if (editorPage == 1) {
            addEditorSlider(sliderRow("コンプ", 0, 100,
                    (int) Math.round(track.comp * 100),
                    v -> v + "%",
                    v -> { track.comp = v / 100.0; scheduleRender(); }));
            addEditorSlider(sliderRow("ディエッサー", 0, 100,
                    (int) Math.round(track.deess * 100),
                    v -> v + "%",
                    v -> { track.deess = v / 100.0; scheduleRender(); }));
            addEditorSlider(sliderRow("サチュレーション", 0, 100,
                    (int) Math.round(track.saturation * 100),
                    v -> v + "%",
                    v -> { track.saturation = v / 100.0; scheduleRender(); }));
            addEditorSlider(sliderRow("ダブラー", 0, 100,
                    (int) Math.round(track.doubler * 100),
                    v -> v + "%",
                    v -> { track.doubler = v / 100.0; scheduleRender(); }));
            addEditorSlider(sliderRow("リバーブ", 0, 100,
                    (int) Math.round(track.reverb * 100),
                    v -> v + "%",
                    v -> { track.reverb = v / 100.0; scheduleRender(); }));
            addEditorSlider(sliderRow("ディレイ", 0, 100,
                    (int) Math.round(track.delay * 100),
                    v -> v + "%",
                    v -> { track.delay = v / 100.0; scheduleRender(); }));
            buildNoiseReduceSection(track);
        } else {
            buildAutomationTakePage(track);
        }
    }

    /**
     * Noise reduction for the selected track, compact form: one
     * section line carrying the A/B state, then strength + apply.
     * Non-destructive: the original PCM is kept, processed PCM
     * replaces track.pcm only while applied, A/B toggles between
     * the two, undo restores the original for good.
     */
    private void buildNoiseReduceSection(Mixer.Track track) {
        boolean applied = nrProcessed.containsKey(track)
                && track.pcm == nrProcessed.get(track);
        boolean hasProcessed = nrProcessed.containsKey(track);
        int strengthPct = nrStrength.getOrDefault(track, 60);
        editorPageContainer.addView(sectionLabel(hasProcessed
                ? "ノイズ除去（" + (applied ? "処理後を再生中" : "原音を再生中") + "）"
                : "ノイズ除去"));
        final int[] strengthBox = {strengthPct};
        addEditorSlider(sliderRow("強さ", 0, 100, strengthPct,
                v -> v + "%",
                v -> {
                    strengthBox[0] = v;
                    nrStrength.put(track, v);
                }));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, 0);
        Button applyButton = primaryButton(hasProcessed ? "この強さで再処理" : "ノイズ除去を適用");
        applyButton.setTextSize(14);
        applyButton.setSingleLine(true);
        applyButton.setOnClickListener(v -> applyNoiseReduce(track, strengthBox[0]));
        row.addView(applyButton, weightedLp48(0));
        if (hasProcessed) {
            Button abButton = secondaryButton(applied ? "原音を聴く" : "処理後を聴く");
            abButton.setTextSize(13);
            abButton.setSingleLine(true);
            abButton.setOnClickListener(v -> {
                track.pcm = applied ? nrOriginals.get(track) : nrProcessed.get(track);
                track.pcmDirty = true;
                rebuildTrackUi();
                scheduleRender();
            });
            row.addView(abButton, weightedLp48(dp(8)));
            Button undoButton = secondaryButton("取り消し");
            undoButton.setTextSize(13);
            undoButton.setSingleLine(true);
            undoButton.setOnClickListener(v -> {
                track.pcm = nrOriginals.get(track);
                track.pcmDirty = true;
                nrOriginals.remove(track);
                nrProcessed.remove(track);
                rebuildTrackUi();
                scheduleRender();
                toast("ノイズ除去を取り消しました");
            });
            row.addView(undoButton, weightedLp48(dp(8)));
        }
        editorPageContainer.addView(row);
    }

    private void applyNoiseReduce(Mixer.Track track, int strengthPct) {
        if (track.pcm == null || track.pcm.length == 0) return;
        // Always process from the original so re-processing at a new
        // strength does not stack reductions.
        short[] source = nrOriginals.getOrDefault(track, track.pcm);
        setStatusText("ノイズ除去中…");
        new Thread(() -> {
            short[] processed = NoiseReduce.process(
                    source, SAMPLE_RATE, strengthPct / 100.0);
            handler.post(() -> {
                nrOriginals.put(track, source);
                nrProcessed.put(track, processed);
                nrStrength.put(track, strengthPct);
                track.pcm = processed;
                track.pcmDirty = true;
                rebuildTrackUi();
                scheduleRender();
                setStatusText("ノイズ除去を適用しました（強さ" + strengthPct + "%）");
            });
        }, "noise-reduce").start();
    }

    // ---------------------------------------------------------- pitch UI

    private void showPitch(Pitch.Result r) {
        if (pitchNoteLabel == null) return;
        if (r != null && r.voiced) {
            pitchNoteLabel.setText(r.noteName);
            pitchDetailLabel.setText(String.format(Locale.US,
                    "%.1f Hz / %+dセント%s", r.freqHz, Math.round(r.cents),
                    Math.abs(r.cents) <= 10 ? "（合ってる）" : ""));
            centsMeter.setPitch(r.cents, true);
            if (waveform != null) {
                waveform.setTuner(r.cents, true, r.noteName, currentLevel);
            }
        } else {
            pitchNoteLabel.setText("--");
            pitchDetailLabel.setText("音高: 録音・再生中に表示");
            centsMeter.setPitch(0, false);
            if (waveform != null) {
                waveform.setTuner(0, false, "--", currentLevel);
            }
        }
    }

    /** Throttled live pitch from the recording tail or playback head. */
    private void maybeUpdatePitch(short[] pcm, int offset) {
        long now = System.currentTimeMillis();
        if (now - lastPitchUpdateMs < 100) return;
        lastPitchUpdateMs = now;
        if (pcm == null || offset < 0 || offset >= pcm.length) return;
        int len = Math.min(Pitch.FRAME_SIZE, pcm.length - offset);
        if (len < Pitch.FRAME_SIZE / 2) return;
        showPitch(Pitch.estimate(pcm, offset, len, SAMPLE_RATE));
    }

    private Button presetChip(Presets.Preset preset, boolean isUser) {
        Themes.Theme t = theme();
        Button chip = new Button(this);
        chip.setText(isUser ? "★ " + preset.name : preset.name);
        chip.setTextSize(12);
        chip.setPadding(dp(2), 0, dp(2), 0);
        chip.setAllCaps(false);
        chip.setTextColor(buttonTextColors(t.keyText));
        chip.setBackground(secondaryBg());
        flatButton(chip);
        chip.setOnClickListener(v -> {
            if (selectedTrack < 0 || selectedTrack >= tracks.size()) return;
            preset.applyTo(tracks.get(selectedTrack));
            rebuildTrackEditor();
            scheduleRender();
            toast("プリセット「" + preset.name + "」を適用");
        });
        if (isUser) {
            chip.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle("プリセットを削除")
                        .setMessage("「" + preset.name + "」を削除しますか？")
                        .setPositiveButton("削除", (d, w) -> {
                            userPresets.remove(preset);
                            persistUserPresets();
                            rebuildTrackEditor();
                        })
                        .setNegativeButton("キャンセル", null)
                        .show();
                return true;
            });
        }
        addPressMotion(chip);
        return chip;
    }

    private void persistUserPresets() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_USER_PRESETS, Presets.toJson(userPresets)).apply();
    }
    private interface SliderFormatter { String format(int value); }
    private interface SliderListener { void onChange(int value); }

    private View sliderRow(String label, int min, int max, int initial,
                           SliderFormatter formatter, SliderListener listener) {
        return sliderRowInternal(label, min, max, initial, formatter, listener, false);
    }

    private View bigSliderRow(String label, int min, int max, int initial,
                              SliderFormatter formatter, SliderListener listener) {
        return sliderRowInternal(label, min, max, initial, formatter, listener, true);
    }

    private View sliderRowInternal(String label, int min, int max, int initial,
                                   SliderFormatter formatter, SliderListener listener,
                                   boolean big) {
        Themes.Theme t = theme();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(big ? 52 : 48));
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(big ? 15 : 13);
        name.setTypeface(big ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        name.setTextColor(big ? t.text : t.muted);
        name.setSingleLine(true);
        row.addView(name, new LinearLayout.LayoutParams(dp(104),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(min, Math.min(max, initial)) - min);
        styleSeekBar(bar);
        bar.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView value = new TextView(this);
        value.setText(formatter.format(initial));
        value.setTextSize(big ? 15 : 13);
        value.setTypeface(Typeface.create(Typeface.MONOSPACE,
                big ? Typeface.BOLD : Typeface.NORMAL));
        value.setTextColor(t.text);
        value.setGravity(Gravity.END);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                int v = p + min;
                value.setText(formatter.format(v));
                if (user) listener.onChange(v);
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        row.addView(bar, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        value.setSingleLine(true);
        row.addView(value, new LinearLayout.LayoutParams(dp(60),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button smallButton(String text) {
        Button button = secondaryButton(text);
        button.setTextSize(13);
        return button;
    }

    private void addPressMotion(View view) {
        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    // Physical key sinks into the chassis.
                    v.animate().translationY(dp(2)).setDuration(60).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.animate().translationY(0f).setDuration(140)
                            .setInterpolator(new DecelerateInterpolator()).start();
                    break;
            }
            return false;
        });
    }

    private TextView sectionLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setLetterSpacing(0.05f);
        label.setTextColor(theme().text);
        label.setSingleLine(true);
        label.setPadding(0, dp(10), 0, dp(4));
        label.setBackground(engravedBg());
        return label;
    }
    private Button primaryButton(String text) {
        Themes.Theme t = theme();
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(buttonTextColors(t.onInk));
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(primaryBg());
        button.setAllCaps(false);
        button.setPadding(dp(6), 0, dp(6), 0);
        flatButton(button);
        addPressMotion(button);
        return button;
    }

    private Button secondaryButton(String text) {
        Themes.Theme t = theme();
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(buttonTextColors(t.keyText));
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(secondaryBg());
        button.setAllCaps(false);
        button.setPadding(dp(6), 0, dp(6), 0);
        flatButton(button);
        addPressMotion(button);
        return button;
    }

    /** No state-list lift; material shadow is baked into the drawable. */
    private void flatButton(Button button) {
        button.setElevation(0f);
        button.setStateListAnimator(null);
    }

    /** Enabled color + neutral-gray disabled color (never tinted). */
    private ColorStateList buttonTextColors(int enabledColor) {
        return new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{theme().disabledText, enabledColor});
    }

    /** CheckBox / RadioButton tint: ink when checked, gray otherwise. */
    private ColorStateList controlTint() {
        Themes.Theme t = theme();
        return new ColorStateList(
                new int[][]{
                        {-android.R.attr.state_enabled},
                        {android.R.attr.state_checked},
                        {}},
                new int[]{t.disabledText, t.text, t.muted});
    }

    // ---- Material surfaces (v2.4.1): texture from light/shade only.
    // Raised treatment (highlight + shadow) is reserved for physical
    // objects: primary buttons, the waveform panel, the record button.
    // Secondary surfaces get a gradient and a hairline, nothing more.

    /** Chassis faceplate the whole device is built on. */
    private Drawable groundBg() {
        return Material.chassis(theme(), density());
    }

    /** Top plate of the chassis, seam line along its lower edge. */
    private Drawable tabBarBg() {
        LayerDrawable layers = new LayerDrawable(new Drawable[]{
                Material.faceplate(theme(), density(), 0), engravedBg()});
        return layers;
    }

    /** Engraved rule: hairline with a light line just below it. */
    private Drawable engravedBg() {
        Themes.Theme t = theme();
        int light = Color.argb(t.dark ? 46 : 110, 255, 255, 255);
        return new EngravedRuleDrawable(t.hairline, light, dp(1));
    }

    private static final class EngravedRuleDrawable extends Drawable {
        private final Paint linePaint = new Paint();
        private final Paint lightPaint = new Paint();
        private final int linePx;

        EngravedRuleDrawable(int line, int light, int linePx) {
            linePaint.setColor(line);
            lightPaint.setColor(light);
            this.linePx = Math.max(1, linePx);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            canvas.drawRect(b.left, b.bottom - linePx * 2, b.right,
                    b.bottom - linePx, linePaint);
            canvas.drawRect(b.left, b.bottom - linePx, b.right, b.bottom,
                    lightPaint);
        }

        @Override public void setAlpha(int alpha) {
            linePaint.setAlpha(alpha);
            lightPaint.setAlpha(alpha);
        }

        @Override public void setColorFilter(ColorFilter f) {
            linePaint.setColorFilter(f);
            lightPaint.setColorFilter(f);
        }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private Drawable disabledSurface() {
        Themes.Theme t = theme();
        return Material.gradient(Material.shift(t.disabled, 0.025f),
                Material.shift(t.disabled, -0.035f), dp(2),
                Material.shift(t.hairline, -0.03f), dp(1));
    }

    private RippleDrawable withRipple(Drawable enabledSurface) {
        Themes.Theme t = theme();
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled},
                disabledSurface());
        states.addState(new int[]{}, enabledSurface);
        int ripple = t.dark ? Color.WHITE : t.text;
        return new RippleDrawable(ColorStateList.valueOf(
                Color.argb(36, Color.red(ripple), Color.green(ripple),
                        Color.blue(ripple))),
                states, roundedBg(Color.WHITE, dp(2)));
    }

    /** Primary key: black keycap with a side wall, sinks when pressed. */
    private Drawable primaryBg() {
        return Material.key(theme(), 1, density());
    }

    /** Secondary key: light keycap, printed label, side wall. */
    private Drawable secondaryBg() {
        return Material.key(theme(), 0, density());
    }

    /** Engaged key (loop / mute / solo): ink keycap, lit index line. */
    private Drawable chipBg(boolean active) {
        return Material.key(theme(), active ? 2 : 0, density());
    }

    /** Theme picker swatch: miniature of that colorway. */
    private Drawable themeChipBg(Themes.Theme th, boolean selected) {
        return Material.themeSwatch(th, selected, density());
    }

    /** Track row / history card: faceplate sheet on the chassis. */
    private Drawable cardBg(boolean selected) {
        Themes.Theme t = theme();
        if (selected) return Material.faceplate(t, density(), dp(3));
        int top = Material.shift(Material.chassisColor(t), 0.03f);
        int bottom = Material.shift(Material.chassisColor(t), -0.03f);
        return Material.gradient(top, bottom, dp(3),
                Material.shift(t.hairline, t.dark ? 0.03f : -0.06f), dp(1));
    }

    /** Segment LED meter in a recessed well (input level). */
    private LayerDrawable segmentMeterBg() {
        Themes.Theme t = theme();
        Drawable well = Material.meterWell(t, density());
        Drawable segments = Material.segmentMeter(t, density());
        ClipDrawable clipped = new ClipDrawable(segments, Gravity.LEFT,
                ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(
                new Drawable[]{well, clipped});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        return layers;
    }

    /** CheckBox as a physical toggle switch with ON/OFF silk print. */
    private void styleToggle(CheckBox box) {
        Themes.Theme t = theme();
        box.setTextColor(buttonTextColors(t.text));
        box.setTextSize(14);
        box.setButtonDrawable(Material.toggle(t, density()));
        box.setPadding(dp(4), 0, dp(4), 0);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setMinHeight(dp(48));
    }

    /** RadioButton as an LED selector. */
    private void styleRadio(RadioButton radio) {
        radio.setButtonDrawable(Material.radioLed(theme(), density()));
        radio.setGravity(Gravity.CENTER_VERTICAL);
        radio.setMinHeight(dp(48));
    }

    /** Text input: carved-in inset with an inner top shadow. */
    private Drawable inputBg() {
        Themes.Theme t = theme();
        int top = Material.shift(t.chassis, -0.075f);
        int bottom = Material.shift(t.chassis, -0.012f);
        return Material.inset(top, bottom,
                Material.shift(t.hairline, t.dark ? 0.04f : -0.05f), dp(2),
                Color.argb(t.dark ? 90 : 34, 0, 0, 0));
    }

    /** Record button face (matte ring, shaded disc, state mark). */
    private Drawable recordButtonBg(boolean recording) {
        float density = getResources().getDisplayMetrics().density;
        boolean enabled = recordButton == null || recordButton.isEnabled();
        return Material.recordButton(theme(), recording, enabled, density);
    }

    /** Slider / progress groove: inset track + gradient fill. */
    private LayerDrawable grooveBg(int fillColor, int trackHeightPx) {
        Themes.Theme t = theme();
        int trackTop = Material.shift(t.pale, -0.045f);
        int trackBottom = Material.shift(t.pale, 0.035f);
        Drawable track = Material.inset(trackTop, trackBottom,
                Material.shift(t.hairline, t.dark ? 0.04f : -0.05f),
                trackHeightPx / 2, Color.argb(t.dark ? 90 : 30, 0, 0, 0));
        Drawable fill = Material.gradient(
                Material.shift(fillColor, 0.09f),
                Material.shift(fillColor, -0.03f),
                trackHeightPx / 2, 0, 0);
        ClipDrawable clipped = new ClipDrawable(fill, Gravity.LEFT,
                ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(
                new Drawable[]{track, clipped});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        return layers;
    }

    /** Fader: recessed groove, printed tick scale, cap with index line. */
    private void styleSeekBar(SeekBar bar) {
        Themes.Theme t = theme();
        bar.setProgressDrawable(grooveBg(t.text, dp(5)));
        bar.setMinHeight(dp(5));
        bar.setMaxHeight(dp(5));
        bar.setBackground(Material.tickStrip(t, density(), dp(14)));
        StateListDrawable thumb = new StateListDrawable();
        thumb.addState(new int[]{-android.R.attr.state_enabled},
                Material.faderCap(t, false, dp(20), dp(30), density()));
        thumb.addState(new int[]{},
                Material.faderCap(t, true, dp(20), dp(30), density()));
        bar.setThumb(thumb);
        bar.setSplitTrack(false);
        bar.setThumbOffset(dp(10));
    }

    private LinearLayout.LayoutParams weightedLp(int leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        lp.leftMargin = leftMargin;
        return lp;
    }

    private RippleDrawable rippleBg(int color, int radiusPx) {
        int ripple = theme().dark ? Color.WHITE : theme().text;
        return new RippleDrawable(ColorStateList.valueOf(
                Color.argb(36, Color.red(ripple), Color.green(ripple),
                        Color.blue(ripple))),
                roundedBg(color, radiusPx),
                roundedBg(Color.WHITE, radiusPx));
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
        if (!playing && !recording && !editMode) {
            setStatusText(tracks.isEmpty() ? "RECで録音開始"
                    : "トラック " + tracks.size() + " 本");
        }
        if (editMode) updateEditBarState();
        boolean hasAudio = !tracks.isEmpty() && timelineFrames() > 0;
        boolean hasMix = mixPcm != null && mixFrames > 0;
        boolean canAddTrack = tracks.size() < MAX_TRACKS;
        if (flowKeyRef != null) {
            flowKeyRef.setVisibility(tracks.isEmpty()
                    ? View.GONE : View.VISIBLE);
        }
        pauseRecordButton.setEnabled(recording);
        playButton.setEnabled(hasAudio && !recording && !exporting);
        importButton.setEnabled(!recording && !exporting && canAddTrack);
        exportButton.setEnabled(hasMix && !recording && !exporting);
        shareVideoButton.setEnabled(lastVideoUri != null && !exporting);
        saveAudioButton.setEnabled(hasMix && !recording && !exporting);
        shareAudioButton.setEnabled(hasMix && !recording && !exporting);
        recordButton.setEnabled(!exporting && (recording || canAddTrack));
        if (exportKeyRef != null) {
            exportKeyRef.setEnabled(hasAudio && !recording && !exporting);
            exportKeyRef.setContentDescription(hasAudio
                    ? "書き出しシートを開く。再度押すと閉じる"
                    : "書き出し（音声なしのため不可）");
        }
        shareVideoButton.setText(lastVideoUri != null
                ? "動画を共有" : "動画を共有⊘");
        recordButton.setText("");
        recordButton.setContentDescription(recording ? "録音を停止" : "録音を開始");
        // Matte ink dot while idle, glossy red mark only while recording.
        recordButton.setBackground(recordButtonBg(recording));
        for (WaveformView w : waveforms()) {
            if (w != null) w.setRecLed(recording && !recordPaused);
        }
        if (trackEditorButton != null) {
            trackEditorButton.setEnabled(!tracks.isEmpty());
        }
        pauseRecordButton.setText(recordPaused ? "再開" : "一時停止");
        playButton.setText(playing ? "❚❚ 一時停止" : "▶ 再生");
        if (mixPlayButton != null) {
            mixPlayButton.setEnabled(playButton.isEnabled());
            mixPlayButton.setText(playButton.getText());
        }
        if (recordDot != null) {
            recordDot.setVisibility(recording ? View.VISIBLE : View.GONE);
            if (recording && recordDotPulse == null) {
                recordDotPulse = ObjectAnimator.ofFloat(recordDot, "alpha", 1f, 0.25f);
                recordDotPulse.setDuration(500);
                recordDotPulse.setRepeatMode(ValueAnimator.REVERSE);
                recordDotPulse.setRepeatCount(ValueAnimator.INFINITE);
                recordDotPulse.start();
            } else if (!recording && recordDotPulse != null) {
                recordDotPulse.cancel();
                recordDotPulse = null;
                recordDot.setAlpha(1f);
            }
        }
        if (exportDot != null) {
            exportDot.setVisibility(exporting ? View.VISIBLE : View.GONE);
        }
        updateTrimLabel();
        if (nextStepRow != null) {
            nextStepRow.setVisibility(
                    !tracks.isEmpty() && !recording ? View.VISIBLE : View.GONE);
        }
        if (mixEmptyCta != null) {
            mixEmptyCta.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (exportSummaryLabel != null) {
            if (tracks.isEmpty()) {
                exportSummaryLabel.setText(
                        "音声なし。録音か取り込みをしてください");
            } else {
                int[] trim = currentTrimFrames();
                double sec = Math.max(0, trim[1] - trim[0]) / (double) SAMPLE_RATE;
                String aspect = aspectId == 101 ? "1:1" : aspectId == 102 ? "16:9" : "9:16";
                exportSummaryLabel.setText("トラック" + tracks.size()
                        + "本 / " + WaveMath.formatTime(sec) + " / 動画 " + aspect
                        + " " + videoFormatId.toUpperCase(Locale.US)
                        + " / 音声 " + audioFormatId.toUpperCase(Locale.US));
            }
        }
        if (mixRecordButton != null) {
            mixRecordButton.setEnabled(!exporting && (recording || canAddTrack));
            mixRecordButton.setText(recording ? "■ 停止" : "● 重ね録り");
            mixRecordButton.setTextColor(buttonTextColors(
                    recording ? Color.rgb(220, 38, 38) : theme().text));
        }
        if (mixStatusLabel != null && !recording) {
            mixStatusLabel.setText(tracks.isEmpty() ? "トラックなし"
                    : "トラック " + tracks.size() + " 本");
        } else if (mixStatusLabel != null) {
            mixStatusLabel.setText("重ね録り中…");
        }
        if (flowRecordButton != null) {
            flowRecordButton.setText(recording ? "■ 止める" : "● 録音する");
            flowRecordButton.setEnabled(!exporting);
        }
        if (flowExportButton != null) {
            flowExportButton.setText(exporting
                    ? "書き出し中…（タップで中止）"
                    : "この見た目で動画を書き出す");
            flowExportButton.setEnabled(!tracks.isEmpty() && !recording);
        }
        if (flowExportProgress != null) {
            flowExportProgress.setVisibility(exporting
                    ? View.VISIBLE : View.GONE);
        }
    }

    // ------------------------------------------------------------ mixdown

    private final Runnable renderRunnable = this::renderMixNow;

    /**
     * Offline mixdown for waveform display / export / overdub.
     * Debounced so slider drags do not queue full renders, and it
     * never pauses playback: live preview runs through LiveMixer,
     * which reads parameters directly with smoothing.
     */
    private void scheduleRender() {
        mixStale = true;
        if (!loadingProject) markDirty();
        handler.removeCallbacks(renderRunnable);
        handler.postDelayed(renderRunnable, 250);
    }

    private void renderMixNow() {
        if (rendering) {
            renderQueued.set(true);
            return;
        }
        rendering = true;
        List<Mixer.Track> snapshot = new ArrayList<>(tracks);
        playbackSnapshot = snapshot;
        Mixer.Master masterSnapshot = new Mixer.Master();
        masterSnapshot.normalize = false; // applied below / loudness in Mixer
        masterSnapshot.fadeInSec = master.fadeInSec;
        masterSnapshot.fadeOutSec = master.fadeOutSec;
        masterSnapshot.glue = master.glue;
        masterSnapshot.limiter = master.limiter;
        masterSnapshot.loudness = master.loudness;
        masterSnapshot.targetLufs = master.targetLufs;
        masterSnapshot.eqLowDb = master.eqLowDb;
        masterSnapshot.eqMidDb = master.eqMidDb;
        masterSnapshot.eqHighDb = master.eqHighDb;
        final boolean normalize = master.normalize && !master.loudness;
        new Thread(() -> {
            float[] mixed = Mixer.render(snapshot, SAMPLE_RATE, masterSnapshot);
            float peak = 0f;
            for (float v : mixed) peak = Math.max(peak, Math.abs(v));
            // Live preview gain (ramped inside LiveMixer): match the
            // offline target — loudness -8.5 LUFS or peak -1 dB.
            if (masterSnapshot.loudness) {
                double lufs = Mixer.measureLufs(mixed, SAMPLE_RATE);
                double gain = Math.pow(10,
                        (masterSnapshot.targetLufs - lufs) / 20.0);
                if (peak > 0) gain = Math.min(gain, 0.89 / peak);
                liveNormGain = Math.max(0.05, Math.min(8.0, gain));
            } else {
                liveNormGain = peak > 0 ? 0.89 / peak : 1.0;
            }
            if (normalize && peak > 0) {
                float scale = 0.89f / peak;
                for (int i = 0; i < mixed.length; i++) mixed[i] *= scale;
            }
            short[] pcm16 = Mixer.toPcm16(mixed);
            handler.post(() -> {
                rendering = false;
                mixPcm = pcm16.length == 0 ? null : pcm16;
                mixFrames = pcm16.length / 2;
                if (mixPcm != null) {
                    refreshWaveformForMix();
                } else if (!playing) {
                    setWaveformPeaks(new float[0]);
                    setWaveformPlayFraction(-1f);
                    setTimeText("0:00 / 0:00");
                }
                updateControls();
                if (renderQueued.getAndSet(false)) scheduleRender();
                else mixStale = false;
            });
        }, "mixer").start();
    }

    private int timelineFrames() {
        int frames = LiveMixer.totalFrames(tracks, SAMPLE_RATE);
        return frames > 0 ? frames : mixFrames;
    }

    private void refreshWaveformForMix() {
        if (mixPcm == null || mixFrames == 0) return;
        setWaveformLive(false);
        setWaveformPeaks(WaveMath.peaksStereo(mixPcm, 0, mixFrames, 120));
        int[] trim = currentTrimFrames();
        setWaveformTrim(trim[0] / (float) timelineFrames(), trim[1] / (float) timelineFrames());
        setWaveformPlayFraction(playPosFrames / (float) Math.max(1, timelineFrames()));
        updateTimeLabel();
        updateTrimLabel();
    }

    private int[] currentTrimFrames() {
        int total = timelineFrames();
        if (total <= 0) return new int[]{0, 0};
        return WaveMath.trimFrames(total, trimStartPermille,
                trimEndPermille, SAMPLE_RATE / 10);
    }

    private void onSilenceCut() {
        if (mixPcm == null || mixFrames == 0) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        int[] range = Mixer.detectSilence(mixPcm, SAMPLE_RATE, -45, 120);
        trimStartPermille = (int) Math.round(range[0] * 1000.0 / mixFrames);
        trimEndPermille = (int) Math.round(range[1] * 1000.0 / mixFrames);
        markDirty();
        int[] trim = currentTrimFrames();
        setWaveformTrim(trim[0] / (float) timelineFrames(), trim[1] / (float) timelineFrames());
        seekTo(trim[0]);
        updateTrimLabel();
        updateTimeLabel();
        setStatusText("無音カット候補（"
                + WaveMath.formatTime(range[0] / (double) SAMPLE_RATE) + " 〜 "
                + WaveMath.formatTime(range[1] / (double) SAMPLE_RATE)
                + "）波形で確認して適用");
        enterTrimMode();
    }

    private void updateTrimLabel() {
        if (trimLabel == null) return;
        int[] trim = currentTrimFrames();
        if (timelineFrames() <= 0) {
            trimLabel.setText("トリミング");
            return;
        }
        trimLabel.setText("トリミング　範囲 "
                + WaveMath.formatTime(trim[0] / (double) SAMPLE_RATE)
                + " 〜 " + WaveMath.formatTime(trim[1] / (double) SAMPLE_RATE)
                + "（" + WaveMath.formatTime(
                        (trim[1] - trim[0]) / (double) SAMPLE_RATE) + "）");
    }

    private void updateTimeLabel() {
        if (recording || timeLabel == null) return;
        if (mixFrames <= 0) {
            setTimeText("0:00 / 0:00");
            return;
        }
        int[] trim = currentTrimFrames();
        double pos = Math.max(0, playPosFrames - trim[0]) / (double) SAMPLE_RATE;
        double total = (trim[1] - trim[0]) / (double) SAMPLE_RATE;
        setTimeText(WaveMath.formatTime(pos) + " / " + WaveMath.formatTime(total));
    }

    // ------------------------------------------------------------- recording

    private void onRecordButton() {
        if (recording) {
            stopRecordingInternal(true);
            return;
        }
        if (recordMode == 0 && tracks.size() >= MAX_TRACKS) {
            toast("トラックは最大" + MAX_TRACKS + "本です");
            return;
        }
        if (recordMode != 0
                && (selectedTrack < 0 || selectedTrack >= tracks.size())) {
            toast("先に対象レーンを選んでください");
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
            ytSyncArmed = false;
            new AlertDialog.Builder(this)
                    .setTitle("マイク権限が必要です")
                    .setMessage("歌声を録音するにはマイクの許可が"
                            + "必要です。設定で許可してから、"
                            + "もう一度録音を押してください。")
                    .setPositiveButton("設定を開く", (d, w) -> {
                        Intent intent = new Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
        } else if (requestCode == REQ_NOTIFICATIONS) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            McpServer server = McpService.server;
            boolean mcpActive = (server != null && server.isRunning())
                    || mcpRemoteEnabled();
            if (!granted && mcpActive
                    && McpService.notice.isEmpty()) {
                McpService.notice = "通知OFFのため常駐通知は"
                        + "出ません（接続は動作中）";
            }
            refreshMcpLabels();
        }
    }

    private void startRecording() {
        stopPlayback();
        int minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            ytSyncArmed = false;
            toast("この端末では48kHz録音が使えません");
            return;
        }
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
            ytSyncArmed = false;
            toast("録音を開始できませんでした");
            return;
        }
        audioRecord = record;
        recordBuffer = new AudioImporter.GrowableShorts();
        recordTargetTrack = recordMode != 0
                && selectedTrack >= 0 && selectedTrack < tracks.size()
                ? tracks.get(selectedTrack) : null;
        punchStartFrame = playPosFrames;
        if (recordMode == 2) {
            int[] trim = currentTrimFrames();
            loopRecorder = new Takes.LoopRecorder(trim[0], trim[1]);
        } else {
            loopRecorder = null;
        }
        recording = true;
        recordPaused = false;
        currentLevel = 0f;
        setWaveformLive(true);
        setWaveformPlayFraction(-1f);
        setWaveformPeaks(new float[0]);
        setStatusText(countIn ? "カウントイン…"
                : recordMode == 1 ? "パンチイン録音中…"
                : recordMode == 2 ? "ループ録音中…（止めるとテイクが貯まります）"
                : "録音中…");
        startRecordPulse();
        updateControls();

        // YouTube再生中は伴奏ファイルの重ね再生をしない（二重防止）。
        final boolean overdub = !ytSyncArmed
                && !tracks.isEmpty() && mixPcm != null;
        short[] overdubSlice = overdub ? mixPcm : null;
        if (overdub && recordMode == 2) {
            int[] trim = currentTrimFrames();
            int from = Math.max(0, Math.min(mixFrames, trim[0]));
            int to = Math.max(from, Math.min(mixFrames, trim[1]));
            overdubSlice = new short[(to - from) * 2];
            System.arraycopy(mixPcm, from * 2, overdubSlice, 0,
                    overdubSlice.length);
        }
        final short[] overdubPcm = overdubSlice;
        recordThread = new Thread(() -> {
            try {
                if (countIn) {
                    playCountIn();
                    if (!recording) return;
                }
                if (ytSyncArmed && flow.hasYoutube()) {
                    // カウントイン後、頭出し再生と録音を同時に始める。
                    handler.post(() -> ytPlayerCommand("ytRestart"));
                }
                audioRecord.startRecording();
                if (overdub) startOverdubPlayback(overdubPcm, recordMode == 2);
                handler.post(() -> {
                    if (recording) setStatusText(overdub
                            ? "重ね録り中…（ヘッドホン推奨）" : "録音中…");
                });
                short[] chunk = new short[2048];
                while (recording) {
                    int read = audioRecord.read(chunk, 0, chunk.length);
                    if (read > 0) {
                        if (!recordPaused) {
                            recordBuffer.addAll(chunk, 0, read);
                            if (loopRecorder != null) {
                                loopRecorder.feed(chunk, 0, read);
                            }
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
                            setStatusText("録音エラー。ここまでの録音は"
                                    + "残しました。マイクを確認して"
                                    + "もう一度録音してください");
                            toast("録音エラー。ここまでの録音は残しました");
                            stopRecordingInternal(true);
                        });
                        break;
                    }
                }
            } catch (Exception e) {
                handler.post(() -> {
                    setStatusText("録音エラー。ここまでの録音は"
                            + "残しました。マイクを確認して"
                            + "もう一度録音してください");
                    toast("録音エラー。ここまでの録音は残しました");
                    stopRecordingInternal(true);
                });
            }
        }, "recorder");
        recordThread.start();
    }

    /** Three click tones (3-2-1), 600 ms apart, before capture starts. */
    private void playCountIn() throws InterruptedException {
        int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack click = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(Math.max(minBuffer, SAMPLE_RATE / 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        try {
            click.play();
            for (int beat = 3; beat >= 1 && recording; beat--) {
                final int b = beat;
                handler.post(() -> {
                    if (recording) setStatusText("カウントイン " + b);
                });
                double freq = beat == 1 ? 1320 : 880;
                int frames = SAMPLE_RATE * 80 / 1000;
                short[] tone = new short[frames];
                for (int i = 0; i < frames; i++) {
                    double env = 1.0 - (double) i / frames;
                    tone[i] = (short) (Math.sin(2 * Math.PI * freq * i / SAMPLE_RATE)
                            * 12000 * env);
                }
                click.write(tone, 0, frames);
                Thread.sleep(600);
            }
        } finally {
            try { click.stop(); } catch (Exception ignored) {}
            click.release();
        }
    }

    private void startOverdubPlayback(short[] stereoPcm) {
        startOverdubPlayback(stereoPcm, false);
    }

    private void startOverdubPlayback(short[] stereoPcm, boolean loop) {
        stopOverdub();
        int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        overdubTrack = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(Math.max(minBuffer * 2, SAMPLE_RATE * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        overdubPlaying = true;
        overdubTrack.play();
        overdubThread = new Thread(() -> {
            int pos = 0;
            while (overdubPlaying && pos < stereoPcm.length) {
                if (loop && pos >= stereoPcm.length) pos = 0;
                if (recordPaused) {
                    try { Thread.sleep(50); } catch (InterruptedException e) { break; }
                    continue;
                }
                int n = Math.min(4096, stereoPcm.length - pos);
                int written = overdubTrack.write(stereoPcm, pos, n);
                if (written > 0) pos += written;
                else if (written < 0) break;
            }
        }, "overdub");
        overdubThread.start();
    }

    private void stopOverdub() {
        overdubPlaying = false;
        if (overdubTrack != null) {
            try { overdubTrack.pause(); overdubTrack.flush(); } catch (Exception ignored) {}
        }
        if (overdubThread != null) {
            try { overdubThread.join(500); } catch (InterruptedException ignored) {}
            overdubThread = null;
        }
        if (overdubTrack != null) {
            try { overdubTrack.stop(); } catch (Exception ignored) {}
            overdubTrack.release();
            overdubTrack = null;
        }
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
            setTimeText(WaveMath.formatTime(elapsed));
            levelBar.setProgress(Math.min(100, Math.round(currentLevel * 160)));
            if (waveform != null) waveform.setInputLevel(currentLevel);
            short[] tail = recordBuffer.tail(SAMPLE_RATE * 10);
            setWaveformPeaks(WaveMath.peaks(tail, 0, tail.length, 90));
            if (!recordPaused) {
                maybeUpdatePitch(tail, Math.max(0, tail.length - Pitch.FRAME_SIZE));
            }
            if (!recordPaused) {
                setStatusText(tracks.isEmpty() ? "録音中…" : "重ね録り中…（ヘッドホン推奨）");
            }
        });
    }

    private void onPauseRecordButton() {
        if (!recording) return;
        recordPaused = !recordPaused;
        if (overdubTrack != null) {
            try {
                if (recordPaused) overdubTrack.pause();
                else overdubTrack.play();
            } catch (Exception ignored) {}
        }
        setStatusText(recordPaused ? "一時停止中" : "録音中…");
        updateControls();
    }

    private void stopRecordingInternal(boolean keepAudio) {
        if (!recording && audioRecord == null) return;
        recording = false;
        if (ytSyncArmed) ytPlayerCommand("ytPause");
        recordPaused = false;
        stopRecordPulse();
        stopOverdub();
        if (recordThread != null) {
            try { recordThread.join(1500); } catch (InterruptedException ignored) {}
            recordThread = null;
        }
        if (audioRecord != null) {
            try { audioRecord.stop(); } catch (Exception ignored) {}
            audioRecord.release();
            audioRecord = null;
        }
        levelBar.setProgress(0);
        setWaveformLive(false);
        if (keepAudio && recordMode == 2 && loopRecorder != null
                && recordTargetTrack != null) {
            loopRecorder.finish(SAMPLE_RATE / 4);
            int added = loopRecorder.takes.size();
            recordTargetTrack.takes.addAll(loopRecorder.takes);
            if (!loopRecorder.takes.isEmpty()) {
                // Latest pass becomes the sounding take; earlier
                // passes stay available for comping.
                recordTargetTrack.pcm =
                        loopRecorder.takes.get(added - 1).pcm.clone();
                recordTargetTrack.pcmDirty = true;
            }
            loopRecorder = null;
            rebuildTrackUi();
            scheduleRender();
            setStatusText("ループ録音完了（テイク" + added + "件を追加）");
            toast("テイク" + added + "件を貯めました");
        } else if (keepAudio && recordMode == 1 && recordBuffer != null
                && recordBuffer.size() > SAMPLE_RATE / 4
                && recordTargetTrack != null) {
            short[] recorded = recordBuffer.snapshot();
            int offsetFrames = recordTargetTrack.offsetMs * SAMPLE_RATE / 1000;
            recordTargetTrack.takes.add(new Takes.Take(
                    "パンチイン前" + (recordTargetTrack.takes.size() + 1),
                    recordTargetTrack.pcm.clone()));
            recordTargetTrack.pcm = Takes.punchIn(
                    recordTargetTrack.pcm, recorded,
                    Math.max(0, punchStartFrame - offsetFrames),
                    SAMPLE_RATE, 0.01);
            recordTargetTrack.pcmDirty = true;
            rebuildTrackUi();
            scheduleRender();
            setStatusText("パンチイン完了（元の音はテイクに保持）");
            toast("パンチインしました");
        } else if (keepAudio && recordBuffer != null && recordBuffer.size() > SAMPLE_RATE / 4
                && tracks.size() < MAX_TRACKS) {
            short[] recorded = recordBuffer.snapshot();
            String name = "録音" + (tracks.size() + 1);
            Mixer.Track recordedTrack = new Mixer.Track(name, recorded);
            if (ytSyncArmed && flow.hasYoutube()) {
                recordedTrack.offsetMs =
                        YoutubeKaraoke.vocalTrackOffsetMs(flow.ytOffsetMs);
            }
            tracks.add(recordedTrack);
            selectedTrack = tracks.size() - 1;
            lastVideoUri = null;
            lastAudioUri = null;
            rebuildTrackUi();
            scheduleRender();
            setStatusText("トラックを追加しました（" + tracks.size() + "本）");
        } else {
            setStatusText(keepAudio ? "短すぎるので破棄しました" : "録音を中止しました");
            if (mixPcm != null) refreshWaveformForMix();
        }
        recordBuffer = null;
        ytSyncArmed = false;
        updateControls();
        if (flowOpen && keepAudio) {
            flow.finished = false;
            flowVocalBlobs = null;
            flowBlobsTrack = null;
            markDirty();
            refreshFlowPanel();
        }
    }

    private void startRecordPulse() {
        stopRecordPulse();
        // The lit red dot + REC LED carry the state; no motion needed.
        recordPulse = ObjectAnimator.ofFloat(recordButton, "alpha", 1f, 1f);
        recordPulse.setDuration(900);
        recordPulse.setRepeatMode(ValueAnimator.REVERSE);
        recordPulse.setRepeatCount(ValueAnimator.INFINITE);
        recordPulse.start();
    }

    private void stopRecordPulse() {
        if (recordPulse != null) {
            recordPulse.cancel();
            recordPulse = null;
        }
        if (recordButton != null) {
            recordButton.setAlpha(1f);
        }
    }

    // -------------------------------------------------------------- playback

    private void onPlayButton() {
        if (tracks.isEmpty()) return;
        if (playing) pausePlayback();
        else startPlayback();
        updateControls();
    }

    private void updateLoopButton() {
        Themes.Theme t = theme();
        for (Button b : new Button[]{loopButton, mixLoopButton}) {
            if (b == null) continue;
            b.setText(loopPlayback ? "↻ ループ中" : "↻ ループ");
            b.setPaintFlags(loopPlayback
                    ? b.getPaintFlags()
                            | android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    : b.getPaintFlags()
                            & ~android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            b.setTextColor(buttonTextColors(loopPlayback ? t.onInk : t.keyText));
            b.setBackground(chipBg(loopPlayback));
            flatButton(b);
        }
    }

    private void ensureAudioTrack() {
        if (audioTrack != null) return;
        int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        // Generous buffer so the writer thread never starves the DAC
        // while the UI is busy; size selectable in settings.
        double bufferSec = bufferSizeIndex == 0 ? 0.12
                : bufferSizeIndex == 2 ? 0.60 : 0.30;
        int bufferBytes = Math.max(minBuffer * 2,
                (int) (SAMPLE_RATE * bufferSec) * 4);
        audioTrack = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
    }

    /**
     * Live playback: a dedicated thread renders small blocks through
     * LiveMixer, reading track parameters as they change. Adjusting
     * the mix during playback therefore never stops, restarts or
     * re-renders anything; parameter steps are smoothed inside
     * LiveMixer so there are no clicks.
     */
    private void startPlayback() {
        if (tracks.isEmpty()) return;
        int[] trim = effectivePlayRange();
        if (trim[1] <= trim[0]) return;
        if (playPosFrames < trim[0] || playPosFrames >= trim[1] - 1) {
            playPosFrames = trim[0];
        }
        ensureAudioTrack();
        playbackSnapshot = new ArrayList<>(tracks);
        liveMixer.bind(playbackSnapshot);
        liveMixer.resetForSeek();
        playing = true;
        writerDone = false;
        writerPosFrames = playPosFrames;
        cumulativeWritten = 0;
        synchronized (playSegments) { playSegments.clear(); }
        headBasePosition = audioTrack.getPlaybackHeadPosition();
        headBaseFrames = playPosFrames;
        audioTrack.play();
        setStatusText(effectiveLoop() ? "ループ再生中…" : "再生中…");
        playThread = new Thread(() -> {
            final int blockFrames = 1024;
            short[] block = new short[blockFrames * 2];
            while (playing) {
                int[] t = effectivePlayRange();
                if (t[1] <= t[0]) break;
                if (writerPosFrames < t[0] || writerPosFrames >= t[1]) {
                    if (!effectiveLoop()) break;
                    writerPosFrames = t[0];
                }
                int n = Math.min(blockFrames, t[1] - writerPosFrames);
                double gainTarget = master.normalize ? liveNormGain : 1.0;
                liveMixer.renderBlock(playbackSnapshot, master, gainTarget,
                        writerPosFrames, n, timelineFrames(), block);
                int written = 0;
                while (playing && written < n * 2) {
                    int w = audioTrack.write(block, written, n * 2 - written);
                    if (w > 0) written += w;
                    else if (w < 0) break;
                }
                if (written < n * 2) break;
                synchronized (playSegments) {
                    playSegments.addLast(new long[]{
                            cumulativeWritten, cumulativeWritten + n,
                            writerPosFrames, writerPosFrames + n});
                    while (playSegments.size() > 512) playSegments.removeFirst();
                }
                cumulativeWritten += n;
                int next = LiveMixer.advancePosition(
                        writerPosFrames, n, t[0], t[1], effectiveLoop());
                if (next < 0) {
                    writerDone = true;
                    break;
                }
                writerPosFrames = next;
            }
        }, "player");
        playThread.start();
        handler.post(playheadUpdater);
    }

    private final Runnable playheadUpdater = new Runnable() {
        @Override
        public void run() {
            if (!playing || audioTrack == null) return;
            int[] trim = effectivePlayRange();
            long audibleCum = (long) audioTrack.getPlaybackHeadPosition()
                    - headBasePosition;
            if (audibleCum < 0) audibleCum = 0;
            int audiblePos = headBaseFrames;
            synchronized (playSegments) {
                for (long[] seg : playSegments) {
                    if (audibleCum >= seg[0] && audibleCum < seg[1]) {
                        audiblePos = (int) (seg[2] + (audibleCum - seg[0]));
                        break;
                    }
                    if (audibleCum >= seg[1]) audiblePos = (int) seg[3];
                }
            }
            playPosFrames = WaveMath.clamp(audiblePos, trim[0], trim[1]);
            if (selectedTrack >= 0 && selectedTrack < tracks.size()) {
                Mixer.Track sel = tracks.get(selectedTrack);
                int local = playPosFrames
                        - sel.offsetMs * SAMPLE_RATE / 1000;
                maybeUpdatePitch(sel.pcm, local);
            }
            setWaveformPlayFraction(
                    playPosFrames / (float) Math.max(1, timelineFrames()));
            updateTimeLabel();
            if (flowOpen && flow.step == 3 && !flowCharacterMode
                    && playPosFrames % (SAMPLE_RATE / 4) < SAMPLE_RATE / 20) {
                updateFlowPreview();
            }
            if (writerDone && audibleCum >= cumulativeWritten - SAMPLE_RATE / 20) {
                pausePlayback();
                if (editRangeActive && !editRangeLoop) {
                    editRangeActive = false;
                }
                updateEditBarState();
                playPosFrames = trim[0];
                setWaveformPlayFraction(
                        playPosFrames / (float) Math.max(1, timelineFrames()));
                updateTimeLabel();
                setStatusText("再生終了");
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
        if (timelineFrames() > 0) {
            setWaveformPlayFraction(
                    playPosFrames / (float) Math.max(1, timelineFrames()));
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
        if (tracks.isEmpty() || timelineFrames() == 0) return;
        boolean wasPlaying = playing;
        if (wasPlaying) pausePlayback();
        playPosFrames = frame;
        setWaveformPlayFraction(
                playPosFrames / (float) Math.max(1, timelineFrames()));
        updateTimeLabel();
        if (wasPlaying) startPlayback();
    }

    // ---------------------------------------------------------------- import

    private void onImportButton() {
        if (tracks.size() >= MAX_TRACKS) {
            toast("トラックは最大" + MAX_TRACKS + "本です");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        startActivityForResult(intent, REQ_IMPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_FLOW_BG_IMAGE
                || requestCode == REQ_FLOW_CHARACTER
                || requestCode == REQ_FLOW_MOUTH) {
            onFlowImagePicked(requestCode, data.getData());
            return;
        }
        if (requestCode == REQ_HANDOFF_IMPORT) {
            Uri uri = data.getData();
            setStatusText("受け渡しファイルを読み込み中…");
            new Thread(() -> {
                try (java.io.InputStream in =
                             getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("ファイルを開けませんでした");
                    Handoff.Project project = Handoff.read(in);
                    handler.post(() -> applyHandoffProject(project));
                } catch (Exception e) {
                    handler.post(() -> {
                        setStatusText("受け渡し読み込みに失敗しました");
                        toast("読み込み失敗: " + e.getMessage());
                    });
                }
            }, "handoff-import").start();
            return;
        }
        if (requestCode == REQ_REFERENCE_IMPORT) {
            Uri uri = data.getData();
            setStatusText("リファレンスを取り込み中…");
            new Thread(() -> {
                try {
                    short[] decoded = AudioImporter.decode(this, uri);
                    handler.post(() -> applyReferenceMastering(decoded));
                } catch (Exception e) {
                    handler.post(() -> {
                        setStatusText("リファレンス取り込みに失敗しました");
                        toast("取り込み失敗: " + e.getMessage());
                    });
                }
            }, "reference-import").start();
            return;
        }
        if (requestCode != REQ_IMPORT) return;
        Uri uri = data.getData();
        String displayName = queryDisplayName(uri);
        setStatusText("取り込み中…");
        importButton.setEnabled(false);
        new Thread(() -> {
            try {
                short[] decoded = AudioImporter.decode(this, uri);
                handler.post(() -> {
                    String name = stripExtension(displayName);
                    if (name.isEmpty()) name = "取り込み" + (tracks.size() + 1);
                    if (titleText.trim().isEmpty()) {
                        titleText = name;
                        if (titleInput != null) titleInput.setText(name);
                    }
                    if (tracks.size() < MAX_TRACKS) {
                        Mixer.Track imported = new Mixer.Track(name, decoded);
                        if (flowImportAccompaniment) {
                            imported.role = TrackRole.INSTRUMENT;
                        } else if (flowOpen) {
                            imported.role = TrackRole.VOCAL;
                        } else {
                            imported.role = TrackRole.guessFromFileName(name);
                        }
                        tracks.add(imported);
                        selectedTrack = tracks.size() - 1;
                        lastVideoUri = null;
                        lastAudioUri = null;
                        flow.finished = false;
                        rebuildTrackUi();
                        scheduleRender();
                        setStatusText("トラックを追加しました（" + tracks.size() + "本）");
                        if (flowOpen) {
                            flow.step = flowImportAccompaniment ? 1 : 2;
                            markDirty();
                            refreshFlowPanel();
                        }
                        flowImportAccompaniment = false;
                    }
                    updateControls();
                });
            } catch (Exception e) {
                handler.post(() -> {
                    setStatusText("取り込みに失敗しました");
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

    private Formats.VideoFormatInfo selectedVideoFormat() {
        for (Formats.VideoFormatInfo f : Formats.videoFormats()) {
            if (f.id.equals(videoFormatId) && f.available) return f;
        }
        for (Formats.VideoFormatInfo f : Formats.videoFormats()) {
            if (f.available) return f;
        }
        return null;
    }

    private Formats.AudioFormatInfo selectedAudioFormat() {
        for (Formats.AudioFormatInfo f : Formats.audioFormats()) {
            if (f.id.equals(audioFormatId) && f.available) return f;
        }
        for (Formats.AudioFormatInfo f : Formats.audioFormats()) {
            if (f.available) return f;
        }
        return null;
    }

    private java.util.List<VideoExporter.Lane> buildExportLanes() {
        java.util.List<VideoExporter.Lane> lanes = new java.util.ArrayList<>();
        boolean anySolo = false;
        for (Mixer.Track tr : tracks) if (tr.solo) anySolo = true;
        for (Mixer.Track tr : tracks) {
            int peaksPerSec = 20;
            int count = Math.max(1,
                    (int) Math.ceil(tr.pcm.length / (double) SAMPLE_RATE
                            * peaksPerSec));
            float[] peaks = new float[count];
            int per = Math.max(1, SAMPLE_RATE / peaksPerSec);
            for (int i = 0; i < count; i++) {
                int from = i * per;
                int to = Math.min(tr.pcm.length, from + per);
                int peak = 0;
                for (int k = from; k < to; k++) {
                    peak = Math.max(peak, Math.abs(tr.pcm[k]));
                }
                peaks[i] = peak / 32768f;
            }
            lanes.add(new VideoExporter.Lane(tr.name, peaks, peaksPerSec,
                    tr.offsetMs / 1000.0,
                    tr.pcm.length / (double) SAMPLE_RATE,
                    !tr.mute && (!anySolo || tr.solo)));
        }
        return lanes;
    }

    private void onExportVideoButton() {
        if (exporting) return;
        if (mixPcm == null || mixStale || rendering) {
            // 仕上げ直後など、古いミックスで書き出さない。
            scheduleRender();
            toast("ミックスを更新しています。少し待ってから書き出してください");
            return;
        }
        Formats.VideoFormatInfo format = selectedVideoFormat();
        if (format == null) {
            toast("使える動画形式がありません");
            return;
        }
        stopPlayback();
        int[] trim = currentTrimFrames();
        int width, height;
        if (aspectId == 101) { width = 1080; height = 1080; }
        else if (aspectId == 102) { width = 1920; height = 1080; }
        else { width = 1080; height = 1920; }
        String title = titleText.trim();
        short[] audio = mixPcm;
        int start = trim[0], end = trim[1];
        VideoScene.Scene scene = buildFlowScene();

        exporting = true;
        exportCancelled.set(false);
        exportProgress.setVisibility(View.VISIBLE);
        exportProgress.setProgress(0);
        cancelExportButton.setVisibility(View.VISIBLE);
        setStatusText("書き出し中…");
        updateControls();

        new Thread(() -> {
            File tmp = new File(getCacheDir(), "utaite-export." + format.ext);
            try {
                VideoExporter.export(audio, SAMPLE_RATE, start, end,
                        width, height, tmp, format, scene,
                        fraction -> handler.post(() -> {
                            int value = Math.round(fraction * 1000);
                            exportProgress.setProgress(value);
                            if (flowExportProgress != null) {
                                flowExportProgress.setProgress(value);
                            }
                        }),
                        exportCancelled);
                String base = title.isEmpty() ? "utaite_" + timestamp()
                        : sanitizeFileName(title);
                Uri saved = saveToMediaStore(tmp, base + "." + format.ext, format.mime,
                        Environment.DIRECTORY_MOVIES + "/utAIte", true);
                handler.post(() -> {
                    exporting = false;
                    lastVideoUri = saved;
                    lastVideoMime = format.mime;
                    exportProgress.setVisibility(View.GONE);
                    cancelExportButton.setVisibility(View.GONE);
                    setStatusText("書き出し完了！ Movies/utAIte に保存しました");
                    toast("動画を保存しました");
                    updateControls();
                    saveFlowThumbnail(false);
                    if (flowOpen) {
                        flow.step = 4;
                        markDirty();
                        refreshFlowPanel();
                    }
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
        setStatusText(status);
        updateControls();
        if (flowOpen) refreshFlowPanel();
    }

    // ------------------------------------------------------------ save/share

    private void saveAudio(boolean shareAfter) {
        if (mixPcm == null || exporting) return;
        Formats.AudioFormatInfo format = selectedAudioFormat();
        if (format == null) {
            toast("使える音声形式がありません");
            return;
        }
        int[] trim = currentTrimFrames();
        String base = titleText.trim();
        if (base.isEmpty()) base = "utaite_" + timestamp();
        String fileName = sanitizeFileName(base) + "." + format.ext;
        // Trimmed stereo slice for the encoder.
        short[] slice = new short[(trim[1] - trim[0]) * 2];
        System.arraycopy(mixPcm, trim[0] * 2, slice, 0, slice.length);
        exporting = true;
        exportCancelled.set(false);
        exportProgress.setVisibility(View.VISIBLE);
        exportProgress.setProgress(0);
        cancelExportButton.setVisibility(View.VISIBLE);
        setStatusText("音声を書き出し中…");
        updateControls();
        new Thread(() -> {
            try {
                File tmp = new File(getCacheDir(), "utaite-export." + format.ext);
                AudioExporter.encode(slice, SAMPLE_RATE, format.id, tmp,
                        fraction -> handler.post(() ->
                                exportProgress.setProgress(Math.round(fraction * 1000))),
                        exportCancelled);
                Uri saved = saveToMediaStore(tmp, fileName, format.mime,
                        Environment.DIRECTORY_MUSIC + "/utAIte", false);
                handler.post(() -> {
                    exporting = false;
                    lastAudioUri = saved;
                    lastAudioMime = format.mime;
                    exportProgress.setVisibility(View.GONE);
                    cancelExportButton.setVisibility(View.GONE);
                    setStatusText(format.label
                            + "を Music/utAIte に保存しました");
                    toast("音声を保存しました");
                    updateControls();
                    if (shareAfter) shareUri(saved, format.mime);
                });
            } catch (VideoExporter.CancelledException e) {
                handler.post(() -> finishExportUi("書き出しをキャンセルしました"));
            } catch (Exception e) {
                handler.post(() -> {
                    finishExportUi("音声書き出しに失敗しました");
                    toast("保存失敗: " + e.getMessage());
                });
            }
        }, "audio-saver").start();
    }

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
                    "utAIte");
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
        String title = titleText.trim();
        if (!title.isEmpty()) intent.putExtra(Intent.EXTRA_TEXT, title);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "共有"));
    }

    // -------------------------------------------------------------- settings

    /**
     * Settings section. Every item is wired to real behaviour and
     * persisted in SharedPreferences: defaults apply to new projects
     * (and, where noted, immediately), buffer size applies from the
     * next playback, autosave toggles the autosave itself.
     */
    private interface ThemeChipFactory {
        Button make(int index);
    }

    /** One theme axis: silk axis label + a row of swatch chips. */
    private LinearLayout themeAxisRow(String axisLabel, int count,
                                      ThemeChipFactory factory) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, 0);
        TextView label = silkLabel(axisLabel);
        label.setTextSize(10);
        label.setSingleLine(true);
        row.addView(label, new LinearLayout.LayoutParams(
                dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < count; i++) {
            Button chip = factory.make(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, dp(50), 1f);
            if (i > 0) lp.leftMargin = dp(6);
            row.addView(chip, lp);
        }
        return row;
    }

    /**
     * Theme swatch chip. Selected reads from the ink ring, the red
     * index line and bold text, never from colour alone.
     */
    private Button themeChip(String name, Themes.Theme th,
                             boolean selected, String description,
                             Runnable onPick) {
        Button chip = new Button(this);
        chip.setText(name);
        chip.setTextSize(12);
        chip.setAllCaps(false);
        chip.setSingleLine(true);
        chip.setAutoSizeTextTypeUniformWithConfiguration(
                9, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        chip.setTypeface(selected
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        chip.setTextColor(buttonTextColors(th.text));
        chip.setPadding(dp(8), 0, dp(2), dp(14));
        chip.setBackground(themeChipBg(th, selected));
        chip.setContentDescription(description
                + (selected ? "（選択中）" : ""));
        flatButton(chip);
        chip.setOnClickListener(v -> onPick.run());
        addPressMotion(chip);
        return chip;
    }

    private void buildSettingsSection(LinearLayout root) {
        Themes.Theme t = theme();
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        // One page (v2.8.0): theme swatches, defaults in two
        // columns, buffer/aspect/format defaults. No segment row,
        // no half-empty second page; rows share the height.
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        settingsBasicPage = page;
        root.addView(page, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        settingsMcpPage = new LinearLayout(this);
        settingsMcpPage.setOrientation(LinearLayout.VERTICAL);
        root.addView(settingsMcpPage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView themeLabel = sectionLabel(
                "テーマ（" + t.name + "）");
        themeLabel.setPadding(0, dp(4), 0, dp(2));
        page.addView(themeLabel);
        // Two axes: base (body) x accent, each picked from swatches
        // that preview the other axis as currently chosen. Tapping
        // applies immediately, so the whole screen is the preview.
        page.addView(themeAxisRow("ベース", Themes.BASES.length, i -> {
            Themes.Theme th = Themes.compose(i, themeAccentIndex);
            return themeChip(Themes.BASES[i].name, th,
                    i == themeBaseIndex,
                    "ベース " + Themes.BASES[i].name,
                    () -> applyTheme(i, themeAccentIndex));
        }));
        page.addView(themeAxisRow("アクセント", 4, i -> {
            Themes.Theme th = Themes.compose(themeBaseIndex, i);
            return themeChip(Themes.ACCENTS[i].name, th,
                    i == themeAccentIndex,
                    "アクセント " + Themes.ACCENTS[i].name,
                    () -> applyTheme(themeBaseIndex, i));
        }));
        page.addView(themeAxisRow("", 4, i -> {
            int accent = i + 4;
            Themes.Theme th = Themes.compose(themeBaseIndex, accent);
            return themeChip(Themes.ACCENTS[accent].name, th,
                    accent == themeAccentIndex,
                    "アクセント " + Themes.ACCENTS[accent].name,
                    () -> applyTheme(themeBaseIndex, accent));
        }));

        page.addView(sectionLabel("その他"));
        page.addView(settingsCheck("自動保存", autosaveEnabled, checked -> {
            autosaveEnabled = checked;
            prefs.edit().putBoolean(PREF_AUTOSAVE, checked).apply();
            if (checked && dirty) scheduleAutosave();
            updateProjectLabel();
        }), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        LinearLayout bufferRow = new LinearLayout(this);
        bufferRow.setOrientation(LinearLayout.HORIZONTAL);
        bufferRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView bufferLabel = new TextView(this);
        bufferLabel.setText("再生バッファ");
        bufferLabel.setTextSize(13);
        bufferLabel.setTypeface(Typeface.DEFAULT_BOLD);
        bufferLabel.setTextColor(t.text);
        bufferLabel.setSingleLine(true);
        bufferRow.addView(bufferLabel, new LinearLayout.LayoutParams(
                dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        RadioGroup bufferGroup = new RadioGroup(this);
        bufferGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] bufferNames = {"小", "標準", "大"};
        for (int i = 0; i < bufferNames.length; i++) {
            bufferGroup.addView(formatRadio(bufferNames[i], 400 + i, true));
        }
        bufferGroup.check(400 + bufferSizeIndex);
        bufferGroup.setOnCheckedChangeListener((g, id) -> {
            bufferSizeIndex = id - 400;
            prefs.edit().putInt(PREF_BUFFER, bufferSizeIndex).apply();
            if (!playing && audioTrack != null) {
                try { audioTrack.stop(); } catch (Exception ignored) {}
                audioTrack.release();
                audioTrack = null;
            }
            toast("再生バッファを「" + bufferNames[bufferSizeIndex]
                    + "」にしました（次回再生から）");
        });
        bufferRow.addView(bufferGroup, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bufferRow.setMinimumHeight(dp(52));
        page.addView(bufferRow);
        TextView settingsNote = new TextView(this);
        settingsNote.setText("カウントインは「歌う」ステップ、"
                + "ループは下のボタン、音量そろえは「全体」、"
                + "動画サイズと形式は書き出し画面で決めます");
        settingsNote.setTextSize(12);
        settingsNote.setTextColor(t.muted);
        settingsNote.setMaxLines(2);
        settingsNote.setPadding(0, dp(8), 0, 0);
        page.addView(settingsNote);
        buildMcpSection(settingsMcpPage);
        showSettingsPage(settingsPageIndex);
    }

    private interface SettingsToggle { void onToggle(boolean checked); }

    private CheckBox settingsCheck(String label, boolean initial, SettingsToggle toggle) {
        Themes.Theme t = theme();
        CheckBox box = new CheckBox(this);
        box.setText(label);
        box.setChecked(initial);
        box.setMinimumHeight(dp(52));
        box.setPadding(dp(4), dp(12), dp(4), dp(12));
        styleToggle(box);
        box.setOnCheckedChangeListener((b, checked) -> toggle.onToggle(checked));
        return box;
    }

    // ------------------------------------------------------- project save

    private File projectsRoot() {
        return new File(getFilesDir(), "projects");
    }

    private void updateProjectLabel() {
        if (projectLabel == null) return;
        if (currentProjectId == null) {
            projectLabel.setText("未保存");
        } else {
            projectLabel.setText(currentProjectName
                    + (dirty ? " 保存中…" : " ✓"));
        }
    }

    private void markDirty() {
        dirty = true;
        saveGeneration++;
        updateProjectLabel();
        if (autosaveEnabled) scheduleAutosave();
    }

    private final Runnable autosaveRunnable = () -> saveCurrentProjectAsync(false, null);

    private void scheduleAutosave() {
        handler.removeCallbacks(autosaveRunnable);
        handler.postDelayed(autosaveRunnable, 900);
    }

    private String defaultProjectName() {
        String title = titleText.trim();
        if (!title.isEmpty()) return title;
        return "プロジェクト " + new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN)
                .format(new Date());
    }

    /** Snapshot current UI state into metadata; assigns track file names. */
    private ProjectStore.ProjectData snapshotData() {
        ProjectStore.ProjectData d = new ProjectStore.ProjectData();
        long now = System.currentTimeMillis();
        if (currentProjectId == null) {
            currentProjectId = ProjectStore.newId(now);
            currentProjectCreatedAtMs = now;
            if (currentProjectName.isEmpty()) currentProjectName = defaultProjectName();
        }
        d.id = currentProjectId;
        d.name = currentProjectName;
        d.createdAtMs = currentProjectCreatedAtMs > 0 ? currentProjectCreatedAtMs : now;
        d.updatedAtMs = now;
        d.title = titleText;
        d.trimStartPermille = trimStartPermille;
        d.trimEndPermille = trimEndPermille;
        d.baseIndex = themeBaseIndex;
        d.accentIndex = themeAccentIndex;
        d.themeIndex = Themes.legacyIndexFor(
                themeBaseIndex, themeAccentIndex);
        d.aspectId = aspectId;
        d.audioFormatId = audioFormatId;
        d.videoFormatId = videoFormatId;
        d.countIn = countIn;
        d.bgEffect = bgEffect;
        d.loop = loopPlayback;
        d.normalize = master.normalize;
        d.fadeInSec = master.fadeInSec;
        d.fadeOutSec = master.fadeOutSec;
        d.glue = master.glue;
        d.limiter = master.limiter;
        d.loudness = master.loudness;
        d.targetLufs = master.targetLufs;
        d.masterEqLowDb = master.eqLowDb;
        d.masterEqMidDb = master.eqMidDb;
        d.masterEqHighDb = master.eqHighDb;
        d.bpm = projectBpm;
        d.videoStyle = flow.styleId;
        d.flowStep = flow.step;
        d.flowLyrics = flow.lyrics;
        d.flowLyricsSyncedLrc = flow.lyricsSyncedLrc;
        d.flowLyricsSource = flow.lyricsSource;
        d.flowLyricsTrack = flow.lyricsTrackName;
        d.flowLyricsArtist = flow.lyricsArtistName;
        d.flowPitchOn = flow.pitchOn;
        d.flowHarmonyOn = flow.harmonyOn;
        d.flowFinished = flow.finished;
        d.flowBgMode = flow.bgMode;
        d.flowBgImageFile = flow.bgImageFile;
        d.flowSubtitleOffsetSec = flow.subtitleOffsetSec;
        d.flowSimpleMode = flow.simpleMode;
        d.flowPitchStrength = flow.pitchStrength;
        d.flowCharacterOn = flow.characterOn;
        d.flowCharacterFile = flow.characterFile;
        d.flowMouthFiles.clear();
        d.flowMouthFiles.addAll(flow.mouthFiles);
        d.flowCharacterMask = flow.characterMask;
        d.flowCharacterPosition = flow.characterPosition;
        d.flowCharacterScale = flow.characterScale;
        d.flowCharacterOffsetX = flow.characterOffsetX;
        d.flowCharacterOffsetY = flow.characterOffsetY;
        d.flowCharacterShadow = flow.characterShadow;
        d.flowCharacterOutline = flow.characterOutline;
        d.flowLipSyncOn = flow.lipSyncOn;
        d.flowSwayOn = flow.swayOn;
        d.flowYtVideoId = flow.ytVideoId;
        d.flowYtTitle = flow.ytTitle;
        d.flowYtChannel = flow.ytChannel;
        d.flowYtOffsetMs = flow.ytOffsetMs;
        for (int i = 0; i < tracks.size(); i++) {
            Mixer.Track t = tracks.get(i);
            if (t.file == null || t.file.isEmpty()) {
                t.file = "track_" + now + "_" + (i + 1) + ".wav";
                t.pcmDirty = true;
            }
            ProjectStore.TrackData td = new ProjectStore.TrackData();
            td.file = t.file;
            td.name = t.name;
            td.frames = t.pcm == null ? 0 : t.pcm.length;
            td.gainDb = t.gainDb;
            td.pan = t.pan;
            td.offsetMs = t.offsetMs;
            td.eqLowDb = t.eqLowDb;
            td.eqMidDb = t.eqMidDb;
            td.eqHighDb = t.eqHighDb;
            td.comp = t.comp;
            td.reverb = t.reverb;
            td.role = t.role;
            td.deess = t.deess;
            td.saturation = t.saturation;
            td.doubler = t.doubler;
            td.delay = t.delay;
            td.mute = t.mute;
            td.solo = t.solo;
            td.automation = Automation.encode(t.automation);
            td.compRegions = Takes.encodeRegions(t.compRegions);
            for (int j = 0; j < t.takes.size(); j++) {
                Takes.Take take = t.takes.get(j);
                if (take.file == null || take.file.isEmpty()) {
                    take.file = "take_" + now + "_" + (i + 1) + "_"
                            + (j + 1) + ".wav";
                    take.pcmDirty = true;
                }
                td.takeFiles.add(take.file);
                td.takeNames.add(take.name);
            }
            d.tracks.add(td);
        }
        return d;
    }

    private interface SaveCallback { void onSaved(boolean ok); }

    /**
     * Save current project in background: dirty track WAVs, then metadata,
     * then orphan WAV cleanup. No-op when there is nothing worth saving
     * (no tracks and never saved) unless {@code force}.
     */
    private void saveCurrentProjectAsync(boolean force, SaveCallback callback) {
        if (loadingProject) {
            if (callback != null) callback.onSaved(false);
            return;
        }
        if (!force && tracks.isEmpty() && currentProjectId == null) {
            dirty = false;
            updateProjectLabel();
            if (callback != null) callback.onSaved(true);
            return;
        }
        final ProjectStore.ProjectData data = snapshotData();
        final List<Mixer.Track> trackRefs = new ArrayList<>(tracks);
        final Bitmap bgBmp = flowBgBitmap;
        final Bitmap charBmp = flowCharacterBitmap;
        final List<Bitmap> mouthBmps = new ArrayList<>(flowMouthBitmaps);
        final boolean imagesDirty = flowImagesDirty;
        final int gen = saveGeneration;
        final File dir = ProjectStore.projectDir(projectsRoot(), data.id);
        new Thread(() -> {
            boolean ok = true;
            String error = null;
            synchronized (saveLock) {
                try {
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw new IOException("保存先を作れませんでした");
                    }
                    java.util.Set<String> referenced = new java.util.HashSet<>();
                    for (int i = 0; i < trackRefs.size(); i++) {
                        Mixer.Track t = trackRefs.get(i);
                        referenced.add(t.file);
                        File wav = new File(dir, t.file);
                        if (t.pcmDirty || !wav.isFile()) {
                            ProjectStore.writeWavMono(wav,
                                    t.pcm == null ? new short[0] : t.pcm, SAMPLE_RATE);
                            t.pcmDirty = false;
                        }
                        for (Takes.Take take : t.takes) {
                            if (take.file == null) continue;
                            referenced.add(take.file);
                            File takeWav = new File(dir, take.file);
                            if (take.pcmDirty || !takeWav.isFile()) {
                                ProjectStore.writeWavMono(takeWav,
                                        take.pcm == null
                                                ? new short[0] : take.pcm,
                                        SAMPLE_RATE);
                                take.pcmDirty = false;
                            }
                        }
                    }
                    // 立ち絵・背景・口差分はプロジェクト内PNGとして保存。
                    if (imagesDirty || !new File(dir,
                            data.flowCharacterFile).isFile()) {
                        writeFlowImage(dir, data.flowCharacterFile, charBmp);
                    }
                    if (imagesDirty || !new File(dir,
                            data.flowBgImageFile).isFile()) {
                        writeFlowImage(dir, data.flowBgImageFile, bgBmp);
                    }
                    for (int i = 0; i < data.flowMouthFiles.size()
                            && i < mouthBmps.size(); i++) {
                        String name = data.flowMouthFiles.get(i);
                        if (imagesDirty || !new File(dir, name).isFile()) {
                            writeFlowImage(dir, name, mouthBmps.get(i));
                        }
                    }
                    ProjectStore.writeMeta(dir, data);
                    File[] files = dir.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.getName().endsWith(".wav")
                                    && !referenced.contains(f.getName())) {
                                //noinspection ResultOfMethodCallIgnored
                                f.delete();
                            }
                        }
                    }
                } catch (Exception e) {
                    ok = false;
                    error = e.getMessage();
                }
            }
            if (ok) flowImagesDirty = false;
            final boolean saved = ok;
            final String err = error;
            handler.post(() -> {
                if (saved) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(PREF_LAST_PROJECT, data.id).apply();
                    if (gen == saveGeneration) dirty = false;
                    updateProjectLabel();
                    rebuildLibrary();
                } else {
                    setStatusText("保存に失敗しました。空き容量を"
                            + "確認して、プロジェクトから"
                            + "「今すぐ保存」を押してください");
                    toast("保存に失敗しました。空き容量を確認して"
                            + "再試行してください");
                }
                if (callback != null) callback.onSaved(saved);
            });
        }, "project-saver").start();
    }

    private void writeFlowImage(File dir, String name, Bitmap bmp)
            throws IOException {
        if (name == null || name.isEmpty() || bmp == null) return;
        File file = new File(dir, ProjectStore.sanitizeFileName(name));
        try (FileOutputStream out = new FileOutputStream(file)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private void onSaveButton() {
        if (currentProjectId == null) {
            showNameDialog("プロジェクト名", defaultProjectName(), name -> {
                currentProjectName = name;
                dirty = true;
                saveGeneration++;
                saveCurrentProjectAsync(true, ok -> {
                    if (ok) toast("保存しました");
                });
            });
        } else {
            saveCurrentProjectAsync(true, ok -> {
                if (ok) toast("保存しました");
            });
        }
    }

    private void onSaveAsButton() {
        showNameDialog("別名で保存", defaultProjectName() + " のコピー", name -> {
            // New project identity; track WAVs are rewritten into the new dir.
            // The previous project keeps its last autosaved state.
            currentProjectId = null;
            currentProjectCreatedAtMs = 0;
            currentProjectName = name;
            for (Mixer.Track t : tracks) {
                t.file = null;
                t.pcmDirty = true;
                for (Takes.Take take : t.takes) {
                    take.file = null;
                    take.pcmDirty = true;
                }
            }
            dirty = true;
            saveGeneration++;
            updateProjectLabel();
            saveCurrentProjectAsync(true, ok -> {
                if (ok) toast("「" + name + "」として保存しました");
            });
        });
    }

    private void onDuplicateCurrent() {
        if (currentProjectId == null) {
            toast("先に保存してください");
            return;
        }
        final String srcId = currentProjectId;
        final String copyName = currentProjectName + " のコピー";
        saveCurrentProjectAsync(true, ok -> {
            if (!ok) return;
            new Thread(() -> {
                ProjectStore.ProjectData copy;
                synchronized (saveLock) {
                    copy = ProjectStore.duplicateProject(projectsRoot(), srcId,
                            ProjectStore.newId(System.currentTimeMillis()),
                            copyName, System.currentTimeMillis());
                }
                handler.post(() -> {
                    if (copy != null) {
                        toast("複製しました");
                        rebuildLibrary();
                    } else {
                        toast("複製に失敗しました");
                    }
                });
            }, "project-duplicate").start();
        });
    }

    private void onNewProject() {
        if (recording || exporting) return;
        if (dirty && (!tracks.isEmpty() || currentProjectId != null)) {
            new AlertDialog.Builder(this)
                    .setTitle("新規プロジェクト")
                    .setMessage("現在の変更がまだ保存されていません。")
                    .setPositiveButton("保存して新規", (d, w) ->
                            saveCurrentProjectAsync(true, ok -> {
                                if (ok) clearToNewProject();
                            }))
                    .setNegativeButton("破棄して新規", (d, w) -> clearToNewProject())
                    .setNeutralButton("キャンセル", null)
                    .show();
        } else {
            clearToNewProject();
        }
    }

    private void resetFlowSettings() {
        UtaiteFlow.Settings fresh = new UtaiteFlow.Settings();
        flow.step = fresh.step;
        flow.lyrics = fresh.lyrics;
        flow.lyricsSyncedLrc = fresh.lyricsSyncedLrc;
        flow.lyricsSource = fresh.lyricsSource;
        flow.lyricsTrackName = fresh.lyricsTrackName;
        flow.lyricsArtistName = fresh.lyricsArtistName;
        clearLyricsTransientState();
        flow.pitchOn = fresh.pitchOn;
        flow.harmonyOn = fresh.harmonyOn;
        flow.finished = fresh.finished;
        flow.styleId = fresh.styleId;
        flow.bgMode = fresh.bgMode;
        flow.bgImageFile = fresh.bgImageFile;
        flow.subtitleOffsetSec = fresh.subtitleOffsetSec;
        flow.characterOn = fresh.characterOn;
        flow.characterFile = fresh.characterFile;
        flow.mouthFiles.clear();
        flow.characterMask = fresh.characterMask;
        flow.characterPosition = fresh.characterPosition;
        flow.characterScale = fresh.characterScale;
        flow.characterOffsetX = fresh.characterOffsetX;
        flow.characterOffsetY = fresh.characterOffsetY;
        flow.characterShadow = fresh.characterShadow;
        flow.characterOutline = fresh.characterOutline;
        flow.lipSyncOn = fresh.lipSyncOn;
        flow.swayOn = fresh.swayOn;
        flow.ytVideoId = fresh.ytVideoId;
        flow.ytTitle = fresh.ytTitle;
        flow.ytChannel = fresh.ytChannel;
        flow.ytOffsetMs = fresh.ytOffsetMs;
        clearYtTransientState();
    }

    private void applyFlowData(ProjectStore.ProjectData data) {
        flow.step = data.flowStep;
        flow.lyrics = data.flowLyrics == null ? "" : data.flowLyrics;
        flow.lyricsSyncedLrc = data.flowLyricsSyncedLrc == null
                ? "" : data.flowLyricsSyncedLrc;
        flow.lyricsSource = data.flowLyricsSource == null
                ? "" : data.flowLyricsSource;
        flow.lyricsTrackName = data.flowLyricsTrack == null
                ? "" : data.flowLyricsTrack;
        flow.lyricsArtistName = data.flowLyricsArtist == null
                ? "" : data.flowLyricsArtist;
        clearLyricsTransientState();
        flow.pitchOn = data.flowPitchOn;
        flow.harmonyOn = data.flowHarmonyOn;
        flow.finished = data.flowFinished;
        flow.styleId = UtaiteFlow.normalizeStyle(data.videoStyle);
        videoStyle = flow.styleId;
        flow.bgMode = data.flowBgMode == null ? "theme" : data.flowBgMode;
        flow.bgImageFile = data.flowBgImageFile == null
                ? "" : data.flowBgImageFile;
        flow.subtitleOffsetSec = data.flowSubtitleOffsetSec;
        flow.simpleMode = data.flowSimpleMode;
        flow.pitchStrength = data.flowPitchStrength;
        flow.characterOn = data.flowCharacterOn;
        flow.characterFile = data.flowCharacterFile == null
                ? "" : data.flowCharacterFile;
        flow.mouthFiles.clear();
        flow.mouthFiles.addAll(data.flowMouthFiles);
        flow.characterMask = data.flowCharacterMask == null
                ? "none" : data.flowCharacterMask;
        flow.characterPosition = data.flowCharacterPosition == null
                ? "center" : data.flowCharacterPosition;
        flow.characterScale = data.flowCharacterScale;
        flow.characterOffsetX = data.flowCharacterOffsetX;
        flow.characterOffsetY = data.flowCharacterOffsetY;
        flow.characterShadow = data.flowCharacterShadow;
        flow.characterOutline = data.flowCharacterOutline;
        flow.lipSyncOn = data.flowLipSyncOn;
        flow.swayOn = data.flowSwayOn;
        flow.ytVideoId = data.flowYtVideoId == null
                ? "" : data.flowYtVideoId;
        flow.ytTitle = data.flowYtTitle == null ? "" : data.flowYtTitle;
        flow.ytChannel = data.flowYtChannel == null
                ? "" : data.flowYtChannel;
        flow.ytOffsetMs = YoutubeKaraoke.clampOffsetMs(data.flowYtOffsetMs);
        clearYtTransientState();
        flowUndoSnapshot = null;
        flowFinishSummary = flow.finished ? "仕上げ済みです" : "";
        flowVocalBlobs = null;
        flowBlobsTrack = null;
        lastThumbnailUri = null;
    }

    private void clearToNewProject() {
        stopPlayback();
        loadingProject = true;
        tracks.clear();
        selectedTrack = -1;
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        master.normalize = prefs.getBoolean(PREF_NORMALIZE_DEFAULT, true);
        loopPlayback = prefs.getBoolean(PREF_LOOP_DEFAULT, false);
        countIn = prefs.getBoolean(PREF_COUNTIN_DEFAULT, true);
        bgEffect = prefs.getBoolean(PREF_BG_EFFECT, false);
        aspectId = prefs.getInt(PREF_ASPECT_DEFAULT, 100);
        audioFormatId = prefs.getString(PREF_AUDIO_FMT_DEFAULT, "wav");
        videoFormatId = prefs.getString(PREF_VIDEO_FMT_DEFAULT, "mp4");
        master.fadeInSec = 0;
        master.fadeOutSec = 0;
        master.glue = 0;
        master.limiter = true;
        master.loudness = false;
        master.targetLufs = -8.5;
        master.eqLowDb = 0;
        master.eqMidDb = 0;
        master.eqHighDb = 0;
        projectBpm = 120;
        recordMode = 0;
        videoStyle = UtaiteFlow.STYLE_CHARACTER;
        resetFlowSettings();
        flowBgBitmap = null;
        flowCharacterBitmap = null;
        flowMouthBitmaps.clear();
        flowImagesDirty = false;
        flowUndoSnapshot = null;
        flowFinishSummary = "";
        flowVocalBlobs = null;
        flowBlobsTrack = null;
        lastThumbnailUri = null;
        editAnalyses.clear();
        editOriginals.clear();
        editProcessed.clear();
        cleanupOriginals.clear();
        cleanupProcessed.clear();
        nrOriginals.clear();
        nrProcessed.clear();
        undoTrack = null;
        titleText = "";
        trimStartPermille = 0;
        trimEndPermille = 1000;
        currentProjectId = null;
        currentProjectName = "";
        currentProjectCreatedAtMs = 0;
        dirty = false;
        lastVideoUri = null;
        lastAudioUri = null;
        playPosFrames = 0;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .remove(PREF_LAST_PROJECT).apply();
        setContentView(buildUi());
        scheduleRender();
        loadingProject = false;
        updateControls();
        setStatusText("新しいプロジェクトです。録音ボタンを押して歌い始めよう");
    }

    private interface NameCallback { void onName(String name); }

    private void showNameDialog(String title, String initial, NameCallback callback) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(initial);
        input.setSelection(initial.length());
        input.setPadding(dp(20), dp(16), dp(20), dp(16));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("決定", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = initial;
                    callback.onName(name);
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    // ------------------------------------------------------------- library

    private void rebuildLibrary() {
        if (libraryLayout == null) return;
        Themes.Theme t = theme();
        List<ProjectStore.ProjectInfo> all =
                ProjectStore.listProjects(projectsRoot(), librarySortByName);
        long total = 0;
        for (ProjectStore.ProjectInfo info : all) total += info.sizeBytes;
        if (libraryHeader != null) {
            libraryHeader.setText("プロジェクト  " + all.size() + "件・"
                    + ProjectStore.formatBytes(total));
        }
        if (autosaveStateLabel != null) {
            autosaveStateLabel.setText(autosaveEnabled
                    ? "自動保存は有効（変更は自動で保存されます）"
                    : "自動保存は無効（今すぐ保存で保存してください）");
        }
        List<ProjectStore.ProjectInfo> shown =
                ProjectStore.filterProjects(all, libraryQuery);
        libraryLayout.removeAllViews();
        if (shown.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(all.isEmpty() ? "保存済みプロジェクトなし"
                    : "検索に一致するプロジェクトなし");
            empty.setTextSize(13);
            empty.setTextColor(t.muted);
            libraryLayout.addView(empty);
            return;
        }
        SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN);
        for (ProjectStore.ProjectInfo info : shown) {
            final String id = info.data.id;
            boolean isCurrent = id.equals(currentProjectId);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(cardBg(isCurrent));
            card.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.bottomMargin = dp(8);

            TextView name = new TextView(this);
            name.setText(info.data.name + (isCurrent ? "（開いています）" : ""));
            name.setTextSize(15);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextColor(t.text);
            card.addView(name);

            TextView sub = new TextView(this);
            double sec = info.data.durationFrames(SAMPLE_RATE) / (double) SAMPLE_RATE;
            sub.setText(dateFmt.format(new Date(info.data.updatedAtMs))
                    + " ・ トラック" + info.data.tracks.size() + "本"
                    + " ・ " + WaveMath.formatTime(sec)
                    + " ・ " + ProjectStore.formatBytes(info.sizeBytes));
            sub.setTextSize(12);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            sub.setTextColor(t.muted);
            sub.setPadding(0, dp(2), 0, 0);
            card.addView(sub);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(8), 0, 0);
            Button open = smallButton("開く");
            open.setEnabled(!isCurrent && !recording && !exporting);
            open.setOnClickListener(v -> onOpenProject(id));
            row.addView(open, weightedLp48(0));
            Button rename = smallButton("名前変更");
            rename.setOnClickListener(v -> showNameDialog("名前変更", info.data.name, newName ->
                    new Thread(() -> {
                        boolean ok;
                        synchronized (saveLock) {
                            ok = ProjectStore.renameProject(projectsRoot(), id,
                                    newName, System.currentTimeMillis());
                        }
                        handler.post(() -> {
                            if (ok) {
                                if (id.equals(currentProjectId)) {
                                    currentProjectName = newName;
                                    updateProjectLabel();
                                }
                                rebuildLibrary();
                            } else {
                                toast("名前変更に失敗しました");
                            }
                        });
                    }, "project-rename").start()));
            Button duplicate = smallButton("複製");
            duplicate.setOnClickListener(v -> new Thread(() -> {
                ProjectStore.ProjectData copy;
                synchronized (saveLock) {
                    copy = ProjectStore.duplicateProject(projectsRoot(), id,
                            ProjectStore.newId(System.currentTimeMillis()),
                            info.data.name + " のコピー", System.currentTimeMillis());
                }
                handler.post(() -> {
                    toast(copy != null ? "複製しました" : "複製に失敗しました");
                    rebuildLibrary();
                });
            }, "project-duplicate").start());
            Button delete = smallButton("削除");
            delete.setOnClickListener(v -> onDeleteProject(info));
            Button more = smallButton("その他");
            more.setContentDescription(info.data.name
                    + "の名前変更・複製・削除");
            more.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle(info.data.name)
                    .setItems(new String[]{"名前変更", "複製", "削除"},
                            (d, which) -> {
                                if (which == 0) rename.performClick();
                                else if (which == 1) duplicate.performClick();
                                else delete.performClick();
                            })
                    .setNegativeButton("キャンセル", null)
                    .show());
            row.addView(more, weightedLp48(dp(8)));
            card.addView(row);
            card.setClickable(true);
            card.setOnClickListener(v -> {
                if (!isCurrent) onOpenProject(id);
            });
            libraryLayout.addView(card, cardLp);
        }
    }

    private void onDeleteProject(ProjectStore.ProjectInfo info) {
        new AlertDialog.Builder(this)
                .setTitle("プロジェクトを削除")
                .setMessage("「" + info.data.name + "」を削除しますか？"
                        + "録音ファイルも消えます。元に戻せません。")
                .setPositiveButton("削除", (d, w) -> new Thread(() -> {
                    boolean ok;
                    synchronized (saveLock) {
                        ok = ProjectStore.deleteProject(info.dir);
                    }
                    handler.post(() -> {
                        if (info.data.id.equals(currentProjectId)) {
                            clearToNewProject();
                        }
                        toast(ok ? "削除しました" : "削除に失敗しました");
                        rebuildLibrary();
                    });
                }, "project-delete").start())
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void onOpenProject(String id) {
        if (recording || exporting || id.equals(currentProjectId)) return;
        if (dirty && (!tracks.isEmpty() || currentProjectId != null)) {
            new AlertDialog.Builder(this)
                    .setTitle("プロジェクトを開く")
                    .setMessage("現在の変更がまだ保存されていません。")
                    .setPositiveButton("保存して開く", (d, w) ->
                            saveCurrentProjectAsync(true, ok -> {
                                if (ok) loadProject(id);
                            }))
                    .setNegativeButton("破棄して開く", (d, w) -> loadProject(id))
                    .setNeutralButton("キャンセル", null)
                    .show();
        } else {
            loadProject(id);
        }
    }

    /** Load a project from disk (background) and apply it to the UI. */
    private void loadProject(String id) {
        setStatusText("プロジェクトを開いています…");
        new Thread(() -> {
            File dir = ProjectStore.projectDir(projectsRoot(), id);
            ProjectStore.ProjectData data = ProjectStore.readMeta(dir);
            List<Mixer.Track> loaded = new ArrayList<>();
            int skipped = 0;
            for (ProjectStore.TrackData td : data.tracks) {
                short[] pcm = ProjectStore.readWavMono(new File(dir, td.file));
                if (pcm == null) {
                    skipped++;
                    continue;
                }
                Mixer.Track track = new Mixer.Track(
                        td.name.isEmpty() ? "トラック" + (loaded.size() + 1) : td.name, pcm);
                track.gainDb = td.gainDb;
                track.pan = td.pan;
                track.offsetMs = td.offsetMs;
                track.eqLowDb = td.eqLowDb;
                track.eqMidDb = td.eqMidDb;
                track.eqHighDb = td.eqHighDb;
                track.comp = td.comp;
                track.reverb = td.reverb;
                track.role = td.role == null || td.role.isEmpty()
                        ? TrackRole.VOCAL : td.role;
                track.deess = td.deess;
                track.saturation = td.saturation;
                track.doubler = td.doubler;
                track.delay = td.delay;
                track.mute = td.mute;
                track.solo = td.solo;
                track.automation = Automation.decode(td.automation);
                track.compRegions.addAll(Takes.decodeRegions(td.compRegions));
                for (int j = 0; j < td.takeFiles.size(); j++) {
                    short[] takePcm = ProjectStore.readWavMono(
                            new File(dir, td.takeFiles.get(j)));
                    if (takePcm == null) continue;
                    Takes.Take take = new Takes.Take(
                            j < td.takeNames.size()
                                    && !td.takeNames.get(j).isEmpty()
                                    ? td.takeNames.get(j)
                                    : "テイク" + (j + 1),
                            takePcm);
                    take.file = td.takeFiles.get(j);
                    take.pcmDirty = false;
                    track.takes.add(take);
                }
                track.file = td.file;
                track.pcmDirty = false;
                loaded.add(track);
            }
            final int skippedCount = skipped;
            Bitmap bgBmp = decodeImageFile(
                    new File(dir, data.flowBgImageFile), 1600);
            Bitmap charBmp = decodeImageFile(
                    new File(dir, data.flowCharacterFile), 1600);
            List<Bitmap> mouthBmps = new ArrayList<>();
            for (String name : data.flowMouthFiles) {
                Bitmap bmp = decodeImageFile(new File(dir, name), 1600);
                if (bmp != null) mouthBmps.add(bmp);
            }
            handler.post(() -> {
                flowBgBitmap = bgBmp;
                flowCharacterBitmap = charBmp;
                flowMouthBitmaps.clear();
                flowMouthBitmaps.addAll(mouthBmps);
                flowImagesDirty = false;
                applyLoadedProject(data, loaded, skippedCount);
            });
        }, "project-loader").start();
    }

    private void applyLoadedProject(ProjectStore.ProjectData data,
                                    List<Mixer.Track> loaded, int skipped) {
        stopPlayback();
        loadingProject = true;
        tracks.clear();
        tracks.addAll(loaded);
        selectedTrack = tracks.isEmpty() ? -1 : 0;
        master.normalize = data.normalize;
        master.fadeInSec = data.fadeInSec;
        master.fadeOutSec = data.fadeOutSec;
        master.glue = data.glue;
        master.limiter = data.limiter;
        master.loudness = data.loudness;
        master.targetLufs = data.targetLufs;
        master.eqLowDb = data.masterEqLowDb;
        master.eqMidDb = data.masterEqMidDb;
        master.eqHighDb = data.masterEqHighDb;
        projectBpm = data.bpm;
        applyFlowData(data);
        editAnalyses.clear();
        editOriginals.clear();
        editProcessed.clear();
        undoTrack = null;
        titleText = data.title;
        trimStartPermille = data.trimStartPermille;
        trimEndPermille = data.trimEndPermille;
        themeBaseIndex = Themes.clampBase(data.baseIndex);
        themeAccentIndex = Themes.clampAccent(data.accentIndex);
        aspectId = data.aspectId;
        audioFormatId = data.audioFormatId;
        videoFormatId = data.videoFormatId;
        countIn = data.countIn;
        bgEffect = data.bgEffect;
        loopPlayback = data.loop;
        currentProjectId = data.id;
        currentProjectName = data.name;
        currentProjectCreatedAtMs = data.createdAtMs;
        dirty = false;
        lastVideoUri = null;
        lastAudioUri = null;
        playPosFrames = 0;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_LAST_PROJECT, data.id)
                .putBoolean(PREF_BG_EFFECT, bgEffect)
                .apply();
        persistTheme();
        setContentView(buildUi());
        scheduleRender();
        loadingProject = false;
        updateControls();
        updateProjectLabel();
        setStatusText("「" + data.name + "」を開きました"
                + (skipped > 0 ? "（読めないトラック" + skipped + "本をスキップ）" : ""));
    }

    // ------------------------------------------- launch restore / migration

    private void restoreOnLaunch() {
        new Thread(() -> {
            migrateLegacyRecordings();
            String lastId = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString(PREF_LAST_PROJECT, null);
            if (lastId != null
                    && ProjectStore.projectDir(projectsRoot(), lastId).isDirectory()) {
                handler.post(() -> loadProject(lastId));
                return;
            }
            List<ProjectStore.ProjectInfo> all =
                    ProjectStore.listProjects(projectsRoot(), false);
            if (!all.isEmpty()) {
                String newest = all.get(0).data.id;
                handler.post(() -> loadProject(newest));
            } else {
                handler.post(this::rebuildLibrary);
            }
        }, "project-restore").start();
    }

    /**
     * One-time migration: v1/v2 kept raw recordings in recordings/*.wav
     * with no list. Turn each into a one-track project so nothing is
     * lost. Runs once (flag in prefs), even if the user later deletes
     * the migrated projects.
     */
    private void migrateLegacyRecordings() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.getBoolean(PREF_LEGACY_MIGRATED, false)) return;
        File legacyDir = new File(getFilesDir(), "recordings");
        File[] files = legacyDir.listFiles((dir, name) -> name.endsWith(".wav"));
        if (files != null) {
            java.util.Arrays.sort(files,
                    (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            int index = 0;
            for (File wav : files) {
                try {
                    long mtime = wav.lastModified() > 0
                            ? wav.lastModified() : System.currentTimeMillis();
                    String id = ProjectStore.newId(mtime) + "_legacy" + (index++);
                    File dir = ProjectStore.projectDir(projectsRoot(), id);
                    if (dir.exists()) continue;
                    if (!dir.mkdirs()) continue;
                    ProjectStore.copyFile(wav, new File(dir, "track_1.wav"));
                    short[] pcm = ProjectStore.readWavMono(wav);
                    ProjectStore.ProjectData data = new ProjectStore.ProjectData();
                    data.id = id;
                    data.name = "以前の録音 " + new SimpleDateFormat(
                            "yyyy/MM/dd HH:mm", Locale.JAPAN).format(new Date(mtime));
                    data.createdAtMs = mtime;
                    data.updatedAtMs = mtime;
                    data.title = data.name;
                    ProjectStore.TrackData td = new ProjectStore.TrackData();
                    td.file = "track_1.wav";
                    td.name = "録音1";
                    td.frames = pcm == null ? Math.max(0, (wav.length() - 44) / 2)
                            : pcm.length;
                    data.tracks.add(td);
                    ProjectStore.writeMeta(dir, data);
                } catch (Exception ignored) {
                    // One bad legacy file must not block the rest or startup.
                }
            }
        }
        prefs.edit().putBoolean(PREF_LEGACY_MIGRATED, true).apply();
    }

    // ------------------------------------------------- v2.10 feature set
    // Ported from HanautAI (timing, comping, automation, cleanup,
    // harmony voices, mastering, MIDI) and integrated with the
    // existing strip/auto-mix/noise-reduction instead of duplicating.

    private String recordModeLabel() {
        return recordMode == 1 ? "パンチイン"
                : recordMode == 2 ? "ループ録音" : "通常録音";
    }

    private void cycleRecordMode() {
        recordMode = (recordMode + 1) % 3;
        if (recordModeKeyRef != null) {
            recordModeKeyRef.setText(recordModeLabel());
        }
        setStatusText(recordMode == 0
                ? "通常録音（新しいレーン）"
                : recordMode == 1
                        ? "パンチイン（選択レーンの再生位置から上書き）"
                        : "ループ録音（トリミング範囲を繰り返してテイクを貯める）");
    }

    /** Editor page 3: automation points, cleanup, takes/comping. */
    private void buildAutomationTakePage(Mixer.Track track) {
        Themes.Theme t = theme();
        editorPageContainer.addView(sectionLabel(
                "自動化（再生位置に点を追加・" + track.automation.totalPoints()
                        + "点）"));
        LinearLayout paramRow = new LinearLayout(this);
        paramRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] paramLabels = {"音量", "パン", "リバーブ送り", "ディレイ送り"};
        Automation.Param[] params = Automation.Param.values();
        for (int i = 0; i < params.length; i++) {
            final Automation.Param param = params[i];
            Button key = secondaryButton(paramLabels[i]);
            key.setTextSize(12);
            key.setSingleLine(true);
            boolean active = automationParam == param;
            key.setBackground(chipBg(active));
            key.setTextColor(buttonTextColors(active ? t.onInk : t.keyText));
            if (active) {
                key.setPaintFlags(key.getPaintFlags()
                        | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            }
            key.setOnClickListener(v -> {
                automationParam = param;
                rebuildTrackEditor();
            });
            paramRow.addView(key, weightedLp48(i == 0 ? 0 : dp(6)));
        }
        editorPageContainer.addView(paramRow);
        // Value slider scaled to the parameter range (0..1000 steps).
        double current = Automation.trackValue(track, automationParam,
                playPosFrames / (double) SAMPLE_RATE);
        int initial = (int) Math.round((current - automationParam.min)
                / (automationParam.max - automationParam.min) * 1000);
        final double[] valueBox = {current};
        addEditorSlider(sliderRow(automationParam.label + "の値", 0, 1000,
                initial,
                v -> formatAutomationValue(automationParam,
                        automationParam.min + v / 1000.0
                                * (automationParam.max - automationParam.min)),
                v -> valueBox[0] = automationParam.min + v / 1000.0
                        * (automationParam.max - automationParam.min)));
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        Button addPoint = primaryButton("再生位置に点を追加");
        addPoint.setTextSize(13);
        addPoint.setSingleLine(true);
        addPoint.setOnClickListener(v -> {
            double timeSec = playPosFrames / (double) SAMPLE_RATE;
            Automation.upsert(track.automation, automationParam,
                    timeSec, valueBox[0]);
            scheduleRender();
            rebuildTrackEditor();
            toast(automationParam.label + "の点を"
                    + WaveMath.formatTime(timeSec) + "に追加しました");
        });
        autoRow.addView(addPoint, weightedLp48(0));
        Button clearPoints = secondaryButton("点を全消去");
        clearPoints.setTextSize(13);
        clearPoints.setSingleLine(true);
        clearPoints.setOnClickListener(v -> {
            track.automation.clear();
            scheduleRender();
            rebuildTrackEditor();
            toast("自動化の点を消しました");
        });
        autoRow.addView(clearPoints, weightedLp48(dp(8)));
        editorPageContainer.addView(autoRow);

        Cleanup.Settings cleanup = cleanupSettings.get(track);
        if (cleanup == null) {
            cleanup = new Cleanup.Settings();
            cleanupSettings.put(track, cleanup);
        }
        final Cleanup.Settings cs = cleanup;
        boolean cleanupApplied = cleanupProcessed.containsKey(track)
                && track.pcm == cleanupProcessed.get(track);
        editorPageContainer.addView(sectionLabel(cleanupApplied
                ? "クリーンアップ（処理後を再生中）"
                : "クリーンアップ（ゲート・ブレス・歯擦音）"));
        addEditorSlider(sliderRow("ゲート", 0, 100,
                cs.gateThresholdDb <= -79 ? 0
                        : (int) Math.round((cs.gateThresholdDb + 79) / 49 * 100),
                v -> v == 0 ? "切" : Math.round(-79 + v / 100.0 * 49) + "dB",
                v -> cs.gateThresholdDb = v == 0 ? -79 : -79 + v / 100.0 * 49));
        addEditorSlider(sliderRow("ブレス低減", 0, 100,
                (int) Math.round(cs.breathReduction * 100),
                v -> v + "%", v -> cs.breathReduction = v / 100.0));
        addEditorSlider(sliderRow("歯擦音", 0, 100,
                (int) Math.round(cs.sibilanceReduction * 100),
                v -> v + "%", v -> cs.sibilanceReduction = v / 100.0));
        LinearLayout cleanupRow = new LinearLayout(this);
        cleanupRow.setOrientation(LinearLayout.HORIZONTAL);
        Button applyCleanup = primaryButton("クリーンアップ適用");
        applyCleanup.setTextSize(13);
        applyCleanup.setSingleLine(true);
        applyCleanup.setOnClickListener(v -> applyCleanup(track, cs));
        cleanupRow.addView(applyCleanup, weightedLp48(0));
        if (cleanupProcessed.containsKey(track)) {
            Button undoCleanup = secondaryButton("取り消し");
            undoCleanup.setTextSize(13);
            undoCleanup.setOnClickListener(v -> {
                track.pcm = cleanupOriginals.get(track);
                track.pcmDirty = true;
                cleanupOriginals.remove(track);
                cleanupProcessed.remove(track);
                rebuildTrackUi();
                scheduleRender();
                toast("クリーンアップを取り消しました");
            });
            cleanupRow.addView(undoCleanup, weightedLp48(dp(8)));
        }
        editorPageContainer.addView(cleanupRow);

        editorPageContainer.addView(sectionLabel(
                "テイク（" + track.takes.size() + "件・コンプ区間"
                        + track.compRegions.size() + "件）"));
        LinearLayout takeRow = new LinearLayout(this);
        takeRow.setOrientation(LinearLayout.HORIZONTAL);
        Button saveTake = secondaryButton("現在をテイク保存");
        saveTake.setTextSize(12);
        saveTake.setSingleLine(true);
        saveTake.setOnClickListener(v -> {
            track.takes.add(new Takes.Take(
                    "テイク" + (track.takes.size() + 1), track.pcm.clone()));
            markDirty();
            rebuildTrackEditor();
            toast("テイクを保存しました（" + track.takes.size() + "件）");
        });
        takeRow.addView(saveTake, weightedLp48(0));
        Button chooseTake = secondaryButton("区間にテイク割当");
        chooseTake.setTextSize(12);
        chooseTake.setSingleLine(true);
        chooseTake.setOnClickListener(v -> showCompAssignDialog(track));
        takeRow.addView(chooseTake, weightedLp48(dp(6)));
        Button applyComp = secondaryButton("コンプ適用");
        applyComp.setTextSize(12);
        applyComp.setSingleLine(true);
        applyComp.setOnClickListener(v -> applyComp(track));
        takeRow.addView(applyComp, weightedLp48(dp(6)));
        editorPageContainer.addView(takeRow);
    }

    private String formatAutomationValue(Automation.Param param, double value) {
        switch (param) {
            case VOLUME_DB:
                return String.format(Locale.US, "%+.1fdB", value);
            case PAN:
                return value == 0 ? "中央"
                        : String.format(Locale.US, "%+.2f", value);
            default:
                return Math.round(value * 100) + "%";
        }
    }

    /** Cleanup chain; integrates with (does not replace) noise reduction. */
    private void applyCleanup(Mixer.Track track, Cleanup.Settings settings) {
        if (track.pcm == null || track.pcm.length == 0) return;
        if (settings.isTransparent()) {
            toast("ゲート・ブレス・歯擦音のどれかを上げてください");
            return;
        }
        short[] source = cleanupOriginals.getOrDefault(track, track.pcm);
        Cleanup.Settings copy = new Cleanup.Settings();
        copy.gateThresholdDb = settings.gateThresholdDb;
        copy.breathReduction = settings.breathReduction;
        copy.sibilanceReduction = settings.sibilanceReduction;
        copy.silenceGate = settings.silenceGate;
        setStatusText("クリーンアップ中…");
        new Thread(() -> {
            PitchEdit.Analysis analysis = editAnalyses.get(track);
            boolean[] voiced = Cleanup.voicedFlags(
                    analysis, source.length, SAMPLE_RATE);
            Cleanup.Result result = Cleanup.apply(
                    source, SAMPLE_RATE, copy, voiced);
            handler.post(() -> {
                cleanupOriginals.put(track, source);
                cleanupProcessed.put(track, result.pcm);
                track.pcm = result.pcm;
                track.pcmDirty = true;
                rebuildTrackUi();
                scheduleRender();
                String msg = "クリーンアップ適用（ブレス"
                        + result.report.breathSegments + "区間・歯擦音"
                        + result.report.sibilanceSegments + "区間）";
                setStatusText(msg);
                toast(msg);
            });
        }, "cleanup").start();
    }

    private void showCompAssignDialog(Mixer.Track track) {
        if (track.takes.isEmpty()) {
            toast("先にテイクを保存するか、ループ録音してください");
            return;
        }
        String[] items = new String[track.takes.size()];
        for (int i = 0; i < items.length; i++) {
            items[i] = track.takes.get(i).name + "（"
                    + WaveMath.formatTime(track.takes.get(i).pcm.length
                            / (double) SAMPLE_RATE) + "）";
        }
        new AlertDialog.Builder(this)
                .setTitle("トリミング範囲に割り当てるテイク")
                .setItems(items, (d, which) -> {
                    int[] trim = currentTrimFrames();
                    double start = trim[0] / (double) SAMPLE_RATE
                            - track.offsetMs / 1000.0;
                    double end = trim[1] / (double) SAMPLE_RATE
                            - track.offsetMs / 1000.0;
                    track.compRegions.removeIf(r ->
                            Math.abs(r.startSec - Math.max(0, start)) < 0.01);
                    track.compRegions.add(new Takes.Region(
                            Math.max(0, start), Math.max(start + 0.1, end), which));
                    markDirty();
                    rebuildTrackEditor();
                    toast(items[which] + "を区間に割り当てました");
                })
                .show();
    }

    private void applyComp(Mixer.Track track) {
        if (track.takes.isEmpty() || track.compRegions.isEmpty()) {
            toast("テイクと区間の割り当てが必要です");
            return;
        }
        short[] comped = Takes.renderComp(track.pcm, track.takes,
                track.compRegions, SAMPLE_RATE, 0.01);
        track.takes.add(new Takes.Take(
                "コンプ前" + (track.takes.size() + 1), track.pcm.clone()));
        track.pcm = comped;
        track.pcmDirty = true;
        rebuildTrackUi();
        scheduleRender();
        toast("コンプを適用しました（元の音はテイクに保持）");
    }

    // ---------------------------------------------------------- harmony

    private void showHarmonyDialog() {
        String[] items = {"+3度", "-3度", "+5度", "-5度", "上下一括",
                "4声", "オクターブ上下", "コーラス×2", "コーラス×4",
                "コード指定で上下一括…"};
        new AlertDialog.Builder(this)
                .setTitle("ハモリ生成")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: addHarmonyVoices(Harmony.preset("upper3"), null, "+3度"); break;
                        case 1: addHarmonyVoices(Harmony.preset("lower3"), null, "-3度"); break;
                        case 2: addHarmonyVoices(Harmony.preset("upper5"), null, "+5度"); break;
                        case 3: addHarmonyVoices(Harmony.preset("lower5"), null, "-5度"); break;
                        case 4: addHarmonyVoices(Harmony.preset("sandwich"), null, "上下"); break;
                        case 5: addHarmonyVoices(Harmony.preset("full"), null, "4声"); break;
                        case 6: addHarmonyVoices(Harmony.preset("octave"), null, "オクターブ"); break;
                        case 7: addHarmonyVoices(Harmony.chorusVoices(2), null, "コーラス"); break;
                        case 8: addHarmonyVoices(Harmony.chorusVoices(4), null, "コーラス"); break;
                        default: showChordDialog(); break;
                    }
                })
                .show();
    }

    private void showChordDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("例: Am / F#m7 / G7");
        input.setPadding(dp(20), dp(16), dp(20), dp(16));
        new AlertDialog.Builder(this)
                .setTitle("コード指定（コードトーンに吸着）")
                .setView(input)
                .setPositiveButton("生成", (d, w) -> {
                    Harmony.Chord chord = Harmony.parseChord(
                            input.getText().toString());
                    if (chord == null) {
                        toast("コードを読み取れませんでした（例: Am）");
                        return;
                    }
                    addHarmonyVoices(Harmony.preset("sandwich"), chord,
                            chord.name + "上下");
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    /**
     * Generate harmony voices. When the voices do not fit in the
     * remaining lanes (max 4 tracks), they are summed into one lane
     * so 4-voice/chorus still works on a full studio.
     */
    private void addHarmonyVoices(List<Harmony.Voice> voices,
                                  Harmony.Chord chord, String label) {
        Mixer.Track track = editTrack();
        if (track == null || voices.isEmpty()) return;
        if (tracks.size() >= MAX_TRACKS) {
            toast("トラックは最大" + MAX_TRACKS + "本です");
            return;
        }
        if (!TrackRole.isVocalLike(track.role)) {
            toast("伴奏レーンからはハモリを作りません");
            return;
        }
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis == null) {
            analyzeForEdit(track);
            toast("解析が終わったらもう一度押してください");
            return;
        }
        short[] source = editOriginals.getOrDefault(track, track.pcm);
        updateEditInfo("ハモリ生成中…");
        new Thread(() -> {
            List<short[]> rendered = new ArrayList<>();
            for (Harmony.Voice voice : voices) {
                List<PitchEdit.Blob> blobs = Harmony.voiceBlobs(
                        analysis, voice, editKeyRoot, editScale, chord);
                rendered.add(PitchEdit.synthesize(
                        source, analysis, blobs, 1.0, 25));
            }
            handler.post(() -> {
                if (tracks.size() >= MAX_TRACKS) return;
                int free = MAX_TRACKS - tracks.size();
                if (voices.size() <= free) {
                    for (int i = 0; i < voices.size(); i++) {
                        Harmony.Voice voice = voices.get(i);
                        Mixer.Track harmony = new Mixer.Track(
                                track.name + " ハモリ" + voice.label,
                                rendered.get(i));
                        harmony.role = TrackRole.HARMONY;
                        harmony.gainDb = voice.volumeDb + 4;
                        harmony.pan = voice.pan;
                        harmony.reverb = 0.3;
                        harmony.offsetMs = track.offsetMs + voice.delayMs;
                        tracks.add(harmony);
                    }
                } else {
                    int len = 0;
                    for (short[] pcm : rendered) len = Math.max(len, pcm.length);
                    float[] sum = new float[len];
                    for (int i = 0; i < voices.size(); i++) {
                        double g = Mixer.dbToGain(voices.get(i).volumeDb + 4);
                        short[] pcm = rendered.get(i);
                        int delay = voices.get(i).delayMs * SAMPLE_RATE / 1000;
                        for (int n = 0; n < pcm.length && n + delay < len; n++) {
                            sum[n + delay] += pcm[n] / 32768f * (float) g;
                        }
                    }
                    short[] harmonyPcm = new short[len];
                    for (int n = 0; n < len; n++) {
                        double v = Math.max(-1, Math.min(1, sum[n]));
                        harmonyPcm[n] = (short) Math.round(v * 32767);
                    }
                    Mixer.Track harmony = new Mixer.Track(
                            track.name + " ハモリ" + label, harmonyPcm);
                    harmony.role = TrackRole.HARMONY;
                    harmony.reverb = 0.3;
                    harmony.offsetMs = track.offsetMs;
                    tracks.add(harmony);
                }
                lastVideoUri = null;
                lastAudioUri = null;
                rebuildTrackUi();
                scheduleRender();
                updateEditInfo("ハモリ追加済");
                toast("ハモリ" + label + "を追加しました");
            });
        }, "harmony").start();
    }


    // ---------------------------------------------- timing / guide align

    private void nudgeBlobTiming(double shiftDeltaSec, double stretchFactor) {
        if (selectedBlob == null) {
            toast("先に音符を選んでください");
            return;
        }
        pushEditUndo();
        selectedBlob.timingShiftSec = Math.max(-0.5, Math.min(0.5,
                selectedBlob.timingShiftSec + shiftDeltaSec));
        selectedBlob.timingStretch = Math.max(0.5, Math.min(2,
                selectedBlob.timingStretch * stretchFactor));
        updateEditInfo(String.format(Locale.US, "ずれ%+.0fms ×%.2f",
                selectedBlob.timingShiftSec * 1000,
                selectedBlob.timingStretch));
        applyPitchEdit(false);
    }

    private void resetBlobTiming() {
        Mixer.Track track = editTrack();
        PitchEdit.Analysis analysis =
                track == null ? null : editAnalyses.get(track);
        if (analysis == null) return;
        pushEditUndo();
        for (PitchEdit.Blob b : analysis.blobs) {
            b.timingShiftSec = 0;
            b.timingStretch = 1;
        }
        applyPitchEdit(false);
        toast("タイミング編集を取り消しました");
    }

    /** Align the edit track's notes to a guide lane's note onsets. */
    private void alignToGuide() {
        Mixer.Track track = editTrack();
        if (track == null) return;
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis == null) {
            analyzeForEdit(track);
            toast("解析が終わったらもう一度押してください");
            return;
        }
        Mixer.Track guide = null;
        for (Mixer.Track candidate : tracks) {
            if (candidate == track) continue;
            if (!TrackRole.isVocalLike(candidate.role)) {
                guide = candidate;
                break;
            }
            if (guide == null) guide = candidate;
        }
        if (guide == null) {
            toast("ガイドになるレーンがありません");
            return;
        }
        final Mixer.Track guideTrack = guide;
        updateEditInfo("ガイド解析中…");
        new Thread(() -> {
            PitchEdit.Analysis guideAnalysis = PitchEdit.analyze(
                    guideTrack.pcm, SAMPLE_RATE, editKeyRoot, editScale);
            double offsetDelta = (guideTrack.offsetMs - track.offsetMs)
                    / 1000.0;
            List<PitchEdit.Blob> guideBlobs = new ArrayList<>();
            for (PitchEdit.Blob b : guideAnalysis.blobs) {
                PitchEdit.Blob shifted = b.copy();
                shifted.startTime += offsetDelta;
                shifted.endTime += offsetDelta;
                guideBlobs.add(shifted);
            }
            Timing.AlignResult result = Timing.alignToGuide(
                    analysis.blobs, guideBlobs, 0.85, 0.25, true);
            handler.post(() -> {
                if (result.matched == 0) {
                    updateEditInfo("整列なし");
                    toast("ガイドと合う音符がありませんでした");
                    return;
                }
                pushEditUndo();
                analysis.blobs = result.blobs;
                selectedBlob = analysis.blobs.isEmpty()
                        ? null : analysis.blobs.get(0);
                showEditAnalysis(track, analysis);
                applyPitchEdit(false);
                String msg = "ガイド整列 " + result.matched + "音符・平均"
                        + Math.round(result.meanShiftMs) + "ms";
                updateEditInfo(msg);
                toast(msg);
            });
        }, "guide-align").start();
    }

    // ------------------------------------------------------- mastering

    private void showMasteringDialog() {
        if (tracks.isEmpty()) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        String[] items = {"歌ってみた投稿 (-8.5 LUFS)", "配信 (-14 LUFS)",
                "ナチュラル (-16 LUFS)", "リファレンス曲に合わせる…"};
        new AlertDialog.Builder(this)
                .setTitle("AIマスタリング")
                .setItems(items, (d, which) -> {
                    if (which < 3) {
                        applyMasteringProfile(Mastering.PROFILE_IDS[which]);
                    } else {
                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("audio/*");
                        startActivityForResult(intent, REQ_REFERENCE_IMPORT);
                    }
                })
                .show();
    }

    private float[] currentMixFloat() {
        Mixer.Master snapshot = new Mixer.Master();
        snapshot.normalize = false;
        snapshot.fadeInSec = master.fadeInSec;
        snapshot.fadeOutSec = master.fadeOutSec;
        snapshot.glue = master.glue;
        snapshot.limiter = master.limiter;
        return Mixer.render(new ArrayList<>(tracks), SAMPLE_RATE, snapshot);
    }

    private void applyMasteringProfile(String profileId) {
        setStatusText("マスタリング解析中…");
        new Thread(() -> {
            float[] mix = currentMixFloat();
            Mastering.Plan plan = Mastering.planProfile(
                    mix, SAMPLE_RATE, master, profileId, 0.7);
            handler.post(() -> {
                Mastering.applyPlan(master, plan);
                rebuildMasterPanel();
                scheduleRender();
                setStatusText(plan.summary);
                toast(plan.summary);
            });
        }, "mastering").start();
    }

    private void applyReferenceMastering(short[] referenceMono) {
        setStatusText("リファレンス解析中…");
        new Thread(() -> {
            float[] mix = currentMixFloat();
            float[] ref = new float[referenceMono.length * 2];
            for (int i = 0; i < referenceMono.length; i++) {
                ref[i * 2] = referenceMono[i] / 32768f;
                ref[i * 2 + 1] = ref[i * 2];
            }
            Mastering.Plan plan = Mastering.planReference(
                    mix, ref, SAMPLE_RATE, master, 0.7);
            handler.post(() -> {
                Mastering.applyPlan(master, plan);
                rebuildMasterPanel();
                scheduleRender();
                setStatusText(plan.summary);
                toast(plan.summary);
            });
        }, "mastering-ref").start();
    }

    private void rebuildMasterPanel() {
        LinearLayout fresh = buildMasterPanel(theme());
        if (editPanelLayout.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) editPanelLayout.getParent();
            int index = parent.indexOfChild(editPanelLayout);
            parent.removeView(editPanelLayout);
            editPanelLayout = fresh;
            parent.addView(fresh, index);
        } else {
            editPanelLayout = fresh;
        }
    }

    // ------------------------------------------- stems / normalised / MIDI

    /** Stem export: every audible track as its own file, one zip. */
    private void exportStems() {
        if (tracks.isEmpty() || exporting) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        Formats.AudioFormatInfo format = selectedAudioFormat();
        if (format == null) {
            toast("使える音声形式がありません");
            return;
        }
        exporting = true;
        setStatusText("ステム書き出し中…");
        updateControls();
        new Thread(() -> {
            try {
                File zipFile = new File(getCacheDir(), "utaite-stems.zip");
                try (java.util.zip.ZipOutputStream zip =
                             new java.util.zip.ZipOutputStream(
                                     new BufferedOutputStream(
                                             new FileOutputStream(zipFile)))) {
                    for (int i = 0; i < tracks.size(); i++) {
                        Mixer.Track track = tracks.get(i);
                        List<Mixer.Track> solo = new ArrayList<>();
                        Mixer.Track copy = copyTrackForStem(track);
                        solo.add(copy);
                        Mixer.Master stemMaster = new Mixer.Master();
                        stemMaster.normalize = false;
                        stemMaster.loudness = master.loudness;
                        stemMaster.targetLufs = master.targetLufs;
                        stemMaster.limiter = master.limiter;
                        stemMaster.glue = master.glue;
                        float[] rendered = Mixer.render(
                                solo, SAMPLE_RATE, stemMaster);
                        short[] pcm = Mixer.toPcm16(rendered);
                        File tmp = new File(getCacheDir(),
                                "stem-" + i + "." + format.ext);
                        AudioExporter.encode(pcm, SAMPLE_RATE, format.id, tmp,
                                null, exportCancelled);
                        String entryName = String.format(Locale.US, "%02d_%s.%s",
                                i + 1, sanitizeFileName(track.name), format.ext);
                        zip.putNextEntry(new java.util.zip.ZipEntry(entryName));
                        try (FileInputStream in = new FileInputStream(tmp)) {
                            byte[] buf = new byte[64 * 1024];
                            int n;
                            while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
                        }
                        zip.closeEntry();
                    }
                }
                String base = titleText.trim().isEmpty()
                        ? "utaite_" + timestamp()
                        : sanitizeFileName(titleText.trim());
                Uri saved = saveFileToDownloads(zipFile,
                        base + "_stems.zip", "application/zip");
                handler.post(() -> {
                    exporting = false;
                    setStatusText("ステムを保存しました（" + tracks.size()
                            + "本・zip）");
                    toast("ステム一括書き出し完了");
                    updateControls();
                    shareUri(saved, "application/zip");
                });
            } catch (Exception e) {
                handler.post(() -> {
                    exporting = false;
                    setStatusText("ステム書き出しに失敗しました");
                    toast("ステム書き出し失敗: " + e.getMessage());
                    updateControls();
                });
            }
        }, "stem-export").start();
    }

    private Mixer.Track copyTrackForStem(Mixer.Track t) {
        Mixer.Track copy = new Mixer.Track(t.name, t.pcm);
        copy.gainDb = t.gainDb;
        copy.pan = t.pan;
        copy.eqLowDb = t.eqLowDb;
        copy.eqMidDb = t.eqMidDb;
        copy.eqHighDb = t.eqHighDb;
        copy.comp = t.comp;
        copy.reverb = t.reverb;
        copy.role = t.role;
        copy.deess = t.deess;
        copy.saturation = t.saturation;
        copy.doubler = t.doubler;
        copy.delay = t.delay;
        copy.offsetMs = t.offsetMs;
        copy.mute = false;
        copy.solo = false;
        copy.automation = t.automation == null
                ? new Automation.Lanes() : t.automation.copy();
        return copy;
    }

    /** Normalised export: loudness to the master target, -1 dBTP. */
    private void exportNormalizedAudio() {
        if (tracks.isEmpty() || exporting) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        Formats.AudioFormatInfo format = selectedAudioFormat();
        if (format == null) {
            toast("使える音声形式がありません");
            return;
        }
        exporting = true;
        setStatusText("正規化書き出し中…");
        updateControls();
        new Thread(() -> {
            try {
                float[] mix = currentMixFloat();
                double gainDb = Mixer.normalizeExport(
                        mix, SAMPLE_RATE, master.targetLufs, -1.0);
                double lufs = Mixer.measureLufs(mix, SAMPLE_RATE);
                double tp = Mixer.measureTruePeakDb(mix);
                int[] trim = currentTrimFrames();
                int frames = Math.min(mix.length / 2, trim[1]) - trim[0];
                short[] pcm = new short[Math.max(0, frames) * 2];
                for (int i = 0; i < frames; i++) {
                    int src = (trim[0] + i) * 2;
                    pcm[i * 2] = (short) Math.round(
                            Math.max(-1, Math.min(1, mix[src])) * 32767);
                    pcm[i * 2 + 1] = (short) Math.round(
                            Math.max(-1, Math.min(1, mix[src + 1])) * 32767);
                }
                File tmp = new File(getCacheDir(),
                        "utaite-normalized." + format.ext);
                AudioExporter.encode(pcm, SAMPLE_RATE, format.id, tmp,
                        null, exportCancelled);
                String base = titleText.trim().isEmpty()
                        ? "utaite_" + timestamp()
                        : sanitizeFileName(titleText.trim());
                Uri saved = saveToMediaStore(tmp, base + "." + format.ext,
                        format.mime,
                        Environment.DIRECTORY_MUSIC + "/utAIte", false);
                handler.post(() -> {
                    exporting = false;
                    lastAudioUri = saved;
                    lastAudioMime = format.mime;
                    String msg = String.format(Locale.US,
                            "正規化書き出し完了 %.1f LUFS / %.1f dBTP（%+.1fdB）",
                            lufs, tp, gainDb);
                    setStatusText(msg);
                    toast(msg);
                    updateControls();
                });
            } catch (Exception e) {
                handler.post(() -> {
                    exporting = false;
                    setStatusText("正規化書き出しに失敗しました");
                    toast("書き出し失敗: " + e.getMessage());
                    updateControls();
                });
            }
        }, "normalized-export").start();
    }

    /** Audio-to-MIDI for the selected (or edit) track. */
    private void exportMidi() {
        Mixer.Track track = editTrack();
        if (track == null) {
            toast("先にトラックを選んでください");
            return;
        }
        PitchEdit.Analysis analysis = editAnalyses.get(track);
        if (analysis == null) {
            setStatusText("MIDI用に解析中…");
            new Thread(() -> {
                PitchEdit.Analysis a = PitchEdit.analyze(
                        track.pcm, SAMPLE_RATE, editKeyRoot, editScale);
                handler.post(() -> {
                    editAnalyses.put(track, a);
                    writeMidiFile(track, a);
                });
            }, "midi-analyze").start();
            return;
        }
        writeMidiFile(track, analysis);
    }

    private void writeMidiFile(Mixer.Track track, PitchEdit.Analysis analysis) {
        List<MidiExport.Note> notes = MidiExport.blobsToNotes(
                analysis.blobs, track.offsetMs / 1000.0);
        if (notes.isEmpty()) {
            toast("音符が検出できませんでした");
            return;
        }
        byte[] smf = MidiExport.encode(notes, projectBpm, track.name);
        new Thread(() -> {
            try {
                File tmp = new File(getCacheDir(), "utaite-midi.mid");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(smf);
                }
                String base = titleText.trim().isEmpty()
                        ? sanitizeFileName(track.name)
                        : sanitizeFileName(titleText.trim());
                Uri saved = saveFileToDownloads(
                        tmp, base + ".mid", "audio/midi");
                handler.post(() -> {
                    setStatusText("MIDIを保存しました（" + notes.size() + "音符）");
                    toast("MIDI書き出し完了（" + notes.size() + "音符）");
                    shareUri(saved, "audio/midi");
                });
            } catch (Exception e) {
                handler.post(() -> toast("MIDI書き出し失敗: " + e.getMessage()));
            }
        }, "midi-export").start();
    }

    /** Save a file to Downloads (API 29+) or Music/utAIte (older). */
    private Uri saveFileToDownloads(File source, String displayName,
                                    String mimeType) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/utAIte");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    MediaStore.Downloads.getContentUri(
                            MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (uri == null) throw new IOException("保存先を作れませんでした");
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
        }
        return saveToMediaStore(source, displayName, mimeType,
                Environment.DIRECTORY_MUSIC + "/utAIte", false);
    }

    // --------------------------------------------------------- handoff

    private Handoff.Project buildHandoffProject() {
        Handoff.Project project = new Handoff.Project();
        project.title = titleText.trim().isEmpty()
                ? currentProjectName : titleText.trim();
        project.exportedAt = new SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date());
        project.sampleRate = SAMPLE_RATE;
        project.bpm = projectBpm;
        project.targetLufs = master.loudness ? master.targetLufs : null;
        project.limiter = master.limiter;
        project.glue = master.glue;
        project.fadeInSec = master.fadeInSec;
        project.fadeOutSec = master.fadeOutSec;
        project.normalize = master.normalize;
        project.masterEqLowDb = master.eqLowDb;
        project.masterEqMidDb = master.eqMidDb;
        project.masterEqHighDb = master.eqHighDb;
        project.videoStyle = flow.styleId;
        project.aspect = aspectId == 101 ? "1:1"
                : aspectId == 102 ? "16:9" : "9:16";
        for (int i = 0; i < tracks.size(); i++) {
            Mixer.Track t = tracks.get(i);
            Handoff.TrackData td = new Handoff.TrackData();
            td.id = "t" + (i + 1);
            td.name = t.name;
            td.role = t.role;
            td.file = "tracks/" + td.id + ".wav";
            td.offsetMs = t.offsetMs;
            td.gainDb = t.gainDb;
            td.pan = t.pan;
            td.mute = t.mute;
            td.solo = t.solo;
            td.eqLowDb = t.eqLowDb;
            td.eqMidDb = t.eqMidDb;
            td.eqHighDb = t.eqHighDb;
            td.comp = t.comp;
            td.deess = t.deess;
            td.saturation = t.saturation;
            td.doubler = t.doubler;
            td.reverb = t.reverb;
            td.delay = t.delay;
            td.automation = t.automation == null
                    ? new Automation.Lanes() : t.automation.copy();
            td.takeCount = t.takes.size();
            td.compRegions.addAll(t.compRegions);
            PitchEdit.Analysis analysis = editAnalyses.get(t);
            if (analysis != null) {
                td.pitchApplied = editProcessed.containsKey(t)
                        && t.pcm == editProcessed.get(t);
                td.keyRoot = editKeyRoot;
                td.scale = editScale == MusicTheory.Scale.MINOR
                        ? "minor" : "major";
                td.correction = editCorrection;
                for (PitchEdit.Blob b : analysis.blobs) {
                    Handoff.BlobData bd = new Handoff.BlobData();
                    bd.startSec = b.startTime;
                    bd.endSec = b.endTime;
                    bd.rawMidi = b.rawMidi;
                    bd.targetMidi = b.targetPitch();
                    bd.timingShiftSec = b.timingShiftSec;
                    bd.timingStretch = b.timingStretch;
                    bd.muted = b.muted;
                    td.blobs.add(bd);
                }
            }
            td.pcm = t.pcm;
            project.tracks.add(td);
        }
        return project;
    }

    private void exportHandoff() {
        if (tracks.isEmpty()) {
            toast("先に録音か取り込みをしてください");
            return;
        }
        setStatusText("受け渡し形式で書き出し中…");
        new Thread(() -> {
            try {
                File tmp = new File(getCacheDir(), "utaite-handoff.zip");
                try (OutputStream out = new BufferedOutputStream(
                        new FileOutputStream(tmp))) {
                    Handoff.write(buildHandoffProject(), out);
                }
                String base = titleText.trim().isEmpty()
                        ? "utaite_" + timestamp()
                        : sanitizeFileName(titleText.trim());
                Uri saved = saveFileToDownloads(
                        tmp, base + "_handoff.zip", "application/zip");
                handler.post(() -> {
                    setStatusText("受け渡しファイルを保存しました");
                    toast("受け渡し書き出し完了");
                    shareUri(saved, "application/zip");
                });
            } catch (Exception e) {
                handler.post(() -> {
                    setStatusText("受け渡し書き出しに失敗しました");
                    toast("書き出し失敗: " + e.getMessage());
                });
            }
        }, "handoff-export").start();
    }

    private void importHandoff() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_HANDOFF_IMPORT);
    }

    private void applyHandoffProject(Handoff.Project project) {
        stopPlayback();
        loadingProject = true;
        tracks.clear();
        editAnalyses.clear();
        editOriginals.clear();
        editProcessed.clear();
        cleanupOriginals.clear();
        cleanupProcessed.clear();
        nrOriginals.clear();
        nrProcessed.clear();
        int skipped = 0;
        for (Handoff.TrackData td : project.tracks) {
            if (tracks.size() >= MAX_TRACKS) {
                skipped++;
                continue;
            }
            Mixer.Track track = new Mixer.Track(
                    td.name.isEmpty() ? "トラック" + (tracks.size() + 1)
                            : td.name,
                    td.pcm == null ? new short[0] : td.pcm);
            track.gainDb = td.gainDb;
            track.pan = td.pan;
            track.offsetMs = td.offsetMs;
            track.eqLowDb = td.eqLowDb;
            track.eqMidDb = td.eqMidDb;
            track.eqHighDb = td.eqHighDb;
            track.comp = td.comp;
            track.reverb = td.reverb;
            track.role = td.role;
            track.deess = td.deess;
            track.saturation = td.saturation;
            track.doubler = td.doubler;
            track.delay = td.delay;
            track.mute = td.mute;
            track.solo = td.solo;
            track.automation = td.automation == null
                    ? new Automation.Lanes() : td.automation.copy();
            track.compRegions.addAll(td.compRegions);
            track.pcmDirty = true;
            tracks.add(track);
            if (!td.blobs.isEmpty()) {
                PitchEdit.Analysis analysis = new PitchEdit.Analysis();
                analysis.sampleRate = SAMPLE_RATE;
                analysis.duration = track.pcm.length / (double) SAMPLE_RATE;
                for (Handoff.BlobData bd : td.blobs) {
                    PitchEdit.Blob blob = new PitchEdit.Blob();
                    blob.startTime = bd.startSec;
                    blob.endTime = bd.endSec;
                    blob.rawMidi = bd.rawMidi;
                    blob.targetMidi = (int) Math.round(bd.targetMidi);
                    blob.centsOffset = (bd.targetMidi - blob.targetMidi) * 100;
                    blob.timingShiftSec = bd.timingShiftSec;
                    blob.timingStretch = bd.timingStretch;
                    blob.muted = bd.muted;
                    analysis.blobs.add(blob);
                }
                editAnalyses.put(track, analysis);
                editKeyRoot = td.keyRoot;
                editScale = "minor".equals(td.scale)
                        ? MusicTheory.Scale.MINOR : MusicTheory.Scale.MAJOR;
                if (td.correction > 0) editCorrection = td.correction;
            }
        }
        selectedTrack = tracks.isEmpty() ? -1 : 0;
        titleText = project.title;
        projectBpm = project.bpm;
        master.normalize = project.normalize;
        master.fadeInSec = project.fadeInSec;
        master.fadeOutSec = project.fadeOutSec;
        master.glue = project.glue;
        master.limiter = project.limiter;
        master.loudness = project.targetLufs != null;
        if (project.targetLufs != null) master.targetLufs = project.targetLufs;
        master.eqLowDb = project.masterEqLowDb;
        master.eqMidDb = project.masterEqMidDb;
        master.eqHighDb = project.masterEqHighDb;
        flow.styleId = UtaiteFlow.normalizeStyle(project.videoStyle);
        videoStyle = flow.styleId;
        aspectId = "1:1".equals(project.aspect) ? 101
                : "16:9".equals(project.aspect) ? 102 : 100;
        currentProjectId = null;
        currentProjectCreatedAtMs = 0;
        currentProjectName = project.title.isEmpty()
                ? defaultProjectName() : project.title;
        trimStartPermille = 0;
        trimEndPermille = 1000;
        playPosFrames = 0;
        lastVideoUri = null;
        lastAudioUri = null;
        setContentView(buildUi());
        loadingProject = false;
        dirty = true;
        scheduleRender();
        updateControls();
        updateProjectLabel();
        String source = "hanautai".equals(project.sourceApp)
                ? "HanautAI" : project.sourceApp;
        setStatusText("受け渡しプロジェクト「" + project.title + "」を開きました"
                + (source.isEmpty() ? "" : "（" + source + "から）")
                + (skipped > 0
                        ? "（上限のため" + skipped + "本を読み込めませんでした）"
                        : ""));
        toast("受け渡し読み込み完了（トラック" + tracks.size() + "本）");
    }

    // ------------------------------------------------------------ MCP
    // Remote control for AI agents (Claude Code / Cursor / ...).
    // The server itself is McpServer (pure Java, Streamable HTTP +
    // JSON-RPC); McpService keeps it alive in the foreground. This
    // activity owns the project state, so it is the tool handler.
    // Recording start and destructive operations are not exposed.

    private static final int REQ_NOTIFICATIONS = 5;

    private int settingsPageIndex = 0; // 0 basic / 1 MCP
    private Button settingsSegBasic;
    private Button settingsSegMcp;
    private LinearLayout settingsBasicPage;
    private LinearLayout settingsMcpPage;
    private CheckBox mcpRemoteToggleRef;
    private TextView mcpRemoteStatusLabel;
    private TextView mcpRemoteUrlLabel;
    private CheckBox mcpToggleRef;
    private TextView mcpStatusLabel;
    private TextView mcpDetailLabel;
    private TextView mcpUrlLabel;
    private TextView mcpPairLabel;
    private TextView mcpLastLabel;
    private boolean mcpUiGuard = false;
    private final Runnable mcpRefreshTicker = this::refreshMcpLabels;

    private final McpServer.ToolHandler mcpHandler =
            new McpServer.ToolHandler() {
                @Override public List<McpServer.Tool> tools() {
                    return McpTools.definitions();
                }
                @Override public Object callTool(
                        String name, java.util.Map<String, Object> args)
                        throws Exception {
                    return mcpCallTool(name, args);
                }
            };

    private SharedPreferences mcpPrefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private String mcpToken() {
        String token = mcpPrefs().getString(PREF_MCP_TOKEN, "");
        if (token == null || token.isEmpty()) {
            token = McpServer.newToken();
            mcpPrefs().edit().putString(PREF_MCP_TOKEN, token).apply();
        }
        return token;
    }

    private String mcpRemoteId() {
        String id = mcpPrefs().getString(PREF_MCP_REMOTE_ID, "");
        return McpRelayClient.isValidConnectionId(id) ? id : "";
    }

    private String mcpRemoteToken() {
        String token = mcpPrefs().getString(PREF_MCP_REMOTE_TOKEN, "");
        return McpRelayClient.isValidRemoteToken(token) ? token : "";
    }

    /**
     * Issue the remote connection id + token on first enable (no
     * account, nothing for the user to type). Returns false only
     * if the stored pair could not be made valid.
     */
    private boolean ensureRemoteIdentity() {
        if (!mcpRemoteId().isEmpty() && !mcpRemoteToken().isEmpty()) {
            return true;
        }
        mcpPrefs().edit()
                .putString(PREF_MCP_REMOTE_ID,
                        McpRelayClient.newConnectionId())
                .putString(PREF_MCP_REMOTE_TOKEN,
                        McpRelayClient.newRemoteToken())
                .apply();
        return !mcpRemoteId().isEmpty() && !mcpRemoteToken().isEmpty();
    }

    private boolean mcpRemoteEnabled() {
        return mcpPrefs().getBoolean(PREF_MCP_REMOTE_ENABLED, false);
    }

    private boolean mcpLanEnabled() {
        return mcpPrefs().getBoolean(PREF_MCP_ENABLED, false);
    }

    private void initMcp() {
        McpService.handler = mcpHandler;
        McpService.urlSupplier = this::mcpUrlList;
        McpService.stateListener = () -> handler.post(this::refreshMcpLabels);
        boolean lan = mcpLanEnabled();
        boolean remote = mcpRemoteEnabled();
        if (lan) {
            // Bind in-process first so a foreground-service refusal
            // can never leave the toggle on with nothing listening.
            String error = McpService.startServerInProcess(mcpHandler,
                    mcpToken(), mcpVersionName());
            if (error != null) {
                mcpPrefs().edit().putBoolean(PREF_MCP_ENABLED, false)
                        .apply();
                lan = false;
            }
        }
        if (remote) {
            // Auto-reconnect on launch. The dispatch instance is
            // ensured even when the LAN listener is off.
            if (ensureRemoteIdentity()) {
                McpService.startRelay(mcpHandler, mcpVersionName(),
                        mcpRemoteId(), mcpRemoteToken());
            } else {
                mcpPrefs().edit()
                        .putBoolean(PREF_MCP_REMOTE_ENABLED, false)
                        .apply();
                remote = false;
            }
        }
        if (lan || remote) {
            tryStartMcpForeground();
        }
    }

    private String mcpVersionName() {
        try {
            return getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "2.12.0";
        }
    }

    /**
     * Best-effort foreground service for background keep-alive. The
     * socket is already listening in-process before this is called,
     * so a refusal here (background-start rules, OEM restrictions)
     * only downgrades to "while the app is open", with the reason
     * shown on the settings screen.
     */
    private void tryStartMcpForeground() {
        Intent intent = new Intent(this, McpService.class);
        intent.setAction(McpService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception e) {
            McpService.foregroundActive = false;
            McpService.notice = "常駐不可（"
                    + McpService.describeError(e)
                    + "）。アプリ表示中のみ有効です";
        }
    }

    /** Notification permission is only for the ongoing
     *  notification; both transports run without it. */
    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    "android.permission.POST_NOTIFICATIONS"},
                    REQ_NOTIFICATIONS);
        }
    }

    /**
     * After a toggle change: keep the foreground service while
     * either transport is on (refreshing its notification text),
     * stop it when both are off.
     */
    private void syncMcpForeground() {
        if (mcpLanEnabled() || mcpRemoteEnabled()) {
            tryStartMcpForeground();
        } else {
            McpService.foregroundActive = false;
            stopService(new Intent(this, McpService.class));
        }
    }

    /** LAN listener toggle (secondary route, same network only). */
    private void setMcpEnabled(boolean enabled) {
        if (enabled) {
            // Synchronous bind first: enabling either works right
            // now or reports the exact reason. Never flip the toggle
            // back silently.
            String error = McpService.startServerInProcess(mcpHandler,
                    mcpToken(), mcpVersionName());
            if (error != null) {
                mcpPrefs().edit().putBoolean(PREF_MCP_ENABLED, false)
                        .apply();
                toast("LAN接続を開始できません: " + error);
                refreshMcpLabels();
                return;
            }
            mcpPrefs().edit().putBoolean(PREF_MCP_ENABLED, true).apply();
            toast("LAN接続を開始しました（ポート "
                    + McpService.portsText() + "）");
            requestNotificationPermissionIfNeeded();
            syncMcpForeground();
        } else {
            mcpPrefs().edit().putBoolean(PREF_MCP_ENABLED, false).apply();
            // Stop synchronously in-process. The old path sent an
            // async ACTION_STOP intent whose handler flipped the
            // enabled flag and killed the socket whenever it
            // arrived, which could undo a later re-enable. Only
            // the listener stops: the dispatch instance stays for
            // remote connection.
            McpService.stopListening();
            McpService.lastError = "";
            if (!mcpRemoteEnabled()) {
                McpService.notice = "";
            }
            syncMcpForeground();
            toast("LAN接続を停止しました");
        }
        refreshMcpLabels();
        // The foreground service reports back asynchronously.
        handler.postDelayed(this::refreshMcpLabels, 800);
    }

    /**
     * Remote connection toggle (primary route): first enable
     * issues the connection id + token automatically; the user
     * then only copies the connection prompt and pastes it into
     * ChatGPT / Claude. No account anywhere.
     */
    private void setRemoteEnabled(boolean enabled) {
        if (enabled) {
            if (!ensureRemoteIdentity()) {
                toast("接続URLを発行できませんでした");
                refreshMcpLabels();
                return;
            }
            mcpPrefs().edit()
                    .putBoolean(PREF_MCP_REMOTE_ENABLED, true).apply();
            McpService.startRelay(mcpHandler, mcpVersionName(),
                    mcpRemoteId(), mcpRemoteToken());
            toast("リモート接続を開始しました。"
                    + "接続用プロンプトをコピーして貼るだけです");
            requestNotificationPermissionIfNeeded();
            syncMcpForeground();
        } else {
            mcpPrefs().edit()
                    .putBoolean(PREF_MCP_REMOTE_ENABLED, false).apply();
            McpService.stopRelay();
            syncMcpForeground();
            toast("リモート接続を停止しました");
        }
        refreshMcpLabels();
        handler.postDelayed(this::refreshMcpLabels, 800);
    }

    /**
     * Regenerate both the connection id and the token: the old
     * URL stops working immediately, and a live connection is
     * re-established under the new pair.
     */
    private void regenerateRemoteUrl() {
        mcpPrefs().edit()
                .putString(PREF_MCP_REMOTE_ID,
                        McpRelayClient.newConnectionId())
                .putString(PREF_MCP_REMOTE_TOKEN,
                        McpRelayClient.newRemoteToken())
                .apply();
        if (mcpRemoteEnabled()) {
            McpService.stopRelay();
            McpService.startRelay(mcpHandler, mcpVersionName(),
                    mcpRemoteId(), mcpRemoteToken());
            syncMcpForeground();
        }
        refreshMcpLabels();
        toast("接続URLを再生成しました（旧URLは無効です）");
    }

    /**
     * [LAN IP, Tailscale IP] from the network interfaces; either
     * may be null. Tailscale addresses live in the CGNAT range
     * 100.64.0.0/10, which is how the phone is reached from the
     * Muse VM (ACL: TCP 30000-49999, hence the 38765 listener).
     */
    private String[] mcpAddresses() {
        String lan = null;
        String lanFallback = null;
        String tailscale = null;
        try {
            java.util.Enumeration<java.net.NetworkInterface> interfaces =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                java.net.NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs =
                        ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof java.net.Inet4Address)) continue;
                    byte[] raw = addr.getAddress();
                    int first = raw[0] & 0xff;
                    int second = raw[1] & 0xff;
                    String host = addr.getHostAddress();
                    if (first == 100 && second >= 64 && second <= 127) {
                        if (tailscale == null) tailscale = host;
                    } else if (addr.isSiteLocalAddress()) {
                        if (ni.getName().startsWith("wlan")) lan = host;
                        else if (lanFallback == null) lanFallback = host;
                    }
                }
            }
        } catch (Exception ignored) {}
        return new String[]{lan != null ? lan : lanFallback, tailscale};
    }

    /** Actual bound ports, or the defaults while stopped. */
    private int[] mcpPorts() {
        McpServer server = McpService.server;
        if (server != null && server.isRunning()) {
            java.util.List<Integer> bound = server.ports();
            int lan = bound.get(0);
            int ts = bound.size() > 1 ? bound.get(1) : lan;
            return new int[]{lan, ts};
        }
        return new int[]{McpServer.LAN_PORT, McpServer.TAILSCALE_PORT};
    }

    /** LAN URL or null when Wi-Fi is not connected. */
    private String mcpLanUrl() {
        String ip = mcpAddresses()[0];
        return ip == null ? null
                : "http://" + ip + ":" + mcpPorts()[0] + "/mcp";
    }

    /** Tailscale URL or null when Tailscale is not up. */
    private String mcpTailscaleUrl() {
        String ip = mcpAddresses()[1];
        return ip == null ? null
                : "http://" + ip + ":" + mcpPorts()[1] + "/mcp";
    }

    /** URLs handed to a paired agent via POST /pair. */
    private java.util.List<String> mcpUrlList() {
        java.util.List<String> urls = new ArrayList<>();
        String lan = mcpLanUrl();
        String ts = mcpTailscaleUrl();
        if (lan != null) urls.add(lan);
        if (ts != null) urls.add(ts);
        if (urls.isEmpty()) {
            urls.add("http://127.0.0.1:" + mcpPorts()[0] + "/mcp");
        }
        return urls;
    }

    private void refreshMcpLabels() {
        if (mcpRemoteStatusLabel == null) return;
        boolean lanEnabled = mcpLanEnabled();
        boolean remoteEnabled = mcpRemoteEnabled();
        McpServer server = McpService.server;
        boolean running = server != null && server.isRunning();
        McpRelayClient relay = McpService.relayClient;
        mcpUiGuard = true;
        if (mcpRemoteToggleRef != null) {
            mcpRemoteToggleRef.setChecked(remoteEnabled);
        }
        if (mcpToggleRef != null) mcpToggleRef.setChecked(lanEnabled);
        mcpUiGuard = false;

        // Remote status: the headline. Failure wording must read
        // clearly to a first-time user, with the reason under it.
        String remoteStatus;
        String remoteReason = "";
        if (!remoteEnabled) {
            remoteStatus = "状態: 停止中";
        } else if (relay == null) {
            remoteStatus = "状態: 接続準備中…";
        } else {
            remoteReason = relay.reason();
            switch (relay.state()) {
                case CONNECTED:
                    remoteStatus = "状態: リレー接続中"
                            + (McpService.foregroundActive
                                    ? "" : "・アプリ表示中のみ");
                    break;
                case CONNECTING:
                    remoteStatus = "状態: リレーへ接続中…";
                    break;
                case RECONNECTING:
                    remoteStatus = "状態: リレーに接続できません"
                            + "（再試行中）";
                    break;
                default:
                    remoteStatus = "状態: 切断（再接続を停止しました）";
                    break;
            }
        }
        mcpRemoteStatusLabel.setText(remoteStatus);
        if (mcpRemoteUrlLabel != null) {
            String id = mcpRemoteId();
            String token = mcpRemoteToken();
            mcpRemoteUrlLabel.setText(
                    !id.isEmpty() && !token.isEmpty()
                            ? McpRelayClient.clientUrl(id, token)
                            : "リモート接続をONにすると接続URLが"
                                    + "自動で発行されます");
        }
        if (mcpDetailLabel != null) {
            StringBuilder detail = new StringBuilder();
            if (remoteEnabled && !remoteReason.isEmpty()) {
                detail.append(remoteReason);
            }
            String lanDetail = !McpService.lastError.isEmpty()
                    ? McpService.lastError : McpService.notice;
            if (!lanDetail.isEmpty()
                    && detail.indexOf(lanDetail) < 0) {
                if (detail.length() > 0) detail.append(" / ");
                detail.append(lanDetail);
            }
            mcpDetailLabel.setText(detail.toString());
            mcpDetailLabel.setVisibility(detail.length() == 0
                    ? View.GONE : View.VISIBLE);
        }

        // LAN status (secondary, compressed at the bottom).
        if (mcpStatusLabel != null) {
            mcpStatusLabel.setText(running
                    ? "LAN状態: 待ち受け中（ポート "
                            + McpService.portsText() + "）"
                    : !McpService.lastError.isEmpty()
                            ? "LAN状態: 起動失敗"
                    : lanEnabled ? "LAN状態: 起動中…"
                    : "LAN状態: 停止中");
        }
        if (mcpPairLabel != null) {
            if (running) {
                String code = server.ensurePairingCode();
                long remainSec = server.pairingRemainingMs() / 1000;
                mcpPairLabel.setText("コード " + code.substring(0, 3)
                        + " " + code.substring(3) + "（残り約"
                        + Math.max(1, (remainSec + 59) / 60) + "分）");
            } else {
                mcpPairLabel.setText("コード ------");
            }
        }
        if (mcpUrlLabel != null) {
            String lan = mcpLanUrl();
            String ts = mcpTailscaleUrl();
            StringBuilder urlText = new StringBuilder();
            urlText.append("LAN  ").append(lan == null
                    ? "（Wi-Fi未接続）" : lan);
            if (ts != null) {
                urlText.append("\nTailscale  ").append(ts);
            }
            mcpUrlLabel.setText(urlText.toString());
        }
        if (mcpLastLabel != null) {
            long lanLast = running ? server.lastAccessMs() : 0;
            long remoteLast = relay != null
                    ? relay.lastRequestMs() : 0;
            long last = Math.max(lanLast, remoteLast);
            if (last > 0) {
                String when = new SimpleDateFormat("HH:mm:ss",
                        Locale.US).format(new Date(last));
                String client = remoteLast >= lanLast && relay != null
                        ? relay.lastClient()
                        : (server != null ? server.lastClient() : "");
                mcpLastLabel.setText("最終リクエスト " + when
                        + "（リモート "
                        + (relay != null ? relay.requestCount() : 0)
                        + "回 / LAN "
                        + (server != null ? server.requestCount() : 0)
                        + "回）"
                        + (client.isEmpty() ? "" : " / " + client));
            } else {
                mcpLastLabel.setText("最終リクエスト: まだありません");
            }
        }
        // Keep the pairing code / relay state display live while
        // the MCP page is on screen.
        handler.removeCallbacks(mcpRefreshTicker);
        if ((running || remoteEnabled) && settingsPageIndex == 1) {
            handler.postDelayed(mcpRefreshTicker, 10_000);
        }
    }

    private void copyToClipboard(String label, String text) {
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText(label, text));
            toast(label + "をコピーしました");
        }
    }

    private void showSettingsPage(int index) {
        settingsPageIndex = index;
        if (settingsBasicPage != null) {
            settingsBasicPage.setVisibility(
                    index == 0 ? View.VISIBLE : View.GONE);
        }
        if (settingsMcpPage != null) {
            settingsMcpPage.setVisibility(
                    index == 1 ? View.VISIBLE : View.GONE);
        }
        styleSettingsSegment(settingsSegBasic, index == 0);
        styleSettingsSegment(settingsSegMcp, index == 1);
        if (index == 1) refreshMcpLabels();
    }

    private void styleSettingsSegment(Button button, boolean selected) {
        if (button == null) return;
        Themes.Theme t = theme();
        button.setBackground(selected ? primaryBg() : secondaryBg());
        button.setTextColor(buttonTextColors(
                selected ? t.onInk : t.keyText));
    }

    /**
     * MCP settings page. First-time flow, no explanation needed:
     * turn on remote connection, copy the connection prompt, paste
     * it into ChatGPT / Claude. No account anywhere; the
     * connection id + token are issued automatically on first
     * enable. LAN / pairing code stay below as the secondary,
     * same-network route.
     *
     * Height budget (measured on apksim: page area 551dp from the
     * section label to the transport row, detail label visible):
     * section 34 + guide/help 40 + remote toggle 44 + status 20 +
     * detail 30 + URL silk 15 + URL 44 + copy key 48 + regen/info
     * row 48 + LAN silk 19 + LAN row 42 + LAN status/URL 46 + LAN
     * token row 40 + last request 30 + caution 22 = 522dp.
     * Nothing clips at the panel bottom.
     */
    private void buildMcpSection(LinearLayout page) {
        Themes.Theme t = theme();
        page.addView(sectionLabel("MCP接続（AIエージェント連携）"));

        LinearLayout guideRow = new LinearLayout(this);
        guideRow.setOrientation(LinearLayout.HORIZONTAL);
        guideRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView guide = new TextView(this);
        guide.setText("登録不要。有効化してプロンプトを貼るだけ");
        guide.setTextSize(12);
        guide.setTextColor(t.muted);
        guide.setLineSpacing(0, 1.25f);
        guideRow.addView(guide, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button help = secondaryButton("ヘルプ");
        help.setTextSize(13);
        help.setSingleLine(true);
        help.setContentDescription("MCP接続のヘルプを開く");
        help.setOnClickListener(v -> showMcpHelp());
        LinearLayout.LayoutParams helpLp =
                new LinearLayout.LayoutParams(dp(84), dp(40));
        helpLp.leftMargin = dp(8);
        guideRow.addView(help, helpLp);
        page.addView(guideRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        mcpRemoteToggleRef = new CheckBox(this);
        mcpRemoteToggleRef.setText("リモート接続を有効にする");
        styleToggle(mcpRemoteToggleRef);
        mcpRemoteToggleRef.setTextSize(15);
        mcpRemoteToggleRef.setTypeface(Typeface.DEFAULT_BOLD);
        mcpRemoteToggleRef.setChecked(mcpRemoteEnabled());
        mcpRemoteToggleRef.setOnCheckedChangeListener((b, checked) -> {
            if (!mcpUiGuard) setRemoteEnabled(checked);
        });
        page.addView(mcpRemoteToggleRef, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        mcpRemoteStatusLabel = new TextView(this);
        mcpRemoteStatusLabel.setTextSize(14);
        mcpRemoteStatusLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mcpRemoteStatusLabel.setTextColor(t.text);
        mcpRemoteStatusLabel.setSingleLine(true);
        page.addView(mcpRemoteStatusLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(20)));

        // Failure reasons and fallback notices land here verbatim;
        // enabling must never fail silently.
        mcpDetailLabel = new TextView(this);
        mcpDetailLabel.setTextSize(11);
        mcpDetailLabel.setTextColor(t.muted);
        mcpDetailLabel.setLineSpacing(0, 1.15f);
        mcpDetailLabel.setMaxLines(2);
        mcpDetailLabel.setEllipsize(
                android.text.TextUtils.TruncateAt.END);
        mcpDetailLabel.setVisibility(View.GONE);
        page.addView(mcpDetailLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        page.addView(silkLabel("リモートURL（トークン入り・共有禁止）"));
        mcpRemoteUrlLabel = new TextView(this);
        mcpRemoteUrlLabel.setTextSize(11.5f);
        mcpRemoteUrlLabel.setTypeface(Typeface.MONOSPACE);
        mcpRemoteUrlLabel.setTextColor(t.text);
        mcpRemoteUrlLabel.setTextIsSelectable(true);
        mcpRemoteUrlLabel.setLineSpacing(0, 1.05f);
        page.addView(mcpRemoteUrlLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        Button copyPrompt = primaryButton("接続用プロンプトをコピー");
        copyPrompt.setTextSize(15);
        copyPrompt.setSingleLine(true);
        copyPrompt.setOnClickListener(v -> copyMcpPrompt());
        page.addView(copyPrompt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        LinearLayout remoteRow = new LinearLayout(this);
        remoteRow.setOrientation(LinearLayout.HORIZONTAL);
        remoteRow.setPadding(0, dp(4), 0, 0);
        Button regenUrl = secondaryButton("接続URL再生成");
        regenUrl.setTextSize(13);
        regenUrl.setSingleLine(true);
        regenUrl.setContentDescription(
                "接続URLを再生成する。旧URLは無効になります");
        regenUrl.setOnClickListener(v -> regenerateRemoteUrl());
        remoteRow.addView(regenUrl, new LinearLayout.LayoutParams(
                0, dp(44), 1f));
        Button copyInfo = secondaryButton("接続情報をコピー");
        copyInfo.setTextSize(13);
        copyInfo.setSingleLine(true);
        copyInfo.setOnClickListener(v -> {
            if (!ensureRemoteForCopy()) return;
            copyToClipboard("接続情報", McpTools.configJson(
                    McpRelayClient.clientHeaderUrl(mcpRemoteId()),
                    mcpRemoteToken()));
        });
        LinearLayout.LayoutParams copyInfoLp =
                new LinearLayout.LayoutParams(0, dp(44), 1f);
        copyInfoLp.leftMargin = dp(8);
        remoteRow.addView(copyInfo, copyInfoLp);
        page.addView(remoteRow);

        TextView lanSilk = silkLabel(
                "LAN・TAILSCALE（同じネットワーク内・副）");
        lanSilk.setPadding(0, dp(4), 0, 0);
        page.addView(lanSilk);
        LinearLayout lanRow = new LinearLayout(this);
        lanRow.setOrientation(LinearLayout.HORIZONTAL);
        lanRow.setGravity(Gravity.CENTER_VERTICAL);
        mcpToggleRef = new CheckBox(this);
        mcpToggleRef.setText("LAN接続");
        styleToggle(mcpToggleRef);
        mcpToggleRef.setChecked(mcpLanEnabled());
        mcpToggleRef.setOnCheckedChangeListener((b, checked) -> {
            if (!mcpUiGuard) setMcpEnabled(checked);
        });
        lanRow.addView(mcpToggleRef, new LinearLayout.LayoutParams(
                0, dp(42), 0.9f));
        mcpPairLabel = new TextView(this);
        mcpPairLabel.setTextSize(13);
        mcpPairLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        mcpPairLabel.setTextColor(t.text);
        mcpPairLabel.setSingleLine(true);
        mcpPairLabel.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        lanRow.addView(mcpPairLabel, new LinearLayout.LayoutParams(
                0, dp(42), 1.1f));
        page.addView(lanRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        mcpStatusLabel = new TextView(this);
        mcpStatusLabel.setTextSize(11.5f);
        mcpStatusLabel.setTextColor(t.muted);
        mcpStatusLabel.setSingleLine(true);
        page.addView(mcpStatusLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(16)));
        mcpUrlLabel = new TextView(this);
        mcpUrlLabel.setTextSize(11.5f);
        mcpUrlLabel.setTypeface(Typeface.MONOSPACE);
        mcpUrlLabel.setTextColor(t.muted);
        mcpUrlLabel.setTextIsSelectable(true);
        mcpUrlLabel.setLineSpacing(0, 1.05f);
        page.addView(mcpUrlLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30)));

        LinearLayout lanTokenRow = new LinearLayout(this);
        lanTokenRow.setOrientation(LinearLayout.HORIZONTAL);
        Button regenLanToken = secondaryButton("LANトークン再生成");
        regenLanToken.setTextSize(13);
        regenLanToken.setSingleLine(true);
        regenLanToken.setOnClickListener(v -> {
            String token = McpServer.newToken();
            mcpPrefs().edit().putString(PREF_MCP_TOKEN, token).apply();
            McpServer server = McpService.server;
            if (server != null) server.setToken(token);
            refreshMcpLabels();
            toast("LANトークンを再生成しました（旧トークンは無効）");
        });
        lanTokenRow.addView(regenLanToken, new LinearLayout.LayoutParams(
                0, dp(40), 1f));
        lanTokenRow.addView(new View(this), new LinearLayout.LayoutParams(
                0, dp(40), 1f));
        page.addView(lanTokenRow);

        mcpLastLabel = new TextView(this);
        mcpLastLabel.setTextSize(12);
        mcpLastLabel.setTextColor(t.muted);
        mcpLastLabel.setMaxLines(2);
        mcpLastLabel.setPadding(0, dp(4), 0, 0);
        page.addView(mcpLastLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30)));

        TextView caution = new TextView(this);
        caution.setText("URL共有禁止。録音・削除はMCP不可。"
                + "終わったら無効に");
        caution.setTextSize(12);
        caution.setTextColor(t.muted);
        caution.setLineSpacing(0, 1.25f);
        page.addView(caution, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));
        refreshMcpLabels();
    }

    /**
     * Minimal in-app help (dialog, so the one-screen settings
     * page keeps its height budget). ChatGPT steps are the
     * general procedure as of late 2026 and may change on their
     * side; keep the wording short. Privacy summary matches
     * relay/PRIVACY.md.
     */
    private void showMcpHelp() {
        Themes.Theme t = theme();
        TextView body = new TextView(this);
        body.setTextSize(14);
        body.setTextColor(t.text);
        body.setLineSpacing(0, 1.35f);
        body.setPadding(dp(20), dp(12), dp(20), dp(12));
        body.setTextIsSelectable(true);
        body.setText(
                "登録は不要です。リモート接続を有効化して、"
                + "接続用プロンプトをコピーして貼るだけです。\n\n"
                + "■ ChatGPT\n"
                + "開発者モードを有効化→設定→コネクタ→"
                + "カスタムコネクタ追加→接続URL（トークン入り）を"
                + "貼り付け（2026年末時点の一般的手順。"
                + "ChatGPT側の変更で変わることがあります）\n\n"
                + "■ Claude Code / Cursor\n"
                + "接続用プロンプトをそのまま貼るか、"
                + "「接続情報をコピー」の設定JSONを貼ってください。\n\n"
                + "■ プライバシー\n"
                + "リレーを通るのはJSON-RPCの内容と、受け渡し時の"
                + "音声データです。内容は保存・ログされません。"
                + "保持されるのは接続IDとトークンハッシュのみです。"
                + "トークン入りURLを共有しないでください。"
                + "接続URLを再生成すると旧URLは即無効になります。"
                + "詳細はREADME（relay/PRIVACY.md）参照。\n\n"
                + "■ 注意\n"
                + "リレー経由は1リクエスト16MiBまでです"
                + "（音声データ約12MB分）。大きい受け渡しは"
                + "LAN接続を使うか、分割してください。"
                + "録音開始と削除はMCPからできません。"
                + "接続中は常駐通知が出て、通知の停止ボタンで"
                + "リモートもLANも両方止まります。");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        new AlertDialog.Builder(this)
                .setTitle("MCP接続ヘルプ")
                .setView(scroll)
                .setPositiveButton("閉じる", null)
                .show();
    }

    /** Copy keys work even when off: enable remote first. */
    private boolean ensureRemoteForCopy() {
        if (!mcpRemoteEnabled()) {
            setRemoteEnabled(true);
        }
        return mcpRemoteEnabled() && !mcpRemoteId().isEmpty()
                && !mcpRemoteToken().isEmpty();
    }

    private void copyMcpPrompt() {
        if (!ensureRemoteForCopy()) return;
        McpServer server = McpService.server;
        boolean lanRunning = server != null && server.isRunning();
        copyToClipboard("接続用プロンプト",
                McpTools.connectionPrompt(
                        McpRelayClient.clientUrl(
                                mcpRemoteId(), mcpRemoteToken()),
                        McpRelayClient.clientHeaderUrl(mcpRemoteId()),
                        mcpRemoteToken(),
                        lanRunning ? mcpLanUrl() : null,
                        lanRunning ? mcpTailscaleUrl() : null,
                        mcpToken()));
    }

    // ---- tool dispatch (runs on a server worker thread) ----

    private interface UiTask<T> { T run() throws Exception; }

    /** Run a short state access on the UI thread and wait for it. */
    private <T> T onUi(UiTask<T> task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return task.run();
        java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        Object[] box = new Object[2];
        handler.post(() -> {
            try {
                box[0] = task.run();
            } catch (Exception e) {
                box[1] = e;
            }
            latch.countDown();
        });
        if (!latch.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
            throw new Exception("アプリ側の応答がありません");
        }
        if (box[1] != null) throw (Exception) box[1];
        @SuppressWarnings("unchecked") T value = (T) box[0];
        return value;
    }

    private List<Mixer.Track> mcpTrackSnapshot() throws Exception {
        return onUi(() -> new ArrayList<>(tracks));
    }

    private Mixer.Track mcpTrackAt(java.util.Map<String, Object> args)
            throws Exception {
        int index = (int) McpJson.num(args, "trackIndex", -1);
        List<Mixer.Track> snapshot = mcpTrackSnapshot();
        if (index < 0 || index >= snapshot.size()) {
            throw new Exception("trackIndexが範囲外です（トラック"
                    + snapshot.size() + "本）");
        }
        return snapshot.get(index);
    }

    private void mcpRefreshUi(String status) {
        handler.post(() -> {
            rebuildTrackUi();
            scheduleRender();
            updateControls();
            if (status != null) setStatusText(status);
        });
    }

    private Object mcpCallTool(String name,
                               java.util.Map<String, Object> args)
            throws Exception {
        switch (name) {
            case "get_status": return mcpStatus();
            case "list_projects": return mcpListProjects();
            case "list_tracks": return mcpListTracks();
            case "get_track_analysis":
                return McpTools.analyzeTrack(mcpTrackAt(args), SAMPLE_RATE);
            case "auto_mix": return mcpAutoMix();
            case "pitch_correct": return mcpPitchCorrect(args);
            case "create_harmony_voices": return mcpHarmony(args);
            case "set_track_mixer": return mcpSetTrackMixer(args);
            case "export_audio": return mcpExportAudio(args);
            case "export_stems": return mcpExportStems(args);
            case "export_midi_notes": return mcpExportMidi(args);
            case "export_handoff": return mcpExportHandoff(args);
            case "import_handoff": return mcpImportHandoff(args);
            case "render_video": return mcpRenderVideo(args);
            default: throw new Exception("unknown tool: " + name);
        }
    }

    private java.util.Map<String, Object> mcpStatus() throws Exception {
        return onUi(() -> {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("app", "utAIte WR-25");
            try {
                m.put("version", getPackageManager()
                        .getPackageInfo(getPackageName(), 0).versionName);
            } catch (Exception ignored) {}
            m.put("projectName", currentProjectName);
            m.put("title", titleText);
            m.put("trackCount", tracks.size());
            m.put("maxTracks", MAX_TRACKS);
            m.put("selectedTrack", selectedTrack);
            m.put("playing", playing);
            m.put("recording", recording);
            m.put("exporting", exporting);
            m.put("durationSec", McpJson.round2(
                    timelineFrames() / (double) SAMPLE_RATE));
            m.put("trimStartPermille", trimStartPermille);
            m.put("trimEndPermille", trimEndPermille);
            m.put("bpm", projectBpm);
            m.put("videoStyle", flow.styleId);
            java.util.Map<String, Object> masterMap =
                    new java.util.LinkedHashMap<>();
            masterMap.put("normalize", master.normalize);
            masterMap.put("loudness", master.loudness);
            masterMap.put("targetLufs", master.targetLufs);
            masterMap.put("limiter", master.limiter);
            masterMap.put("glue", McpJson.round2(master.glue));
            m.put("master", masterMap);
            return m;
        });
    }

    private java.util.Map<String, Object> mcpListProjects() {
        List<Object> list = new ArrayList<>();
        for (ProjectStore.ProjectInfo info
                : ProjectStore.listProjects(projectsRoot(), false)) {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", info.data.id);
            m.put("name", info.data.name);
            m.put("title", info.data.title);
            m.put("trackCount", info.data.tracks.size());
            m.put("durationSec", McpJson.round2(
                    info.data.durationFrames(SAMPLE_RATE)
                            / (double) SAMPLE_RATE));
            m.put("sizeBytes", info.sizeBytes);
            m.put("updatedAtMs", info.data.updatedAtMs);
            list.add(m);
        }
        java.util.Map<String, Object> result =
                new java.util.LinkedHashMap<>();
        result.put("projects", list);
        result.put("currentProjectId", currentProjectId);
        return result;
    }

    private java.util.Map<String, Object> mcpListTracks() throws Exception {
        List<Mixer.Track> snapshot = mcpTrackSnapshot();
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < snapshot.size(); i++) {
            list.add(McpTools.trackSummary(i, snapshot.get(i), SAMPLE_RATE));
        }
        java.util.Map<String, Object> result =
                new java.util.LinkedHashMap<>();
        result.put("tracks", list);
        result.put("selectedTrack", selectedTrack);
        return result;
    }

    private java.util.Map<String, Object> mcpAutoMix() throws Exception {
        AutoMix.Result result = onUi(() -> {
            if (tracks.isEmpty()) {
                throw new Exception("トラックがありません");
            }
            AutoMix.Result r = AutoMix.apply(tracks, master);
            if (r == null) {
                throw new Exception("音のあるトラックがありません");
            }
            rebuildMasterPanel();
            rebuildTrackUi();
            scheduleRender();
            setStatusText(r.summary);
            return r;
        });
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("summary", result.summary);
        m.put("mixedTracks", result.mixedTracks);
        return m;
    }

    private java.util.Map<String, Object> mcpPitchCorrect(
            java.util.Map<String, Object> args) throws Exception {
        Mixer.Track track = mcpTrackAt(args);
        if (!TrackRole.isVocalLike(track.role)) {
            throw new Exception("「" + track.name + "」は"
                    + TrackRole.label(track.role)
                    + "レーンなのでピッチ補正しません");
        }
        double strength = McpJson.clamp(
                McpJson.num(args, "strength", 0.75), 0, 1);
        double flex = McpJson.clamp(
                McpJson.num(args, "flexTune", 0.5), 0, 1);
        short[] source = onUi(() -> editOriginals.getOrDefault(
                track, track.pcm));
        PitchEdit.Analysis analysis = PitchEdit.analyze(
                source, SAMPLE_RATE, editKeyRoot, editScale);
        MusicTheory.KeyResult key = MusicTheory.detectKey(analysis.blobs);
        if (key.confidence > 0.3) {
            PitchEdit.resnap(analysis, key.keyRoot, key.scale);
        }
        short[] processed = PitchEdit.synthesize(
                source, analysis, analysis.blobs, strength, 25, flex);
        onUi(() -> {
            editOriginals.put(track, source);
            editProcessed.put(track, processed);
            editAnalyses.put(track, analysis);
            track.pcm = processed;
            track.pcmDirty = true;
            return null;
        });
        mcpRefreshUi("MCP: ピッチ補正を適用しました");
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("track", track.name);
        m.put("strength", strength);
        m.put("noteCount", analysis.blobs.size());
        m.put("meanDeviationCents",
                McpJson.round2(analysis.meanDeviationCents()));
        m.put("detectedKey", key.label());
        return m;
    }

    private java.util.Map<String, Object> mcpHarmony(
            java.util.Map<String, Object> args) throws Exception {
        Mixer.Track track = mcpTrackAt(args);
        if (!TrackRole.isVocalLike(track.role)) {
            throw new Exception("伴奏レーンからはハモリを作りません");
        }
        String preset = McpJson.str(args, "preset", "sandwich");
        List<Harmony.Voice> voices = McpTools.harmonyVoices(preset);
        if (voices.isEmpty()) {
            throw new Exception("presetが不正です: " + preset);
        }
        Harmony.Chord chord = null;
        String chordName = McpJson.str(args, "chord", "");
        if (!chordName.isEmpty()) {
            chord = Harmony.parseChord(chordName);
            if (chord == null) {
                throw new Exception("コードを読み取れませんでした: "
                        + chordName);
            }
        }
        int trackCount = mcpTrackSnapshot().size();
        if (trackCount >= MAX_TRACKS) {
            throw new Exception("トラックは最大" + MAX_TRACKS + "本です");
        }
        short[] source = onUi(() -> editOriginals.getOrDefault(
                track, track.pcm));
        PitchEdit.Analysis analysis = PitchEdit.analyze(
                source, SAMPLE_RATE, editKeyRoot, editScale);
        MusicTheory.KeyResult key = MusicTheory.detectKey(analysis.blobs);
        int keyRoot = key.confidence > 0.3 ? key.keyRoot : editKeyRoot;
        MusicTheory.Scale scale = key.confidence > 0.3
                ? key.scale : editScale;
        List<short[]> rendered = new ArrayList<>();
        for (Harmony.Voice voice : voices) {
            List<PitchEdit.Blob> blobs = Harmony.voiceBlobs(
                    analysis, voice, keyRoot, scale, chord);
            rendered.add(PitchEdit.synthesize(
                    source, analysis, blobs, 1.0, 25));
        }
        List<Object> added = onUi(() -> {
            List<Object> names = new ArrayList<>();
            int free = MAX_TRACKS - tracks.size();
            if (free <= 0) return names;
            if (voices.size() <= free) {
                for (int i = 0; i < voices.size(); i++) {
                    Harmony.Voice voice = voices.get(i);
                    Mixer.Track harmony = new Mixer.Track(
                            track.name + " ハモリ" + voice.label,
                            rendered.get(i));
                    harmony.role = TrackRole.HARMONY;
                    harmony.gainDb = voice.volumeDb + 4;
                    harmony.pan = voice.pan;
                    harmony.reverb = 0.3;
                    harmony.offsetMs = track.offsetMs + voice.delayMs;
                    tracks.add(harmony);
                    names.add(harmony.name);
                }
            } else {
                int len = 0;
                for (short[] pcm : rendered) {
                    len = Math.max(len, pcm.length);
                }
                float[] sum = new float[len];
                for (int i = 0; i < voices.size(); i++) {
                    double g = Mixer.dbToGain(voices.get(i).volumeDb + 4);
                    short[] pcm = rendered.get(i);
                    int delay = voices.get(i).delayMs * SAMPLE_RATE / 1000;
                    for (int n = 0; n < pcm.length && n + delay < len; n++) {
                        sum[n + delay] += pcm[n] / 32768f * (float) g;
                    }
                }
                short[] harmonyPcm = new short[len];
                for (int n = 0; n < len; n++) {
                    double v = Math.max(-1, Math.min(1, sum[n]));
                    harmonyPcm[n] = (short) Math.round(v * 32767);
                }
                Mixer.Track harmony = new Mixer.Track(
                        track.name + " ハモリ" + preset, harmonyPcm);
                harmony.role = TrackRole.HARMONY;
                harmony.reverb = 0.3;
                harmony.offsetMs = track.offsetMs;
                tracks.add(harmony);
                names.add(harmony.name);
            }
            lastVideoUri = null;
            lastAudioUri = null;
            return names;
        });
        mcpRefreshUi("MCP: ハモリを追加しました");
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("addedTracks", added);
        m.put("preset", preset);
        return m;
    }

    private java.util.Map<String, Object> mcpSetTrackMixer(
            java.util.Map<String, Object> args) throws Exception {
        Mixer.Track track = mcpTrackAt(args);
        List<String> changed = McpTools.applyTrackParams(track, args);
        if (changed.isEmpty()) {
            throw new Exception("変更する項目がありません");
        }
        int index = (int) McpJson.num(args, "trackIndex", -1);
        mcpRefreshUi(null);
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("changed", new ArrayList<Object>(changed));
        m.put("track", McpTools.trackSummary(index, track, SAMPLE_RATE));
        return m;
    }

    private Formats.AudioFormatInfo mcpAudioFormat(String id)
            throws Exception {
        for (Formats.AudioFormatInfo f : Formats.audioFormats()) {
            if (f.id.equals(id)) {
                if (!f.available) throw new Exception(f.reason);
                return f;
            }
        }
        throw new Exception("形式が不正です: " + id);
    }

    private void mcpBeginExport(String status) throws Exception {
        if (exporting) throw new Exception("書き出し中です");
        if (mcpTrackSnapshot().isEmpty()) {
            throw new Exception("トラックがありません");
        }
        exporting = true;
        exportCancelled.set(false);
        handler.post(() -> {
            setStatusText(status);
            updateControls();
        });
    }

    private void mcpEndExport(String status) {
        exporting = false;
        handler.post(() -> {
            if (status != null) setStatusText(status);
            updateControls();
        });
    }

    /** Mix render with a master snapshot (server thread). */
    private float[] mcpRenderMix(boolean loudness) throws Exception {
        List<Mixer.Track> snapshot = mcpTrackSnapshot();
        Mixer.Master masterSnapshot = new Mixer.Master();
        masterSnapshot.normalize = false;
        masterSnapshot.fadeInSec = master.fadeInSec;
        masterSnapshot.fadeOutSec = master.fadeOutSec;
        masterSnapshot.glue = master.glue;
        masterSnapshot.limiter = master.limiter;
        masterSnapshot.loudness = loudness;
        masterSnapshot.targetLufs = master.targetLufs;
        masterSnapshot.eqLowDb = master.eqLowDb;
        masterSnapshot.eqMidDb = master.eqMidDb;
        masterSnapshot.eqHighDb = master.eqHighDb;
        return Mixer.render(snapshot, SAMPLE_RATE, masterSnapshot);
    }

    private String mcpExportBaseName() {
        String base = titleText.trim();
        return base.isEmpty() ? "utaite_" + timestamp()
                : sanitizeFileName(base);
    }

    private java.util.Map<String, Object> mcpExportAudio(
            java.util.Map<String, Object> args) throws Exception {
        Formats.AudioFormatInfo format = mcpAudioFormat(
                McpJson.str(args, "format", audioFormatId));
        boolean normalize = McpJson.bool(args, "normalize", false);
        double targetLufs = McpJson.clamp(
                McpJson.num(args, "targetLufs", master.targetLufs),
                -30, -5);
        mcpBeginExport("MCP: 音声を書き出し中…");
        try {
            float[] mix = mcpRenderMix(master.loudness && !normalize);
            double gainDb = 0;
            if (normalize) {
                gainDb = Mixer.normalizeExport(
                        mix, SAMPLE_RATE, targetLufs, -1.0);
            }
            double lufs = Mixer.measureLufs(mix, SAMPLE_RATE);
            double truePeak = Mixer.measureTruePeakDb(mix);
            int[] trim = onUi(this::currentTrimFrames);
            int frames = Math.max(0,
                    Math.min(mix.length / 2, trim[1]) - trim[0]);
            short[] pcm = new short[frames * 2];
            for (int i = 0; i < frames; i++) {
                int src = (trim[0] + i) * 2;
                pcm[i * 2] = (short) Math.round(
                        Math.max(-1, Math.min(1, mix[src])) * 32767);
                pcm[i * 2 + 1] = (short) Math.round(
                        Math.max(-1, Math.min(1, mix[src + 1])) * 32767);
            }
            File tmp = new File(getCacheDir(),
                    "utaite-mcp-export." + format.ext);
            AudioExporter.encode(pcm, SAMPLE_RATE, format.id, tmp,
                    null, exportCancelled);
            String fileName = mcpExportBaseName() + "." + format.ext;
            Uri saved = saveToMediaStore(tmp, fileName, format.mime,
                    Environment.DIRECTORY_MUSIC + "/utAIte", false);
            lastAudioUri = saved;
            lastAudioMime = format.mime;
            mcpEndExport("MCP: 音声を保存しました");
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("savedTo", "Music/utAIte/" + fileName);
            m.put("uri", String.valueOf(saved));
            m.put("format", format.id);
            m.put("durationSec", McpJson.round2(
                    frames / (double) SAMPLE_RATE));
            m.put("lufs", McpJson.round2(lufs));
            m.put("truePeakDb", McpJson.round2(truePeak));
            if (normalize) m.put("normalizeGainDb", McpJson.round2(gainDb));
            return m;
        } catch (Exception e) {
            mcpEndExport("MCP: 音声書き出しに失敗しました");
            throw e;
        }
    }

    private java.util.Map<String, Object> mcpExportStems(
            java.util.Map<String, Object> args) throws Exception {
        Formats.AudioFormatInfo format = mcpAudioFormat(
                McpJson.str(args, "format", audioFormatId));
        mcpBeginExport("MCP: ステム書き出し中…");
        try {
            List<Mixer.Track> snapshot = mcpTrackSnapshot();
            File zipFile = new File(getCacheDir(), "utaite-mcp-stems.zip");
            List<Object> entries = new ArrayList<>();
            try (java.util.zip.ZipOutputStream zip =
                         new java.util.zip.ZipOutputStream(
                                 new BufferedOutputStream(
                                         new FileOutputStream(zipFile)))) {
                for (int i = 0; i < snapshot.size(); i++) {
                    Mixer.Track track = snapshot.get(i);
                    List<Mixer.Track> solo = new ArrayList<>();
                    solo.add(copyTrackForStem(track));
                    Mixer.Master stemMaster = new Mixer.Master();
                    stemMaster.normalize = false;
                    stemMaster.loudness = master.loudness;
                    stemMaster.targetLufs = master.targetLufs;
                    stemMaster.limiter = master.limiter;
                    stemMaster.glue = master.glue;
                    float[] rendered = Mixer.render(
                            solo, SAMPLE_RATE, stemMaster);
                    short[] pcm = Mixer.toPcm16(rendered);
                    File tmp = new File(getCacheDir(),
                            "mcp-stem-" + i + "." + format.ext);
                    AudioExporter.encode(pcm, SAMPLE_RATE, format.id, tmp,
                            null, exportCancelled);
                    String entryName = String.format(Locale.US,
                            "%02d_%s.%s", i + 1,
                            sanitizeFileName(track.name), format.ext);
                    entries.add(entryName);
                    zip.putNextEntry(new java.util.zip.ZipEntry(entryName));
                    try (FileInputStream in = new FileInputStream(tmp)) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
                    }
                    zip.closeEntry();
                }
            }
            String fileName = mcpExportBaseName() + "_stems.zip";
            Uri saved = saveFileToDownloads(
                    zipFile, fileName, "application/zip");
            mcpEndExport("MCP: ステムを保存しました");
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("savedTo", "Downloads/utAIte/" + fileName);
            m.put("uri", String.valueOf(saved));
            m.put("entries", entries);
            return m;
        } catch (Exception e) {
            mcpEndExport("MCP: ステム書き出しに失敗しました");
            throw e;
        }
    }

    private java.util.Map<String, Object> mcpExportMidi(
            java.util.Map<String, Object> args) throws Exception {
        Mixer.Track track = mcpTrackAt(args);
        PitchEdit.Analysis analysis = onUi(() -> editAnalyses.get(track));
        if (analysis == null) {
            analysis = PitchEdit.analyze(
                    track.pcm, SAMPLE_RATE, editKeyRoot, editScale);
            PitchEdit.Analysis computed = analysis;
            onUi(() -> {
                editAnalyses.put(track, computed);
                return null;
            });
        }
        List<MidiExport.Note> notes = MidiExport.blobsToNotes(
                analysis.blobs, track.offsetMs / 1000.0);
        if (notes.isEmpty()) {
            throw new Exception("音符が検出できませんでした");
        }
        byte[] smf = MidiExport.encode(notes, projectBpm, track.name);
        File tmp = new File(getCacheDir(), "utaite-mcp-midi.mid");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(smf);
        }
        String fileName = mcpExportBaseName() + ".mid";
        Uri saved = saveFileToDownloads(tmp, fileName, "audio/midi");
        handler.post(() -> setStatusText(
                "MCP: MIDIを保存しました（" + notes.size() + "音符）"));
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("savedTo", "Downloads/utAIte/" + fileName);
        m.put("uri", String.valueOf(saved));
        m.put("noteCount", notes.size());
        return m;
    }

    private java.util.Map<String, Object> mcpExportHandoff(
            java.util.Map<String, Object> args) throws Exception {
        if (mcpTrackSnapshot().isEmpty()) {
            throw new Exception("トラックがありません");
        }
        Handoff.Project project = onUi(this::buildHandoffProject);
        File tmp = new File(getCacheDir(), "utaite-mcp-handoff.zip");
        try (OutputStream out = new BufferedOutputStream(
                new FileOutputStream(tmp))) {
            Handoff.write(project, out);
        }
        String fileName = mcpExportBaseName() + "_handoff.zip";
        Uri saved = saveFileToDownloads(tmp, fileName, "application/zip");
        handler.post(() -> setStatusText("MCP: 受け渡しファイルを保存しました"));
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("savedTo", "Downloads/utAIte/" + fileName);
        m.put("uri", String.valueOf(saved));
        m.put("sizeBytes", tmp.length());
        if (McpJson.bool(args, "includeBase64", false)) {
            byte[] bytes = new byte[(int) tmp.length()];
            try (FileInputStream in = new FileInputStream(tmp)) {
                int off = 0;
                while (off < bytes.length) {
                    int n = in.read(bytes, off, bytes.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            m.put("zipBase64", android.util.Base64.encodeToString(
                    bytes, android.util.Base64.NO_WRAP));
        }
        return m;
    }

    private java.util.Map<String, Object> mcpImportHandoff(
            java.util.Map<String, Object> args) throws Exception {
        String base64 = McpJson.str(args, "zipBase64", "");
        if (base64.isEmpty()) {
            throw new Exception("zipBase64が必要です");
        }
        byte[] bytes;
        try {
            bytes = android.util.Base64.decode(
                    base64, android.util.Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            throw new Exception("zipBase64をデコードできませんでした");
        }
        Handoff.Project project = Handoff.read(
                new java.io.ByteArrayInputStream(bytes));
        onUi(() -> {
            applyHandoffProject(project);
            return null;
        });
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("title", project.title);
        m.put("sourceApp", project.sourceApp);
        m.put("trackCount", Math.min(project.tracks.size(), MAX_TRACKS));
        return m;
    }

    private java.util.Map<String, Object> mcpRenderVideo(
            java.util.Map<String, Object> args) throws Exception {
        String style = McpJson.str(args, "style", flow.styleId);
        String aspect = McpJson.str(args, "aspect",
                aspectId == 101 ? "1:1" : aspectId == 102 ? "16:9" : "9:16");
        String formatId = McpJson.str(args, "format", videoFormatId);
        Formats.VideoFormatInfo format = null;
        for (Formats.VideoFormatInfo f : Formats.videoFormats()) {
            if (f.id.equals(formatId)) format = f;
        }
        if (format == null) {
            throw new Exception("形式が不正です: " + formatId);
        }
        if (!format.available) throw new Exception(format.reason);
        int width = "1:1".equals(aspect) ? 1080
                : "16:9".equals(aspect) ? 1920 : 1080;
        int height = "16:9".equals(aspect) ? 1080 : 1920;
        mcpBeginExport("MCP: 動画を書き出し中…");
        try {
            onUi(() -> {
                stopPlayback();
                return null;
            });
            float[] mix = mcpRenderMix(master.loudness);
            if (master.normalize && !master.loudness) {
                float peak = 0f;
                for (float v : mix) peak = Math.max(peak, Math.abs(v));
                if (peak > 0) {
                    float scale = 0.89f / peak;
                    for (int i = 0; i < mix.length; i++) mix[i] *= scale;
                }
            }
            short[] audio = Mixer.toPcm16(mix);
            int[] trim = onUi(this::currentTrimFrames);
            String styleId = UtaiteFlow.normalizeStyle(style);
            VideoScene.Scene scene = onUi(() -> {
                String savedStyle = flow.styleId;
                flow.styleId = styleId;
                VideoScene.Scene built = buildFlowScene();
                flow.styleId = savedStyle;
                return built;
            });
            File tmp = new File(getCacheDir(),
                    "utaite-mcp-export." + format.ext);
            VideoExporter.export(audio, SAMPLE_RATE, trim[0], trim[1],
                    width, height, tmp, format, scene, null, exportCancelled);
            String fileName = mcpExportBaseName() + "." + format.ext;
            Uri saved = saveToMediaStore(tmp, fileName, format.mime,
                    Environment.DIRECTORY_MOVIES + "/utAIte", true);
            lastVideoUri = saved;
            lastVideoMime = format.mime;
            mcpEndExport("MCP: 動画を保存しました");
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("savedTo", "Movies/utAIte/" + fileName);
            m.put("uri", String.valueOf(saved));
            m.put("style", UtaiteFlow.normalizeStyle(style));
            m.put("aspect", aspect);
            m.put("format", format.id);
            return m;
        } catch (Exception e) {
            mcpEndExport("MCP: 動画書き出しに失敗しました");
            throw e;
        }
    }

    // ------------------------------------------- 歌ってみたフロー v2.13.0
    // 伴奏→録音→仕上げ→動画→投稿を1画面パネルで一気通貫。
    // 進捗と設定はプロジェクトに保存され、途中で閉じても再開できる。

    /**
     * 動画・投稿・立ち絵設定ではプレビューを最大化するため、
     * 上部バーとトランスポートを隠す（編集モードと同じ扱い）。
     * 録音ボタン等はこのステップでは使わない。
     */
    private void updateFlowChrome(boolean bigPreview) {
        if (editMode) return;
        int vis = bigPreview ? View.GONE : View.VISIBLE;
        if (topBarLayout != null) topBarLayout.setVisibility(vis);
        if (transportLayout != null) transportLayout.setVisibility(vis);
    }

    private void openFlow(int step) {
        flow.step = Math.max(0, Math.min(4, step));
        flowOpen = true;
        flowCharacterMode = false;
        lyricsSearchOpen = false;
        ytSearchOpen = false;
        transcribeOpen = false;
        textEditorKind = 0;
        openPanel = "flow";
        showOverlay("歌ってみたを作る", buildFlowPanel());
        if (flow.step >= 3) ensureFlowBlobsAsync();
    }

    private void refreshFlowPanel() {
        if (!flowOpen) return;
        openPanel = "flow";
        showOverlay(textEditorKind == 1 && !transcribeOpen
                        && !lyricsSearchOpen ? "歌詞を編集"
                : textEditorKind == 2 ? "投稿文を編集"
                : transcribeOpen ? "歌声から文字起こし"
                : ytSearchOpen ? "YouTubeで探す"
                : lyricsSearchOpen ? "歌詞を探す"
                : flowCharacterMode ? "立ち絵・背景の設定"
                : "歌ってみたを作る", buildFlowPanel());
    }

    private void closeFlow() {
        flowOpen = false;
        flowCharacterMode = false;
        lyricsSearchOpen = false;
        ytSearchOpen = false;
        transcribeOpen = false;
        destroyYtSearchWebView();
        closeOverlay();
    }

    private Mixer.Track flowVocalTrack() {
        int idx = UtaiteFlow.vocalIndex(tracks);
        return idx >= 0 ? tracks.get(idx) : null;
    }

    private Mixer.Track flowAccompanimentTrack() {
        for (Mixer.Track t : tracks) {
            String role = TrackRole.normalize(t.role);
            if (TrackRole.INSTRUMENT.equals(role)
                    || TrackRole.BASS.equals(role)
                    || TrackRole.DRUMS.equals(role)) {
                return t;
            }
        }
        return null;
    }

    private Button flowChip(String text, boolean active) {
        Button b = active ? primaryButton(text) : secondaryButton(text);
        b.setTextSize(13);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return b;
    }

    private LinearLayout flowRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, 0);
        return row;
    }

    private LinearLayout.LayoutParams flowWeightLp(int heightDp,
                                                    boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, dp(heightDp), 1f);
        if (!first) lp.leftMargin = dp(6);
        return lp;
    }

    private TextView flowGuide(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(13);
        label.setTextColor(theme().muted);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setPadding(0, dp(6), 0, 0);
        return label;
    }

    private EditText flowTextInput(String hint, String value,
                                   boolean multiline) {
        Themes.Theme t = theme();
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(value == null ? "" : value);
        input.setTextSize(14);
        input.setTextColor(t.text);
        input.setHintTextColor(t.muted);
        input.setBackground(inputBg());
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (multiline) {
            input.setSingleLine(false);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            // 長文は欄の中でスクロールする。画面全体は固定のまま。
            input.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            input.setLineSpacing(0f, 1.25f);
            input.setOnTouchListener((v, event) -> {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                return false;
            });
        } else {
            input.setSingleLine(true);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
        }
        return input;
    }

    private View buildFlowPanel() {
        // フロー中は上部バーとトランスポートを隠す。下部に同じ
        // 録音・再生・パネルキーが重複して残り、歌詞欄などの
        // 高さを圧迫していたため（v2.15.1）。
        updateFlowChrome(true);
        if (flow.step != 1 && !recording && ytWebView != null) {
            ytPlayerCommand("ytPause");
        }
        Themes.Theme t = theme();
        flowRecordButton = null;
        flowFinishButton = null;
        flowExportButton = null;
        flowExportProgress = null;
        flowPreviewView = null;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);

        if (transcribeOpen) {
            panel.addView(buildTranscribePage(),
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            LinearLayout nav = flowRow();
            Button back = secondaryButton("戻る");
            back.setTextSize(14);
            back.setSingleLine(true);
            back.setOnClickListener(v -> {
                transcribeOpen = false;
                refreshFlowPanel();
            });
            nav.addView(back, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
            panel.addView(nav);
            return panel;
        }

        if (ytSearchOpen) {
            panel.addView(buildYtSearchPage(),
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            return panel;
        }

        if (lyricsSearchOpen) {
            panel.addView(buildLyricsSearchPage(),
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            LinearLayout nav = flowRow();
            Button back = secondaryButton("戻る");
            back.setTextSize(14);
            back.setSingleLine(true);
            back.setOnClickListener(v -> {
                lyricsSearchOpen = false;
                refreshFlowPanel();
            });
            nav.addView(back, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
            panel.addView(nav);
            return panel;
        }

        if (textEditorKind != 0) {
            panel.addView(buildTextEditorPage(),
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            LinearLayout nav = flowRow();
            Button done = primaryButton("完了");
            done.setTextSize(16);
            done.setSingleLine(true);
            done.setContentDescription("編集を終えて元の画面へ戻る");
            done.setOnClickListener(v -> {
                textEditorKind = 0;
                markDirty();
                refreshFlowPanel();
            });
            nav.addView(done, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
            panel.addView(nav);
            return panel;
        }

        if (flowCharacterMode) {
            panel.addView(buildFlowCharacterPage(),
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            LinearLayout nav = flowRow();
            Button back = secondaryButton("動画ステップへ戻る");
            back.setTextSize(14);
            back.setSingleLine(true);
            back.setOnClickListener(v -> {
                flowCharacterMode = false;
                refreshFlowPanel();
            });
            nav.addView(back, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
            panel.addView(nav);
            return panel;
        }

        // ステップは4つ固定（伴奏→歌う→動画→投稿）。仕上げは
        // 自動で、調整は「歌う」から開くサブページ。モード切替は
        // 置かない（docs/WORKFLOWS.md）。
        flow.simpleMode = true;
        int[] stepIds = new int[]{0, 1, 3, 4};
        String[] stepLabels = new String[]{"伴奏", "歌う", "動画", "投稿"};
        LinearLayout steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.HORIZONTAL);
        steps.setBackground(Material.channel(t, density(), dp(4)));
        steps.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int si = 0; si < stepIds.length; si++) {
            final int step = stepIds[si];
            final int i = step;
            Button key = new Button(this);
            key.setText((si + 1) + " " + stepLabels[si]);
            key.setTextSize(13);
            key.setAllCaps(false);
            key.setSingleLine(true);
            flatButton(key);
            boolean active = i == (flow.step == 2 ? 1 : flow.step);
            boolean done = flowStepDone(i);
            key.setBackground(active
                    ? Material.selectorKnob(t, density())
                    : rippleBg(Color.TRANSPARENT, dp(3)));
            key.setTextColor(active ? t.keyText
                    : done ? t.text : t.muted);
            key.setTypeface(active || done
                    ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (done && !active) {
                key.setPaintFlags(key.getPaintFlags()
                        | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            }
            key.setContentDescription(stepLabels[si]
                    + "ステップ" + (active ? "（現在）" : ""));
            key.setOnClickListener(v -> {
                flow.step = step;
                markDirty();
                refreshFlowPanel();
                if (step >= 3) ensureFlowBlobsAsync();
            });
            addPressMotion(key);
            steps.addView(key, new LinearLayout.LayoutParams(0, dp(48), 1f));
        }
        panel.addView(steps);
        {
            panel.addView(flowGuide(flowStepGuide()));
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        switch (flow.step) {
            case 0: buildFlowStepAccompaniment(content); break;
            case 1: buildFlowStepRecord(content); break;
            case 2: buildFlowStepFinish(content); break;
            case 3: buildFlowStepVideo(content); break;
            default: buildFlowStepPost(content); break;
        }
        panel.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        String nextGuide = flowNextGuide();
        if (!nextGuide.isEmpty()) {
            TextView guide = flowGuide(nextGuide);
            guide.setTextColor(theme().text);
            guide.setTypeface(Typeface.DEFAULT_BOLD);
            panel.addView(guide);
        }

        LinearLayout nav = flowRow();
        Button back = secondaryButton(flow.step == 0 ? "閉じる" : "戻る");
        back.setTextSize(15);
        back.setSingleLine(true);
        back.setOnClickListener(v -> {
            if (flow.step == 0) {
                markDirty();
                closeFlow();
            } else {
                flow.step = flow.step == 3 ? 1 : flow.step - 1;
                markDirty();
                refreshFlowPanel();
            }
        });
        nav.addView(back, flowWeightLp(56, true));
        Button next = flowNextReady()
                ? primaryButton(flow.step == 4 ? "完了" : "次へ")
                : secondaryButton(flow.step == 4 ? "完了" : "次へ");
        next.setTextSize(16);
        next.setSingleLine(true);
        next.setEnabled(!flowFinishing);
        next.setOnClickListener(v -> {
            if (flow.step >= 4) {
                markDirty();
                closeFlow();
                return;
            }
            if (flow.simpleMode && flow.step == 0
                    && flowAccompanimentTrack() == null
                    && flowVocalTrack() == null
                    && !flow.hasYoutube()) {
                toast("先に伴奏を選んでください。"
                        + "YouTubeで探すこともできます");
                return;
            }
            if (flow.simpleMode && (flow.step == 1 || flow.step == 2)) {
                if (flowVocalTrack() == null) {
                    toast("先に録音してください。"
                            + "録音済みファイルも使えます");
                    return;
                }
                if (!flow.finished) {
                    // かんたんモードの仕上げは自動。
                    runFlowFinish(() -> {
                        flow.step = 3;
                        markDirty();
                        refreshFlowPanel();
                        ensureFlowBlobsAsync();
                    });
                    return;
                }
                flow.step = 3;
            } else {
                flow.step++;
            }
            markDirty();
            refreshFlowPanel();
            if (flow.step >= 3) ensureFlowBlobsAsync();
        });
        nav.addView(next, flowWeightLp(56, false));
        panel.addView(nav);
        return panel;
    }

    /** 次へ進める条件。進めない理由を画面に書くため（v2.15.1）。 */
    private boolean flowNextReady() {
        switch (flow.step) {
            case 0:
                return flowAccompanimentTrack() != null
                        || flowVocalTrack() != null
                        || flow.hasYoutube();
            case 1:
            case 2:
                return flowVocalTrack() != null && !recording;
            default:
                return true;
        }
    }

    private String flowNextGuide() {
        if (flowFinishing) return "仕上げ中です。終わるまで待ってください";
        switch (flow.step) {
            case 0:
                return flowNextReady()
                        ? "伴奏が選ばれています。「次へ」で歌う画面へ"
                        : "伴奏ファイルかYouTubeを選ぶと「次へ」が使えます";
            case 1:
            case 2:
                if (recording) return "録音中です。止めると「次へ」が使えます";
                return flowVocalTrack() != null
                        ? "歌唱があります。「次へ」で仕上げて動画へ"
                        : "録音するか歌唱ファイルを取り込むと「次へ」が使えます";
            case 3:
                return lastVideoUri == null
                        ? "動画を書き出すと投稿に進めます"
                        : "動画があります。「次へ」で投稿へ";
            default:
                return "";
        }
    }

    private boolean flowStepDone(int step) {
        switch (step) {
            case 0: return flowAccompanimentTrack() != null
                    || flowVocalTrack() != null || flow.hasYoutube();
            case 1: return flowVocalTrack() != null;
            case 2: return flow.finished;
            case 3: return lastVideoUri != null;
            default: return lastVideoUri != null
                    && lastThumbnailUri != null;
        }
    }

    private String flowStepGuide() {
        switch (flow.step) {
            case 0: return "伴奏ファイルかYouTubeを選んで、歌詞を探すか貼るだけ";
            case 1: return flow.hasYoutube()
                    ? "ヘッドホンを付けて、YouTubeを聴きながら歌う"
                    : "ヘッドホンを付けて、伴奏を聴きながら歌う";
            case 2: return "ボタン1つで音程・ハモリ・音量を整える";
            case 3: return "スタイルとサイズを選んでプレビュー→書き出し";
            default: return "投稿先へ自動投稿はしません。3点を共有して自分で投稿";
        }
    }

    private String flowStatusText() {
        Mixer.Track acc = flowAccompanimentTrack();
        Mixer.Track vocal = flowVocalTrack();
        StringBuilder sb = new StringBuilder();
        sb.append("伴奏 ").append(acc != null ? "あり"
                : flow.hasYoutube() ? "YouTube" : "なし");
        sb.append(" / ボーカル ").append(vocal == null ? "なし" : "あり");
        sb.append(" / 仕上げ ").append(flow.finished ? "済" : "未");
        sb.append(" / 動画 ").append(lastVideoUri == null ? "未" : "済");
        return sb.toString();
    }

    // ---- 歌詞取得 (v2.15.0): LRCLIB検索 / 貼り付け / 文字起こし

    private void clearLyricsTransientState() {
        lyricsSearchOpen = false;
        lyricsSearchMessage = "";
        lyricsSearching = false;
        lyricsCandidates = new ArrayList<>();
    }

    /** 取り込み済み歌詞の入手元表示。無ければ空。 */
    private String lyricsSourceLabel() {
        if (flow.lyrics.trim().isEmpty()) return "";
        boolean synced = !UtaiteFlow.parseLrc(flow.lyricsSyncedLrc)
                .isEmpty()
                && UtaiteFlow.subtitleLines(flow, null, null,
                        SAMPLE_RATE, 0, 0).size()
                        == UtaiteFlow.parseLyricTexts(flow.lyrics).size()
                && !flow.lyricsSyncedLrc.trim().isEmpty();
        String timing = synced ? "・同期タイミング付き" : "";
        if ("lrclib".equals(flow.lyricsSource)) {
            String who = flow.lyricsTrackName.isEmpty() ? ""
                    : "（" + flow.lyricsTrackName
                            + (flow.lyricsArtistName.isEmpty() ? ""
                                    : " / " + flow.lyricsArtistName)
                            + "）";
            return "LRCLIBから取り込み済み" + who + timing;
        }
        if ("transcribe".equals(flow.lyricsSource)) {
            return "歌声からの文字起こし（下書き）" + timing;
        }
        return "";
    }


    /** 歌詞の行数（空行を除く）。 */
    private int lyricsLineCount() {
        return UtaiteFlow.parseLyricTexts(flow.lyrics).size();
    }

    /**
     * 歌詞ブロック: ラベル行（行数＋大きく編集）＋取得ボタン＋
     * スクロールできるプレビュー。プレビューは残り高さいっぱいに
     * 広がり、タップで全画面編集へ展開する（v2.15.1）。
     * 以前は固定要素に押されて1行分しか残らなかった。
     */
    private void addLyricsBlock(LinearLayout content, String label,
                                int minHeightDp) {
        LinearLayout head = flowRow();
        TextView title = sectionLabel(label);
        int lines = lyricsLineCount();
        if (lines > 0) title.setText(label + "　" + lines + "行");
        head.addView(title, flowWeightLp(48, true));
        Button expand = secondaryButton("大きく編集");
        expand.setTextSize(13);
        expand.setSingleLine(true);
        expand.setContentDescription("歌詞を全画面で編集する");
        expand.setOnClickListener(v -> {
            textEditorKind = 1;
            refreshFlowPanel();
        });
        LinearLayout.LayoutParams expandLp =
                new LinearLayout.LayoutParams(dp(118), dp(48));
        expandLp.leftMargin = dp(6);
        head.addView(expand, expandLp);
        content.addView(head);
        content.addView(lyricsActionRow());
        String source = lyricsSourceLabel();
        if (!source.isEmpty()) content.addView(flowGuide(source));
        TextView preview = new TextView(this);
        preview.setTag("lyrics-preview");
        boolean empty = flow.lyrics.trim().isEmpty();
        preview.setText(empty
                ? "歌詞をここに入れます。タップすると大きく編集できます"
                        + "（1行が1字幕）"
                : flow.lyrics);
        preview.setTextSize(15);
        preview.setLineSpacing(0f, 1.3f);
        preview.setTextColor(empty ? theme().muted : theme().text);
        preview.setBackground(inputBg());
        preview.setPadding(dp(14), dp(12), dp(14), dp(12));
        preview.setGravity(Gravity.TOP | Gravity.START);
        preview.setMovementMethod(new ScrollingMovementMethod());
        preview.setContentDescription("歌詞プレビュー。タップで大きく編集");
        preview.setOnClickListener(v -> {
            textEditorKind = 1;
            refreshFlowPanel();
        });
        preview.setMinHeight(dp(minHeightDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = dp(6);
        content.addView(preview, lp);
    }

    /**
     * 長文の全画面編集（歌詞／投稿文）。欄が画面の大半を占め、
     * 内部スクロールで全体を確認できる。キーボード表示時は
     * adjustResize で欄が縮み、入力行は隠れない。
     */
    private View buildTextEditorPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        boolean lyrics = textEditorKind == 1;
        if (lyrics) {
            int lines = lyricsLineCount();
            page.addView(flowGuide(lines > 0
                    ? lines + "行。1行が1字幕になります"
                    : "1行が1字幕になります。貼り付けでも入れられます"));
            page.addView(lyricsActionRow());
            String source = lyricsSourceLabel();
            if (!source.isEmpty()) page.addView(flowGuide(source));
        } else {
            page.addView(flowGuide("投稿先に貼る文です"));
            if (flowPostDraft == null) {
                flowPostDraft = UtaiteFlow.postText(titleText, flow);
            }
        }
        EditText editor = flowTextInput(
                lyrics ? "歌詞をここに貼り付け（1行が1字幕）" : "投稿文",
                lyrics ? flow.lyrics : flowPostDraft, true);
        editor.setTag(lyrics ? "lyrics-editor" : "post-editor");
        editor.setTextSize(16);
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                                                    int a, int b,
                                                    int c) {}
            @Override public void onTextChanged(CharSequence s, int a,
                                                int b, int c) {
                if (lyrics) flow.lyrics = s.toString();
                else flowPostDraft = s.toString();
                if (!loadingProject) markDirty();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = dp(8);
        page.addView(editor, lp);
        editor.post(() -> {
            editor.requestFocus();
            editor.setSelection(editor.getText().length());
            InputMethodManager imm = (InputMethodManager)
                    getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(editor,
                        InputMethodManager.SHOW_IMPLICIT);
            }
        });
        return page;
    }

    /** [歌詞を探す][貼り付け][文字起こし] の行。 */
    private LinearLayout lyricsActionRow() {
        LinearLayout row = flowRow();
        Button search = secondaryButton("歌詞を探す");
        search.setTextSize(13);
        search.setSingleLine(true);
        search.setContentDescription("LRCLIBで歌詞を検索する");
        search.setOnClickListener(v -> openLyricsSearch());
        row.addView(search, flowWeightLp(48, true));
        Button paste = secondaryButton("貼り付け");
        paste.setTextSize(13);
        paste.setSingleLine(true);
        paste.setContentDescription(
                "クリップボードの歌詞を貼り付ける");
        paste.setOnClickListener(v -> pasteLyricsFromClipboard());
        row.addView(paste, flowWeightLp(48, false));
        Button transcribe = secondaryButton("文字起こし");
        transcribe.setTextSize(13);
        transcribe.setSingleLine(true);
        transcribe.setContentDescription(
                "録音した歌声から歌詞を文字起こしする");
        transcribe.setOnClickListener(v -> openTranscribe());
        row.addView(transcribe, flowWeightLp(48, false));
        return row;
    }

    private void openLyricsSearch() {
        lyricsSearchTrack = titleText == null ? "" : titleText.trim();
        lyricsSearchArtist = flow.lyricsArtistName == null
                ? "" : flow.lyricsArtistName;
        lyricsSearchMessage = "";
        lyricsSearchOpen = true;
        refreshFlowPanel();
    }

    /**
     * クリップボードは本人がボタンを押したときだけ読む。
     * 勝手に読みに行くことはしない。
     */
    private void pasteLyricsFromClipboard() {
        ClipboardManager clipboard = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        CharSequence text = null;
        if (clipboard != null && clipboard.hasPrimaryClip()
                && clipboard.getPrimaryClip() != null
                && clipboard.getPrimaryClip().getItemCount() > 0) {
            text = clipboard.getPrimaryClip().getItemAt(0)
                    .coerceToText(this);
        }
        if (text == null || text.toString().trim().isEmpty()) {
            toast("クリップボードに歌詞がありません");
            return;
        }
        String pasted = text.toString().trim();
        // LRC形式の貼り付けならタイミングも取り込む。
        List<UtaiteFlow.LyricLine> synced = UtaiteFlow.parseLrc(pasted);
        if (!synced.isEmpty()) {
            flow.lyrics = UtaiteFlow.lrcPlainText(pasted);
            flow.lyricsSyncedLrc = pasted;
        } else {
            flow.lyrics = pasted;
            flow.lyricsSyncedLrc = "";
        }
        flow.lyricsSource = "paste";
        flow.lyricsTrackName = "";
        flow.lyricsArtistName = "";
        lyricsSearchOpen = false;
        markDirty();
        refreshFlowPanel();
        toast(synced.isEmpty() ? "歌詞を貼り付けました"
                : "歌詞を貼り付けました（同期タイミング付き）");
    }

    private View buildLyricsSearchPage() {
        Themes.Theme t = theme();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        EditText track = flowTextInput("曲名", lyricsSearchTrack, false);
        track.setTag("lyrics-track-input");
        track.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a,
                                                    int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a,
                                                int b, int c) {
                lyricsSearchTrack = s.toString();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        page.addView(track, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));
        EditText artist = flowTextInput("アーティスト名（任意）",
                lyricsSearchArtist, false);
        artist.setTag("lyrics-artist-input");
        artist.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a,
                                                    int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a,
                                                int b, int c) {
                lyricsSearchArtist = s.toString();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout artistRow = flowRow();
        artistRow.addView(artist, flowWeightLp(50, true));
        Button search = primaryButton(lyricsSearching
                ? "検索中…" : "検索");
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setEnabled(!lyricsSearching);
        search.setContentDescription("LRCLIBで歌詞を検索");
        search.setOnClickListener(v -> runLyricsSearch());
        LinearLayout.LayoutParams searchLp =
                new LinearLayout.LayoutParams(dp(96), dp(50));
        searchLp.leftMargin = dp(6);
        artistRow.addView(search, searchLp);
        page.addView(artistRow);

        if (!lyricsSearchMessage.isEmpty()) {
            TextView message = new TextView(this);
            message.setText(lyricsSearchMessage);
            message.setTextSize(13);
            message.setTextColor(t.text);
            message.setMaxLines(3);
            message.setPadding(0, dp(8), 0, 0);
            page.addView(message);
        }

        // 候補リストだけ内部スクロールを許す。
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(6), 0, dp(6));
        if (lyricsCandidates.isEmpty() && !lyricsSearching) {
            TextView empty = new TextView(this);
            empty.setText("曲名を入れて「検索」を押すと候補が出ます。\n"
                    + "同期歌詞ありの候補は字幕タイミング付きで"
                    + "取り込めます。\n見つからない曲は、下の"
                    + "「貼り付け」か「歌詞検索ページを開く」を"
                    + "使ってください。");
            empty.setTextSize(14);
            empty.setLineSpacing(0f, 1.4f);
            empty.setTextColor(t.muted);
            empty.setPadding(dp(4), dp(16), dp(4), dp(16));
            list.addView(empty);
        }
        for (Lrclib.Record record : lyricsCandidates) {
            list.addView(lyricsCandidateRow(record));
        }
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout fallback = flowRow();
        Button paste = secondaryButton("貼り付け");
        paste.setTextSize(13);
        paste.setSingleLine(true);
        paste.setOnClickListener(v -> pasteLyricsFromClipboard());
        fallback.addView(paste, flowWeightLp(48, true));
        Button web = secondaryButton("歌詞検索ページを開く");
        web.setTextSize(13);
        web.setSingleLine(true);
        web.setOnClickListener(v -> openLyricsWebSearch());
        fallback.addView(web, flowWeightLp(48, false));
        page.addView(fallback);

        TextView credit = new TextView(this);
        credit.setText("歌詞データ: LRCLIB (lrclib.net)。"
                + "歌詞の著作権は各権利者に帰属します");
        credit.setTextSize(11);
        credit.setTextColor(t.muted);
        credit.setMaxLines(2);
        credit.setPadding(0, dp(6), 0, 0);
        page.addView(credit);
        return page;
    }

    private View lyricsCandidateRow(Lrclib.Record record) {
        Themes.Theme t = theme();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(6), dp(12), dp(6));
        row.setBackground(secondaryBg());
        row.setClickable(true);
        row.setFocusable(true);
        TextView title = new TextView(this);
        title.setText(record.trackName
                + (record.artistName.isEmpty() ? ""
                        : " / " + record.artistName));
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(t.keyText);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(title);
        StringBuilder sub = new StringBuilder();
        if (!record.albumName.isEmpty()) sub.append(record.albumName);
        if (record.durationSec > 0) {
            if (sub.length() > 0) sub.append(" ・ ");
            sub.append(WaveMath.formatTime(record.durationSec));
        }
        if (sub.length() > 0) sub.append(" ・ ");
        sub.append(record.hasSynced() ? "同期歌詞あり" : "歌詞のみ");
        TextView detail = new TextView(this);
        detail.setText(sub.toString());
        detail.setTextSize(12);
        detail.setTextColor(t.muted);
        detail.setSingleLine(true);
        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(detail);
        row.setContentDescription(record.trackName + " "
                + record.artistName + " "
                + (record.hasSynced() ? "同期歌詞あり" : "歌詞のみ")
                + "。タップで取り込む");
        row.setOnClickListener(v -> importLyricsRecord(record));
        addPressMotion(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);
        return row;
    }

    private void runLyricsSearch() {
        String track = lyricsSearchTrack == null
                ? "" : lyricsSearchTrack.trim();
        if (track.isEmpty()) {
            lyricsSearchMessage = "曲名を入れてください";
            refreshFlowPanel();
            return;
        }
        if (lyricsSearching) return;
        lyricsSearching = true;
        lyricsSearchMessage = "検索中…";
        refreshFlowPanel();
        String artist = lyricsSearchArtist == null
                ? "" : lyricsSearchArtist.trim();
        new Thread(() -> {
            List<Lrclib.Record> found = new ArrayList<>();
            String message;
            try {
                for (Lrclib.Record record
                        : Lrclib.search(track, artist)) {
                    if (record.usable()) found.add(record);
                }
                message = found.isEmpty()
                        ? "見つかりませんでした。曲名・アーティスト名を"
                                + "変えるか、貼り付け・歌詞検索ページを"
                                + "使ってください"
                        : found.size() + "件見つかりました。"
                                + "タップで取り込みます";
            } catch (Lrclib.LrclibException e) {
                message = Lrclib.errorMessage(e)
                        + "。貼り付けも使えます";
            }
            List<Lrclib.Record> result = found;
            String resultMessage = message;
            handler.post(() -> {
                lyricsSearching = false;
                lyricsCandidates = result;
                lyricsSearchMessage = resultMessage;
                if (lyricsSearchOpen) refreshFlowPanel();
            });
        }, "lyrics-search").start();
    }

    private void importLyricsRecord(Lrclib.Record record) {
        if (record.hasSynced()) {
            flow.lyricsSyncedLrc = record.syncedLyrics;
            flow.lyrics = UtaiteFlow.lrcPlainText(record.syncedLyrics);
            if (flow.lyrics.trim().isEmpty() && record.hasPlain()) {
                flow.lyrics = record.plainLyrics.trim();
                flow.lyricsSyncedLrc = "";
            }
        } else {
            flow.lyrics = record.plainLyrics.trim();
            flow.lyricsSyncedLrc = "";
        }
        flow.lyricsSource = "lrclib";
        flow.lyricsTrackName = record.trackName;
        flow.lyricsArtistName = record.artistName;
        if (titleText == null || titleText.trim().isEmpty()) {
            titleText = record.trackName;
        }
        lyricsSearchOpen = false;
        markDirty();
        refreshFlowPanel();
        toast(record.hasSynced()
                ? "歌詞を取り込みました（同期タイミング付き）"
                : "歌詞を取り込みました");
    }

    /** 歌詞検索ページ（Web検索）をブラウザで開く。取得はしない。 */
    private void openLyricsWebSearch() {
        String query = (lyricsSearchTrack == null
                ? "" : lyricsSearchTrack.trim())
                + " " + (lyricsSearchArtist == null
                ? "" : lyricsSearchArtist.trim()) + " 歌詞";
        try {
            String url = "https://www.google.com/search?q="
                    + java.net.URLEncoder.encode(query.trim(), "UTF-8");
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast("開けませんでした");
        }
    }

    private void openTranscribe() {
        transcribeOpen = true;
        transcribeMessage = "";
        refreshFlowPanel();
    }

    private View buildTranscribePage() {
        Themes.Theme t = theme();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        TextView guide = new TextView(this);
        guide.setText("録音した歌声を端末の中で文字起こしします。"
                + "音声は外部へ送りません。結果は下書きで、"
                + "直してから歌詞欄へ入れられます");
        guide.setTextSize(13);
        guide.setTextColor(t.muted);
        guide.setMaxLines(3);
        page.addView(guide);

        boolean ready = WhisperNative.modelReady(getFilesDir());
        Mixer.Track vocal = flowVocalTrack();
        TextView status = new TextView(this);
        status.setText(transcribeMessage.isEmpty()
                ? (ready
                        ? "モデル取得済み（" + Transcribe.MODEL_LABEL + "）"
                        : "モデル未取得（" + Transcribe.MODEL_LABEL
                                + "）。保存先はアプリ専用領域です")
                : transcribeMessage);
        status.setTextSize(13);
        status.setTextColor(t.text);
        status.setMaxLines(3);
        status.setPadding(0, dp(10), 0, dp(10));
        page.addView(status);

        LinearLayout modelRow = flowRow();
        Button download = secondaryButton(ready
                ? "モデルを削除" : "モデルを取得（約60MB）");
        download.setTextSize(13);
        download.setSingleLine(true);
        download.setEnabled(!transcribeBusy);
        download.setOnClickListener(v -> {
            if (WhisperNative.modelReady(getFilesDir())) {
                WhisperNative.deleteModel(getFilesDir());
                transcribeMessage = "モデルを削除しました";
                refreshFlowPanel();
            } else {
                runModelDownload();
            }
        });
        modelRow.addView(download, flowWeightLp(48, true));
        Button run = primaryButton(transcribeBusy
                ? "処理中…" : "文字起こしする");
        run.setTextSize(14);
        run.setSingleLine(true);
        run.setEnabled(!transcribeBusy && ready && vocal != null);
        run.setContentDescription(vocal == null
                ? "先に歌声を録音してください" : "歌声を文字起こしする");
        run.setOnClickListener(v -> runTranscribe());
        modelRow.addView(run, flowWeightLp(48, false));
        page.addView(modelRow);
        if (vocal == null) {
            page.addView(flowGuide(
                    "まだ歌声がありません。「歌う」ステップで録音してください"));
        }

        if (transcribeDraft != null && transcribeDraft.ok()) {
            TextView draftLabel = sectionLabel(
                    transcribeDraft.usedExistingLyrics
                            ? "下書き（既存の歌詞行にタイミングを割り当て済み）"
                            : "下書き（タイミング付き・編集できます）");
            page.addView(draftLabel);
            EditText draft = flowTextInput("文字起こし結果",
                    transcribeDraft.plainText(), true);
            draft.setTag("transcribe-draft");
            page.addView(draft, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            LinearLayout applyRow = flowRow();
            Button apply = primaryButton("この下書きを歌詞欄へ入れる");
            apply.setTextSize(14);
            apply.setSingleLine(true);
            apply.setEnabled(!transcribeBusy);
            apply.setOnClickListener(v -> applyTranscribeDraft(draft));
            applyRow.addView(apply, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
            page.addView(applyRow);
        } else {
            View spacer = new View(this);
            page.addView(spacer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            page.addView(flowGuide(
                    "歌唱では誤りが出ます。正確な歌詞は検索が確実です"));
        }
        return page;
    }

    private void runModelDownload() {
        transcribeBusy = true;
        transcribeMessage = "モデルを取得しています…";
        refreshFlowPanel();
        new Thread(() -> {
            String error = null;
            try {
                long[] lastMb = {-1};
                WhisperNative.downloadModel(getFilesDir(),
                        (done, total) -> {
                            long mb = done / (1024 * 1024);
                            if (mb == lastMb[0]) return;
                            lastMb[0] = mb;
                            handler.post(() -> {
                                if (!transcribeOpen) return;
                                transcribeMessage = "モデルを取得しています "
                                        + Transcribe.formatSize(done)
                                        + " / "
                                        + Transcribe.formatSize(total);
                                refreshFlowPanel();
                            });
                        });
            } catch (Exception e) {
                String m = e.getMessage();
                error = m != null && m.matches(".*[ぁ-んァ-ヶ一-龠].*")
                        ? m
                        : "ダウンロードに失敗しました。"
                                + "通信を確認して再試行してください";
            }
            final String result = error;
            handler.post(() -> {
                transcribeBusy = false;
                transcribeMessage = result == null
                        ? "モデルを取得しました" : result;
                if (transcribeOpen) refreshFlowPanel();
            });
        }, "whisper-model").start();
    }

    private void runTranscribe() {
        Mixer.Track vocal = flowVocalTrack();
        if (vocal == null || transcribeBusy) return;
        if (Transcribe.isSilent(vocal.pcm)) {
            transcribeMessage = "歌声が無音に近いため文字起こしできません";
            refreshFlowPanel();
            return;
        }
        transcribeBusy = true;
        transcribeMessage = "文字起こししています。曲の長さだけ"
                + "時間がかかります…";
        refreshFlowPanel();
        final short[] pcm = vocal.pcm.clone();
        final double offsetSec = vocal.offsetMs / 1000.0;
        final List<String> existing =
                UtaiteFlow.parseLyricTexts(flow.lyrics);
        new Thread(() -> {
            Transcribe.Result result = null;
            String error = null;
            try {
                float[] samples = Transcribe.toWhisperPcm(
                        pcm, SAMPLE_RATE, offsetSec);
                List<Transcribe.Segment> raw = WhisperNative.run(
                        WhisperNative.modelFile(getFilesDir()), samples);
                List<PitchEdit.Blob> blobs = null;
                try {
                    PitchEdit.Analysis analysis = PitchEdit.analyze(
                            pcm, SAMPLE_RATE, 0,
                            MusicTheory.Scale.MAJOR);
                    blobs = analysis.blobs;
                } catch (Exception ignored) {
                    // ブロブが無くてもASRタイミングだけで進める。
                }
                result = Transcribe.buildResult(raw, blobs, offsetSec,
                        existing.isEmpty() ? null : existing);
                if (!result.ok()) error = result.message;
            } catch (Exception e) {
                error = e.getMessage() == null
                        ? "文字起こしに失敗しました" : e.getMessage();
            }
            final Transcribe.Result done = result;
            final String failure = error;
            handler.post(() -> {
                transcribeBusy = false;
                if (failure == null && done != null) {
                    transcribeDraft = done;
                    transcribeMessage = done.usedExistingLyrics
                            ? "既存の歌詞行にタイミングを割り当てました"
                            : "下書きができました。直してから入れてください";
                } else {
                    transcribeMessage = failure;
                }
                if (transcribeOpen) refreshFlowPanel();
            });
        }, "whisper-transcribe").start();
    }

    private void applyTranscribeDraft(EditText draftInput) {
        if (transcribeDraft == null || !transcribeDraft.ok()) return;
        String edited = draftInput.getText().toString().trim();
        if (edited.isEmpty()) {
            toast("下書きが空です");
            return;
        }
        boolean unedited = edited.equals(transcribeDraft.plainText());
        flow.lyrics = edited;
        // 編集していなければタイミング付き。編集後は行対応が崩れる
        // ため、字幕側の自動推定へ戻す（既存の安全側の挙動）。
        flow.lyricsSyncedLrc = unedited ? transcribeDraft.toLrc() : "";
        if (!transcribeDraft.usedExistingLyrics) {
            flow.lyricsSource = "transcribe";
            flow.lyricsTrackName = "";
            flow.lyricsArtistName = "";
        }
        transcribeOpen = false;
        markDirty();
        refreshFlowPanel();
        toast(unedited
                ? "タイミング付きで歌詞欄へ入れました"
                : "歌詞欄へ入れました（字幕タイミングは自動推定）");
    }

    // ---- step 0: 伴奏
    private void buildFlowStepAccompaniment(LinearLayout content) {
        EditText title = flowTextInput("曲名（任意・動画と投稿文に入ります）",
                titleText, false);
        title.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a,
                                                    int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a,
                                                int b, int c) {
                titleText = s.toString();
                if (titleInput != null
                        && !titleInput.getText().toString()
                                .equals(titleText)) {
                    titleInput.setText(titleText);
                }
                if (!loadingProject) markDirty();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        content.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        // URL貼り付けが主役。探すボタンはYouTube検索ページを開く。
        addYtUrlRow(content);
        addYtSelectedRow(content);

        LinearLayout row = flowRow();
        addAccompanimentFileButtons(row, false, 48);
        content.addView(row);
        Mixer.Track acc = flowAccompanimentTrack();
        if (acc != null && !flow.hasYoutube()) {
            content.addView(flowGuide("伴奏: " + acc.name + "（"
                    + WaveMath.formatTime(acc.pcm.length
                            / (double) SAMPLE_RATE) + "）"));
        }

        addLyricsBlock(content, "歌詞（字幕になります・任意）", 132);
    }

    /** 伴奏ファイル取り込み＋デモ。検索を開いている間も残す。 */
    private void addAccompanimentFileButtons(LinearLayout row,
                                             boolean first) {
        addAccompanimentFileButtons(row, first, 54);
    }

    private void addAccompanimentFileButtons(LinearLayout row,
                                             boolean first,
                                             int heightDp) {
        Mixer.Track acc = flowAccompanimentTrack();
        Button importAcc = first
                ? primaryButton(acc == null
                        ? "伴奏ファイルを選ぶ" : "伴奏を追加")
                : secondaryButton(acc == null ? "伴奏ファイル" : "伴奏を追加");
        importAcc.setTextSize(first ? 15 : 13);
        importAcc.setSingleLine(true);
        importAcc.setEnabled(tracks.size() < MAX_TRACKS && !recording);
        importAcc.setOnClickListener(v -> {
            flowImportAccompaniment = true;
            onImportButton();
        });
        row.addView(importAcc, flowWeightLp(heightDp, first));
        Button demo = secondaryButton("デモで試す");
        demo.setTextSize(13);
        demo.setSingleLine(true);
        demo.setOnClickListener(v -> addFlowDemo());
        row.addView(demo, flowWeightLp(heightDp, false));
    }

    /** 選択済み動画の表示と解除。未選択なら何も出さない。 */
    private void addYtSelectedRow(LinearLayout content) {
        if (!flow.hasYoutube()) return;
        LinearLayout row = flowRow();
        String label = flow.ytTitle.isEmpty()
                ? flow.ytVideoId : flow.ytTitle;
        if (!flow.ytChannel.isEmpty()) {
            label += "（" + flow.ytChannel + "）";
        }
        TextView selected = flowGuide("YouTube: " + label);
        selected.setTextColor(theme().text);
        row.addView(selected, flowWeightLp(40, true));
        Button clear = secondaryButton("解除");
        clear.setTextSize(13);
        clear.setSingleLine(true);
        clear.setContentDescription("YouTube動画の選択を解除");
        clear.setOnClickListener(v -> clearYoutubeVideo());
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                dp(76), dp(40));
        clearLp.leftMargin = dp(6);
        row.addView(clear, clearLp);
        content.addView(row);
        content.addView(flowGuide(
                "伴奏はYouTubeで再生します。録音と書き出しは歌声だけです"));
    }

    /**
     * 「YouTubeで探す」（アプリ内検索）が主役、URL貼り付けは副。
     * 検索はWebViewで検索結果ページを表示し、動画をタップしたら
     * 動画IDだけ受け取って戻る。音源のダウンロード・抽出・
     * スクレイピングはしない。ログインは求めない。
     */
    private void addYtUrlRow(LinearLayout content) {
        content.addView(sectionLabel("YouTubeカラオケで歌う"));
        LinearLayout searchRow = flowRow();
        boolean nothingChosen = flowAccompanimentTrack() == null
                && flowVocalTrack() == null && !flow.hasYoutube();
        Button search = nothingChosen
                ? primaryButton("YouTubeで探す")
                : secondaryButton("YouTubeで探す");
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setContentDescription(
                "アプリ内でYouTubeカラオケを検索する");
        search.setOnClickListener(v -> openYoutubeSearchPage());
        searchRow.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        content.addView(searchRow);

        LinearLayout urlRow = flowRow();
        EditText url = flowTextInput(
                "または動画のURLを貼る", ytUrlInput, false);
        url.setTag("yt-url-input");
        url.setTextSize(14);
        url.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a,
                                                    int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a,
                                                int b, int c) {
                ytUrlInput = s.toString();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        urlRow.addView(url, flowWeightLp(48, true));
        Button decide = secondaryButton("このURLで歌う");
        decide.setTextSize(13);
        decide.setSingleLine(true);
        decide.setContentDescription("貼ったURLの動画を使う");
        decide.setOnClickListener(v -> {
            String id = YoutubeKaraoke.parseVideoId(ytUrlInput);
            if (id == null) {
                ytUrlMessage = "URLを確認してください。共有リンクが使えます";
                refreshFlowPanel();
                return;
            }
            ytUrlMessage = "";
            ytUrlInput = "";
            boolean same = id.equals(flow.ytVideoId);
            selectYoutubeVideo(id, same ? flow.ytTitle : "",
                    same ? flow.ytChannel : "");
        });
        LinearLayout.LayoutParams decideLp =
                new LinearLayout.LayoutParams(dp(128), dp(48));
        decideLp.leftMargin = dp(6);
        urlRow.addView(decide, decideLp);
        content.addView(urlRow);
        content.addView(flowGuide(ytUrlMessage.isEmpty()
                ? "動画をタップすると選んで戻ります"
                : ytUrlMessage));
    }

    /** 曲名＋カラオケの検索結果をアプリ内WebViewで開く。 */
    private void openYoutubeSearchPage() {
        String title = titleText == null ? "" : titleText.trim();
        if (title.isEmpty()) {
            ytUrlMessage = "先に曲名を入れてください";
            refreshFlowPanel();
            return;
        }
        ytUrlMessage = "";
        ytSearchMessage = "";
        ytSearchLoading = true;
        ytSearchOpen = true;
        refreshFlowPanel();
        ensureYtSearchWebView().loadUrl(
                YoutubeKaraoke.mobileSearchPageUrl(title, true));
    }

    private void closeYtSearch() {
        ytSearchOpen = false;
        destroyYtSearchWebView();
        refreshFlowPanel();
    }

    private void destroyYtSearchWebView() {
        if (ytSearchWebView == null) return;
        WebView web = ytSearchWebView;
        ytSearchWebView = null;
        try {
            web.stopLoading();
            web.loadUrl("about:blank");
            if (web.getParent() instanceof ViewGroup) {
                ((ViewGroup) web.getParent()).removeView(web);
            }
            web.destroy();
        } catch (Exception ignored) {
            // 破棄失敗でも参照は切れている。
        }
    }

    /**
     * 検索用WebView。動画ページへの遷移（watch/shorts/live/embed）
     * を検出したら遷移を止め、動画IDだけ受け取って戻る。
     * SPA遷移でも拾えるよう履歴更新でも検出する。
     * Cookieは既定のままで、読み出さない。
     */
    private WebView ensureYtSearchWebView() {
        if (ytSearchWebView != null) return ytSearchWebView;
        WebView web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                    String url) {
                return handleYtSearchUrl(url);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url,
                                               boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                handleYtSearchUrl(url);
            }

            @Override
            public void onPageStarted(WebView view, String url,
                                      Bitmap favicon) {
                if (handleYtSearchUrl(url)) return;
                ytSearchLoading = true;
                updateYtSearchStatus();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                ytSearchLoading = false;
                updateYtSearchStatus();
            }

            @Override
            public void onReceivedError(WebView view,
                                        android.webkit.WebResourceRequest request,
                                        android.webkit.WebResourceError error) {
                if (request != null && !request.isForMainFrame()) return;
                ytSearchLoading = false;
                ytSearchMessage = "読み込めませんでした。"
                        + "通信を確認するか、URLを貼ってください";
                if (ytSearchOpen) refreshFlowPanel();
            }
        });
        ytSearchWebView = web;
        return web;
    }

    /** 動画ページなら選んで閉じ、true（遷移を止める）を返す。 */
    private boolean handleYtSearchUrl(String url) {
        if (!ytSearchOpen || url == null) return false;
        String id = YoutubeKaraoke.videoIdFromPageUrl(url);
        if (id == null) return false;
        ytSearchOpen = false;
        destroyYtSearchWebView();
        boolean same = id.equals(flow.ytVideoId);
        selectYoutubeVideo(id, same ? flow.ytTitle : "",
                same ? flow.ytChannel : "");
        toast("YouTube動画を選びました");
        return true;
    }

    private void updateYtSearchStatus() {
        if (ytSearchStatusLabel == null) return;
        handler.post(() -> {
            if (ytSearchStatusLabel != null) {
                ytSearchStatusLabel.setText(ytSearchLoading
                        ? "読み込み中…" : "動画をタップで選ぶ");
            }
        });
    }

    private View buildYtSearchPage() {
        Themes.Theme t = theme();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout header = flowRow();
        Button back = secondaryButton("戻る");
        back.setTextSize(13);
        back.setSingleLine(true);
        back.setOnClickListener(v -> {
            if (ytSearchWebView != null && ytSearchWebView.canGoBack()) {
                ytSearchWebView.goBack();
            } else {
                closeYtSearch();
            }
        });
        header.addView(back, flowWeightLp(48, true));
        TextView status = new TextView(this);
        ytSearchStatusLabel = status;
        status.setText(ytSearchLoading ? "読み込み中…"
                : "動画をタップで選ぶ");
        status.setTextSize(13);
        status.setTextColor(t.muted);
        status.setGravity(Gravity.CENTER);
        status.setSingleLine(true);
        header.addView(status, flowWeightLp(48, false));
        page.addView(header);
        if (!ytSearchMessage.isEmpty()) {
            TextView message = new TextView(this);
            message.setText(ytSearchMessage);
            message.setTextSize(13);
            message.setTextColor(t.text);
            message.setMaxLines(2);
            message.setPadding(0, dp(8), 0, 0);
            page.addView(message);
        }
        WebView web = ensureYtSearchWebView();
        if (web.getParent() instanceof ViewGroup) {
            ((ViewGroup) web.getParent()).removeView(web);
        }
        web.setContentDescription("YouTube検索結果");
        page.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void selectYoutubeVideo(String videoId, String title,
                                    String channel) {
        if (!YoutubeKaraoke.isValidVideoId(videoId)) return;
        flow.ytVideoId = videoId;
        flow.ytTitle = title == null ? "" : title;
        flow.ytChannel = channel == null ? "" : channel;
        ytPlayerError = "";
        if (!videoId.equals(ytLoadedVideoId) && ytWebView != null) {
            ytPlayerCommand("ytPause");
        }
        markDirty();
        refreshFlowPanel();
    }

    private void clearYoutubeVideo() {
        flow.ytVideoId = "";
        flow.ytTitle = "";
        flow.ytChannel = "";
        ytPlayerError = "";
        destroyYtPlayer();
        markDirty();
        refreshFlowPanel();
    }

    /** プロジェクト切替時にURL欄・プレーヤーの一時状態を捨てる。 */
    private void clearYtTransientState() {
        ytUrlInput = "";
        ytUrlMessage = "";
        ytPlayerError = "";
        ytSyncArmed = false;
        destroyYtPlayer();
    }

    // ---- YouTubeプレーヤー（公式IFrame埋め込み）

    private WebView ensureYtWebView() {
        if (ytWebView != null) return ytWebView;
        WebView web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                    String url) {
                // 埋め込み再生に必要なYouTube系だけ通し、外へ出さない。
                return !(url.startsWith("https://www.youtube.com/")
                        || url.startsWith("https://youtube.com/")
                        || url.startsWith("https://m.youtube.com/")
                        || url.startsWith(
                                "https://www.youtube-nocookie.com/")
                        || url.startsWith("https://accounts.google.com/"));
            }
        });
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void onReady(int arg) {
                handler.post(() -> ytPlayerError = "");
            }

            @JavascriptInterface
            public void onState(int state) {
                // 状態表示はプレーヤー自体が出す。ここでは何もしない。
            }

            @JavascriptInterface
            public void onError(int code) {
                handler.post(() -> {
                    ytPlayerError =
                            YoutubeKaraoke.playerError(code).message;
                    if (flowOpen && flow.step == 1 && !recording) {
                        refreshFlowPanel();
                    }
                });
            }
        }, "AndroidYt");
        ytWebView = web;
        return web;
    }

    /** 16:9のプレーヤー枠を付ける。再構築時は同じWebViewを移す。 */
    private void addYtPlayer(LinearLayout content) {
        WebView web = ensureYtWebView();
        if (web.getParent() instanceof ViewGroup) {
            ((ViewGroup) web.getParent()).removeView(web);
        }
        if (!flow.ytVideoId.equals(ytLoadedVideoId)) {
            ytLoadedVideoId = flow.ytVideoId;
            ytPlayerError = "";
            web.loadDataWithBaseURL(YoutubeKaraoke.PLAYER_ORIGIN + "/",
                    YoutubeKaraoke.embedHtml(flow.ytVideoId),
                    "text/html", "UTF-8", null);
        }
        float density = getResources().getDisplayMetrics().density;
        int screenWidthDp = (int) (getResources()
                .getDisplayMetrics().widthPixels / density);
        int screenHeightDp = (int) (getResources()
                .getDisplayMetrics().heightPixels / density);
        int widthDp = screenWidthDp - 32;
        int heightDp = widthDp * 9 / 16;
        int capDp = Math.max(120, Math.min(220, screenHeightDp / 4));
        if (heightDp > capDp) {
            heightDp = capDp;
            widthDp = heightDp * 16 / 9;
        }
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        TextView placeholder = new TextView(this);
        placeholder.setText("YouTubeプレーヤー");
        placeholder.setTextColor(Color.WHITE);
        placeholder.setTextSize(14);
        placeholder.setGravity(Gravity.CENTER);
        frame.addView(placeholder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        frame.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(Math.max(160, widthDp)), dp(Math.max(90, heightDp)));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(4);
        web.setContentDescription("YouTubeプレーヤー: "
                + (flow.ytTitle.isEmpty() ? flow.ytVideoId : flow.ytTitle));
        content.addView(frame, lp);
    }

    private void ytPlayerCommand(String function) {
        if (ytWebView == null) return;
        ytWebView.evaluateJavascript(
                "if(window." + function + ")" + function + "();", null);
    }

    /** フロー画面を閉じたら破棄して音を止める。 */
    private void destroyYtPlayer() {
        ytSyncArmed = false;
        if (ytWebView == null) {
            ytLoadedVideoId = "";
            return;
        }
        WebView web = ytWebView;
        ytWebView = null;
        ytLoadedVideoId = "";
        try {
            web.evaluateJavascript(
                    "if(window.ytPause)ytPause();", null);
            web.loadUrl("about:blank");
            if (web.getParent() instanceof ViewGroup) {
                ((ViewGroup) web.getParent()).removeView(web);
            }
            web.removeJavascriptInterface("AndroidYt");
            web.destroy();
        } catch (Exception ignored) {
            // 破棄失敗でも参照は切れている。
        }
    }

    /** ずれ補正を歌唱（とハモリ）トラックへ反映する。 */
    private void applyYtOffsetToVocal() {
        int offset = YoutubeKaraoke.vocalTrackOffsetMs(flow.ytOffsetMs);
        boolean changed = false;
        Mixer.Track vocal = flowVocalTrack();
        if (vocal != null && vocal.offsetMs != offset) {
            vocal.offsetMs = offset;
            changed = true;
        }
        for (Mixer.Track t : tracks) {
            if (TrackRole.HARMONY.equals(TrackRole.normalize(t.role))
                    && t.offsetMs != offset) {
                t.offsetMs = offset;
                changed = true;
            }
        }
        if (changed) {
            scheduleRender();
            markDirty();
        }
    }

    // ---- step 1: 録音
    private void buildFlowStepRecord(LinearLayout content) {
        boolean yt = flow.hasYoutube();
        if (yt) {
            addYtPlayer(content);
            if (!ytPlayerError.isEmpty()) {
                LinearLayout errorRow = flowRow();
                TextView error = flowGuide(ytPlayerError);
                errorRow.addView(error, flowWeightLp(44, true));
                Button choose = secondaryButton("別の動画を選ぶ");
                choose.setTextSize(13);
                choose.setSingleLine(true);
                choose.setOnClickListener(v -> {
                    flow.step = 0;
                    markDirty();
                    refreshFlowPanel();
                });
                errorRow.addView(choose, flowWeightLp(44, false));
                content.addView(errorRow);
            }
            LinearLayout transport = flowRow();
            String[][] transportButtons = {
                    {"▶ 再生", "ytPlay"},
                    {"❚❚ 一時停止", "ytPause"},
                    {"⏮ 頭出し", "ytSeekStart"}};
            for (int i = 0; i < transportButtons.length; i++) {
                final String command = transportButtons[i][1];
                Button b = secondaryButton(transportButtons[i][0]);
                b.setTextSize(13);
                b.setSingleLine(true);
                b.setOnClickListener(v -> ytPlayerCommand(command));
                transport.addView(b, flowWeightLp(40, i == 0));
            }
            content.addView(transport);
        }

        addLyricsBlock(content, "歌詞", yt ? 108 : 168);

        if (yt) {
            LinearLayout offsetRow = flowRow();
            TextView offsetTitle = flowGuide("ずれ補正");
            offsetRow.addView(offsetTitle, flowWeightLp(40, true));
            TextView offsetValue = new TextView(this);
            offsetValue.setText(YoutubeKaraoke.offsetLabel(flow.ytOffsetMs));
            offsetValue.setTextSize(13);
            offsetValue.setTextColor(theme().text);
            offsetValue.setGravity(Gravity.CENTER);
            offsetValue.setSingleLine(true);
            Button minus = secondaryButton("-50ms");
            minus.setTextSize(13);
            minus.setSingleLine(true);
            minus.setContentDescription("歌唱を50ミリ秒後ろへずらす");
            minus.setOnClickListener(v -> {
                flow.ytOffsetMs = YoutubeKaraoke.stepOffsetMs(
                        flow.ytOffsetMs, -YoutubeKaraoke.OFFSET_STEP_MS);
                offsetValue.setText(
                        YoutubeKaraoke.offsetLabel(flow.ytOffsetMs));
                applyYtOffsetToVocal();
                markDirty();
            });
            offsetRow.addView(minus, flowWeightLp(40, false));
            offsetRow.addView(offsetValue, flowWeightLp(40, false));
            Button plus = secondaryButton("+50ms");
            plus.setTextSize(13);
            plus.setSingleLine(true);
            plus.setContentDescription("歌唱を50ミリ秒前へずらす");
            plus.setOnClickListener(v -> {
                flow.ytOffsetMs = YoutubeKaraoke.stepOffsetMs(
                        flow.ytOffsetMs, YoutubeKaraoke.OFFSET_STEP_MS);
                offsetValue.setText(
                        YoutubeKaraoke.offsetLabel(flow.ytOffsetMs));
                applyYtOffsetToVocal();
                markDirty();
            });
            offsetRow.addView(plus, flowWeightLp(40, false));
            content.addView(offsetRow);
            Mixer.Track ytVocal = flowVocalTrack();
            content.addView(flowGuide(recording
                    ? "録音中です。歌声だけが録音されます"
                    : (ytVocal == null ? "まだ歌唱なし。"
                            : "歌唱あり: " + ytVocal.name + "。")
                            + "●で頭出し再生と録音が同時に始まります"));
        } else if (flow.simpleMode && flowVocalTrack() == null
                && !recording) {
            content.addView(flowGuide(
                    "●を押すと伴奏が流れます。マイク許可が出たら許可してください"));
        }
        Mixer.Track vocal = flowVocalTrack();
        LinearLayout optionRow = flowRow();
        CheckBox countInBox = new CheckBox(this);
        countInBoxRef = countInBox;
        countInBox.setText("カウントイン");
        countInBox.setSingleLine(true);
        countInBox.setChecked(countIn);
        styleToggle(countInBox);
        countInBox.setTextSize(13);
        countInBox.setOnCheckedChangeListener((b, checked) -> {
            countIn = checked;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(PREF_COUNTIN_DEFAULT, checked).apply();
            markDirty();
        });
        optionRow.addView(countInBox, flowWeightLp(48, true));
        Button finishAdjust = secondaryButton("音程・ハモリを調整");
        finishAdjust.setTextSize(13);
        finishAdjust.setSingleLine(true);
        finishAdjust.setEnabled(vocal != null && !recording);
        finishAdjust.setContentDescription(
                "音程補正とハモリの仕上げ設定を開く");
        finishAdjust.setOnClickListener(v -> {
            flow.step = 2;
            markDirty();
            refreshFlowPanel();
        });
        optionRow.addView(finishAdjust, flowWeightLp(48, false));
        content.addView(optionRow);
        content.addView(flowGuide(vocal == null
                ? "まだ歌唱なし" : "歌唱あり: " + vocal.name));

        flowRecordButton = primaryButton(recording
                ? "■ 止める" : "● 録音する");
        flowRecordButton.setTextSize(18);
        flowRecordButton.setSingleLine(true);
        flowRecordButton.setContentDescription(recording
                ? "録音を止める" : "カウントインのあと録音を開始");
        flowRecordButton.setOnClickListener(v -> {
            recordMode = 0;
            if (recordModeKeyRef != null) {
                recordModeKeyRef.setText(recordModeLabel());
            }
            if (!recording && flow.hasYoutube()) ytSyncArmed = true;
            onRecordButton();
            handler.postDelayed(this::refreshFlowPanel, 350);
        });
        LinearLayout recRow = flowRow();
        recRow.addView(flowRecordButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(yt ? 56 : 64)));
        content.addView(recRow);

        LinearLayout actions = flowRow();
        Button audition = secondaryButton(playing ? "❚❚ 止める" : "▶ 試聴");
        audition.setTextSize(13);
        audition.setSingleLine(true);
        audition.setEnabled(!tracks.isEmpty() && !recording);
        audition.setOnClickListener(v -> {
            if (yt) ytPlayerCommand("ytPause");
            onPlayButton();
            handler.postDelayed(this::refreshFlowPanel, 200);
        });
        actions.addView(audition, flowWeightLp(48, true));
        Button retake = secondaryButton("録り直し");
        retake.setTextSize(13);
        retake.setSingleLine(true);
        retake.setEnabled(vocal != null && !recording);
        retake.setContentDescription("ボーカルを消して録り直す");
        retake.setOnClickListener(v -> {
            int idx = UtaiteFlow.vocalIndex(tracks);
            if (idx >= 0) {
                deleteLane(idx);
                flow.finished = false;
                flowVocalBlobs = null;
                flowBlobsTrack = null;
                markDirty();
                refreshFlowPanel();
            }
        });
        actions.addView(retake, flowWeightLp(48, false));
        Button importVocal = secondaryButton("歌唱ファイル");
        importVocal.setTextSize(13);
        importVocal.setSingleLine(true);
        importVocal.setEnabled(tracks.size() < MAX_TRACKS && !recording);
        importVocal.setContentDescription("録音済みの歌唱ファイルを取り込む");
        importVocal.setOnClickListener(v -> {
            flowImportAccompaniment = false;
            onImportButton();
        });
        actions.addView(importVocal, flowWeightLp(48, false));
        content.addView(actions);
    }

    // ---- step 2: 仕上げ
    private void buildFlowStepFinish(LinearLayout content) {
        LinearLayout toggles = new LinearLayout(this);
        toggles.setOrientation(LinearLayout.VERTICAL);
        CheckBox pitchBox = new CheckBox(this);
        pitchBox.setText("音程を整える");
        pitchBox.setSingleLine(true);
        pitchBox.setChecked(flow.pitchOn);
        styleToggle(pitchBox);
        pitchBox.setOnCheckedChangeListener((b, checked) -> {
            flow.pitchOn = checked;
            flow.finished = false;
            markDirty();
            refreshFlowPanel();
        });
        toggles.addView(pitchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        CheckBox harmonyBox = new CheckBox(this);
        harmonyBox.setText("ハモリを足す（上と下）");
        harmonyBox.setSingleLine(true);
        harmonyBox.setChecked(flow.harmonyOn);
        styleToggle(harmonyBox);
        harmonyBox.setOnCheckedChangeListener((b, checked) -> {
            flow.harmonyOn = checked;
            flow.finished = false;
            markDirty();
        });
        toggles.addView(harmonyBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        content.addView(toggles);
        // 音程補正の強さ。
        LinearLayout strengthRow = flowRow();
        String[] strengthLabels = {"補正 弱め", "補正 標準", "補正 強め"};
        double[] strengthValues = {0.25, 0.45, 0.7};
        for (int i = 0; i < 3; i++) {
            final double value = strengthValues[i];
            Button chip = flowChip(strengthLabels[i],
                    Math.abs(flow.pitchStrength - value) < 0.01);
            chip.setEnabled(flow.pitchOn);
            chip.setOnClickListener(v -> {
                flow.pitchStrength = value;
                flow.finished = false;
                markDirty();
                refreshFlowPanel();
            });
            strengthRow.addView(chip, flowWeightLp(48, i == 0));
        }
        content.addView(strengthRow);

        flowFinishButton = primaryButton(flowFinishing
                ? "仕上げ中…" : flow.finished ? "もう一度仕上げる" : "仕上げ");
        flowFinishButton.setTextSize(18);
        flowFinishButton.setSingleLine(true);
        flowFinishButton.setEnabled(!flowFinishing && !recording
                && flowVocalTrack() != null);
        flowFinishButton.setOnClickListener(v -> runFlowFinish());
        LinearLayout finishRow = flowRow();
        finishRow.addView(flowFinishButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));
        content.addView(finishRow);

        TextView summary = new TextView(this);
        summary.setText(flowFinishSummary.isEmpty()
                ? (flowVocalTrack() == null
                        ? "先に「歌う」ステップで歌ってください"
                        : "仕上げると、ここに結果が出ます")
                : flowFinishSummary);
        summary.setTextSize(14);
        summary.setTextColor(theme().text);
        summary.setMaxLines(3);
        summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
        summary.setBackground(inputBg());
        summary.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams summaryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72));
        summaryLp.topMargin = dp(8);
        content.addView(summary, summaryLp);

        View spacer = new View(this);
        content.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actions = flowRow();
        Button audition = secondaryButton(playing ? "❚❚ 止める" : "▶ 試聴");
        audition.setTextSize(13);
        audition.setSingleLine(true);
        audition.setEnabled(!tracks.isEmpty() && !recording);
        audition.setOnClickListener(v -> {
            onPlayButton();
            handler.postDelayed(this::refreshFlowPanel, 200);
        });
        actions.addView(audition, flowWeightLp(48, true));
        Button undo = secondaryButton("仕上げを戻す");
        undo.setTextSize(13);
        undo.setSingleLine(true);
        undo.setEnabled(flowUndoSnapshot != null && !flowFinishing);
        undo.setOnClickListener(v -> undoFlowFinish());
        actions.addView(undo, flowWeightLp(48, false));
        Button detail = secondaryButton("細かく調整");
        detail.setTextSize(13);
        detail.setSingleLine(true);
        detail.setContentDescription("従来の調整・マスター画面を開く");
        detail.setOnClickListener(v -> {
            flowOpen = false;
            showDetail(1);
        });
        actions.addView(detail, flowWeightLp(48, false));
        content.addView(actions);
    }

    private void runFlowFinish() {
        runFlowFinish(null);
    }

    private void runFlowFinish(Runnable onDone) {
        if (flowFinishing || flowVocalTrack() == null) return;
        stopPlayback();
        flowFinishing = true;
        flowFinishSummary = "解析して仕上げています…";
        refreshFlowPanel();
        final UtaiteFlow.Snapshot snapshot =
                UtaiteFlow.snapshot(tracks, master, selectedTrack);
        new Thread(() -> {
            UtaiteFlow.FinishResult result;
            synchronized (tracks) {
                result = UtaiteFlow.finish(tracks, master, SAMPLE_RATE,
                        flow.pitchOn, flow.pitchStrength,
                        flow.harmonyOn, MAX_TRACKS);
            }
            handler.post(() -> {
                flowFinishing = false;
                if (result.ok) {
                    flowUndoSnapshot = snapshot;
                    flow.finished = true;
                    flowFinishSummary = result.summary
                            + "。試聴して、よければ動画へ";
                    flowVocalBlobs = result.vocalBlobs;
                    flowBlobsTrack = flowVocalTrack();
                    selectedTrack = Math.max(0,
                            Math.min(result.vocalIndex, tracks.size() - 1));
                    lastVideoUri = null;
                    lastThumbnailUri = null;
                } else {
                    flowFinishSummary = result.summary;
                }
                rebuildTrackUi();
                scheduleRender();
                markDirty();
                if (result.ok && onDone != null) {
                    onDone.run();
                } else {
                    if (!result.ok) toast(result.summary);
                    refreshFlowPanel();
                }
                updateControls();
            });
        }, "utaite-finish").start();
    }

    private void undoFlowFinish() {
        if (flowUndoSnapshot == null) return;
        stopPlayback();
        selectedTrack = UtaiteFlow.restore(
                flowUndoSnapshot, tracks, master);
        flowUndoSnapshot = null;
        flow.finished = false;
        flowFinishSummary = "仕上げ前の状態に戻しました";
        flowVocalBlobs = null;
        flowBlobsTrack = null;
        lastVideoUri = null;
        lastThumbnailUri = null;
        rebuildTrackUi();
        scheduleRender();
        markDirty();
        refreshFlowPanel();
        updateControls();
    }

    /**
     * 動画プレビュー枠。選択画面比の実寸で測るので、縦は縦に・
     * 横は横に表示領域いっぱいまで広がり、両脇に黒帯が出ない。
     * 余った場所はパネルの地色のまま（黒い箱に見せない）。
     */
    private View flowPreviewContainer(String description) {
        final int[] size = flowVideoSize();
        FrameLayout frame = new FrameLayout(this);
        flowPreviewView = new ImageView(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int boxW = MeasureSpec.getSize(widthSpec);
                int boxH = MeasureSpec.getSize(heightSpec);
                int[] fit = UtaiteFlow.previewFit(boxW, boxH,
                        size[0], size[1]);
                setMeasuredDimension(fit[0], fit[1]);
            }
        };
        flowPreviewView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        flowPreviewView.setContentDescription(description);
        frame.addView(flowPreviewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return frame;
    }

    /**
     * スタイル選択は名前ではなく見た目で選ぶ: 6スタイルの
     * ミニプレビューを並べ、タップで選ぶ（両モード共通）。
     */
    private View flowStyleGrid() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        VideoScene.Scene scene = buildFlowScene();
        double duration = Math.max(0.1,
                timelineFrames() / (double) SAMPLE_RATE);
        double time = flowPreviewTime(duration);
        int[] size = flowVideoSize();
        int thumbW = 216;
        int thumbH = Math.max(72, Math.min(384,
                thumbW * size[1] / size[0]));
        String originalStyle = scene.styleId;
        int styleRows = (UtaiteFlow.STYLE_IDS.length + 2) / 3;
        for (int rowIdx = 0; rowIdx < styleRows; rowIdx++) {
            LinearLayout row = flowRow();
            for (int col = 0; col < 3; col++) {
                int i = rowIdx * 3 + col;
                if (i >= UtaiteFlow.STYLE_IDS.length) {
                    View spacer = new View(this);
                    row.addView(spacer, flowWeightLp(68, col == 0));
                    continue;
                }
                final String id = UtaiteFlow.STYLE_IDS[i];
                boolean selected = id.equals(flow.styleId);
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(dp(4), dp(4), dp(4), dp(2));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(theme().surface);
                bg.setCornerRadius(dp(4));
                bg.setStroke(dp(selected ? 3 : 1),
                        selected ? theme().accent : theme().hairline);
                cell.setBackground(bg);
                cell.setClickable(true);
                cell.setContentDescription("スタイル "
                        + UtaiteFlow.STYLE_LABELS[i]
                        + (selected ? "（選択中）" : ""));
                cell.setOnClickListener(v -> {
                    flow.styleId = id;
                    videoStyle = id;
                    markDirty();
                    refreshFlowPanel();
                });
                scene.styleId = id;
                ImageView thumb = new ImageView(this);
                thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                thumb.setImageBitmap(VideoScene.render(scene, thumbW,
                        thumbH, time, duration, false));
                cell.addView(thumb, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
                TextView label = new TextView(this);
                label.setText(UtaiteFlow.STYLE_LABELS[i]);
                label.setTextSize(12);
                label.setSingleLine(true);
                label.setGravity(Gravity.CENTER);
                label.setTextColor(theme().text);
                label.setTypeface(selected
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                cell.addView(label, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(20)));
                row.addView(cell, flowWeightLp(68, col == 0));
            }
            grid.addView(row);
        }
        scene.styleId = originalStyle;
        return grid;
    }

    private LinearLayout flowAspectRow() {
        LinearLayout aspectRow = flowRow();
        int[] aspectIds = {100, 101, 102};
        String[] aspectLabels = {"9:16 縦", "1:1 正方形", "16:9 横"};
        for (int i = 0; i < 3; i++) {
            final int id = aspectIds[i];
            Button chip = flowChip(aspectLabels[i], aspectId == id);
            chip.setOnClickListener(v -> {
                aspectId = id;
                markDirty();
                refreshFlowPanel();
            });
            aspectRow.addView(chip, flowWeightLp(48, i == 0));
        }
        return aspectRow;
    }

    /** 書き出しボタン＋進捗（両モード共通の主要操作）。 */
    private void addFlowExportControls(LinearLayout content) {
        flowExportProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        flowExportProgress.setMax(1000);
        flowExportProgress.setProgressDrawable(grooveBg(theme().text, dp(6)));
        flowExportProgress.setVisibility(exporting
                ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        progressLp.topMargin = dp(6);
        content.addView(flowExportProgress, progressLp);

        flowExportButton = primaryButton(exporting
                ? "書き出し中…（タップで中止）" : "この見た目で動画を書き出す");
        flowExportButton.setTextSize(16);
        flowExportButton.setSingleLine(true);
        flowExportButton.setEnabled(!tracks.isEmpty() && !recording);
        flowExportButton.setOnClickListener(v -> {
            if (exporting) {
                exportCancelled.set(true);
            } else {
                onExportVideoButton();
                handler.postDelayed(this::refreshFlowPanel, 250);
            }
        });
        LinearLayout exportRow = flowRow();
        exportRow.addView(flowExportButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));
        content.addView(exportRow);
        if (exporting) {
            content.addView(flowGuide(
                    "書き出し中はこの画面を閉じないでください"));
        }
    }

    // ---- step 3: 動画
    private void buildFlowStepVideo(LinearLayout content) {
        content.addView(flowPreviewContainer("動画プレビュー（"
                + UtaiteFlow.styleLabel(flow.styleId) + "）"),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        updateFlowPreview();

        if (flowVideoPage == 0) {
            // 見た目を選んで、そのまま書き出すのが通常導線。
            content.addView(flowStyleGrid());
            LinearLayout aspectRow = flowAspectRow();
            Button character = secondaryButton(flow.hasCharacter()
                    ? "立ち絵あり" : "立ち絵を選ぶ");
            character.setTextSize(13);
            character.setSingleLine(true);
            character.setOnClickListener(v -> {
                flowCharacterMode = true;
                refreshFlowPanel();
            });
            aspectRow.addView(character, flowWeightLp(48, false));
            content.addView(aspectRow);
            addFlowExportControls(content);
            LinearLayout detailRow = flowRow();
            Button detail = secondaryButton("くわしく（背景・字幕ずれ）");
            detail.setTextSize(13);
            detail.setSingleLine(true);
            detail.setOnClickListener(v -> {
                flowVideoPage = 1;
                refreshFlowPanel();
            });
            detailRow.addView(detail, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
            content.addView(detailRow);
            return;
        }

        LinearLayout optionRow = flowRow();
        Button bg = secondaryButton("image".equals(flow.bgMode)
                ? "背景: 画像" : "背景: テーマ");
        bg.setTextSize(13);
        bg.setSingleLine(true);
        bg.setOnClickListener(v -> {
            flowCharacterMode = true;
            refreshFlowPanel();
        });
        optionRow.addView(bg, flowWeightLp(48, true));
        Button subMinus = secondaryButton("字幕−");
        subMinus.setTextSize(13);
        subMinus.setSingleLine(true);
        subMinus.setContentDescription("字幕を0.5秒早める");
        subMinus.setOnClickListener(v -> {
            flow.subtitleOffsetSec = Math.max(-10,
                    flow.subtitleOffsetSec - 0.5);
            markDirty();
            refreshFlowPanel();
        });
        optionRow.addView(subMinus, flowWeightLp(48, false));
        Button subPlus = secondaryButton("字幕＋");
        subPlus.setTextSize(13);
        subPlus.setSingleLine(true);
        subPlus.setContentDescription("字幕を0.5秒遅らせる");
        subPlus.setOnClickListener(v -> {
            flow.subtitleOffsetSec = Math.min(10,
                    flow.subtitleOffsetSec + 0.5);
            markDirty();
            refreshFlowPanel();
        });
        optionRow.addView(subPlus, flowWeightLp(48, false));
        content.addView(optionRow);
        content.addView(flowGuide("字幕ずれ "
                + String.format(Locale.US, "%+.1f秒", flow.subtitleOffsetSec)
                + "（同期歌詞があればそのタイミングに足します）"));
        CheckBox bgEffectBox = new CheckBox(this);
        bgEffectBoxRef = bgEffectBox;
        bgEffectBox.setText("背景エフェクト");
        bgEffectBox.setSingleLine(true);
        bgEffectBox.setChecked(bgEffect);
        styleToggle(bgEffectBox);
        bgEffectBox.setOnCheckedChangeListener((b, checked) -> {
            bgEffect = checked;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(PREF_BG_EFFECT, checked).apply();
            markDirty();
            updateFlowPreview();
        });
        content.addView(bgEffectBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        addFlowExportControls(content);
        LinearLayout auditionRow = flowRow();
        Button audition = secondaryButton("▶ 試聴しながら口パク確認");
        audition.setTextSize(13);
        audition.setSingleLine(true);
        audition.setEnabled(!tracks.isEmpty());
        audition.setOnClickListener(v -> onPlayButton());
        auditionRow.addView(audition, flowWeightLp(48, true));
        Button backToLook = secondaryButton("見た目へ戻る");
        backToLook.setTextSize(13);
        backToLook.setSingleLine(true);
        backToLook.setOnClickListener(v -> {
            flowVideoPage = 0;
            refreshFlowPanel();
        });
        auditionRow.addView(backToLook, flowWeightLp(48, false));
        content.addView(auditionRow);
    }

    // ---- step 4: 投稿
    private void buildFlowStepPost(LinearLayout content) {
        content.addView(flowPreviewContainer("サムネイルプレビュー"),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        updateFlowPreview();

        if (flowPostDraft == null) {
            flowPostDraft = UtaiteFlow.postText(titleText, flow);
        }
        LinearLayout postHead = flowRow();
        postHead.addView(sectionLabel("投稿文"),
                flowWeightLp(48, true));
        Button postExpand = secondaryButton("大きく編集");
        postExpand.setTextSize(13);
        postExpand.setSingleLine(true);
        postExpand.setContentDescription("投稿文を全画面で編集する");
        postExpand.setOnClickListener(v -> {
            textEditorKind = 2;
            refreshFlowPanel();
        });
        LinearLayout.LayoutParams postExpandLp =
                new LinearLayout.LayoutParams(dp(118), dp(48));
        postExpandLp.leftMargin = dp(6);
        postHead.addView(postExpand, postExpandLp);
        content.addView(postHead);
        EditText post = flowTextInput("投稿文", flowPostDraft, true);
        post.setTag("flow-post-text");
        post.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                                                    int a, int b,
                                                    int c) {}
            @Override public void onTextChanged(CharSequence s, int a,
                                                int b, int c) {
                flowPostDraft = s.toString();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams postLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150));
        postLp.topMargin = dp(6);
        content.addView(post, postLp);

        LinearLayout row1 = flowRow();
        Button copy = secondaryButton("投稿文をコピー");
        copy.setTextSize(13);
        copy.setSingleLine(true);
        copy.setOnClickListener(v -> copyToClipboard("投稿文",
                post.getText().toString()));
        row1.addView(copy, flowWeightLp(52, true));
        Button thumb = secondaryButton("サムネイル保存");
        thumb.setTextSize(13);
        thumb.setSingleLine(true);
        thumb.setOnClickListener(v -> saveFlowThumbnail(true));
        row1.addView(thumb, flowWeightLp(52, false));
        content.addView(row1);

        Button shareAll = primaryButton(lastVideoUri == null
                ? "先に動画を書き出す" : "動画＋サムネ＋投稿文を共有");
        shareAll.setTextSize(16);
        shareAll.setSingleLine(true);
        shareAll.setOnClickListener(v -> {
            if (lastVideoUri == null) {
                flow.step = 3;
                refreshFlowPanel();
            } else {
                shareFlowBundle(post.getText().toString());
            }
        });
        LinearLayout shareRow = flowRow();
        shareRow.addView(shareAll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));
        content.addView(shareRow);
        if (flow.hasYoutube()) {
            TextView ytNote = new TextView(this);
            ytNote.setText("YouTubeの伴奏は書き出しに含まれていません。"
                    + "伴奏入りにするには、許諾音源ファイルを"
                    + "伴奏ステップで取り込んでください");
            ytNote.setTextSize(12);
            ytNote.setTextColor(theme().muted);
            ytNote.setMaxLines(2);
            ytNote.setPadding(0, dp(6), 0, 0);
            content.addView(ytNote);
        }
        if (!flow.lyrics.trim().isEmpty()) {
            TextView lyricsNote = new TextView(this);
            lyricsNote.setText("字幕の歌詞の著作権は各権利者に帰属します。"
                    + "投稿先のルールを確認してください");
            lyricsNote.setTextSize(12);
            lyricsNote.setTextColor(theme().muted);
            lyricsNote.setMaxLines(2);
            lyricsNote.setPadding(0, dp(6), 0, 0);
            content.addView(lyricsNote);
        }
        content.addView(flowGuide(
                "共有先アプリで投稿文を貼り付けて投稿してください"));
    }

    // ---- 立ち絵・背景設定
    private View buildFlowCharacterPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.addView(flowPreviewContainer("立ち絵プレビュー"),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        attachCharacterTouch();
        updateFlowPreview();

        LinearLayout pickRow = flowRow();
        Button pick = primaryButton(flow.hasCharacter()
                ? "立ち絵を取り替え" : "立ち絵画像を選ぶ");
        pick.setTextSize(13);
        pick.setSingleLine(true);
        pick.setOnClickListener(v -> pickFlowImage(REQ_FLOW_CHARACTER));
        pickRow.addView(pick, flowWeightLp(48, true));
        Button demoChar = secondaryButton("デモ画像");
        demoChar.setTextSize(13);
        demoChar.setSingleLine(true);
        demoChar.setOnClickListener(v -> setFlowDemoCharacter());
        pickRow.addView(demoChar, flowWeightLp(48, false));
        Button none = secondaryButton(flow.characterOn
                ? "なしにする" : "使う");
        none.setTextSize(13);
        none.setSingleLine(true);
        none.setOnClickListener(v -> {
            flow.characterOn = !flow.characterOn;
            markDirty();
            refreshFlowPanel();
        });
        pickRow.addView(none, flowWeightLp(48, false));
        page.addView(pickRow);

        LinearLayout bgRow = flowRow();
        Button bgRemove = secondaryButton(characterBgRemoved
                ? "背景透過済み" : "背景を透過する");
        bgRemove.setTextSize(13);
        bgRemove.setSingleLine(true);
        bgRemove.setEnabled(flowCharacterBitmap != null
                && !characterBgRemoved);
        bgRemove.setContentDescription(
                "単色の背景を透過にする（四隅の色が背景）");
        bgRemove.setOnClickListener(v -> removeCharacterBackground());
        bgRow.addView(bgRemove, flowWeightLp(48, true));
        Button bgCompare = secondaryButton(characterShowOriginal
                ? "透過後を見る" : "元画像を見る");
        bgCompare.setTextSize(13);
        bgCompare.setSingleLine(true);
        bgCompare.setEnabled(characterBgRemoved
                && flowCharacterOriginal != null);
        bgCompare.setOnClickListener(v -> {
            characterShowOriginal = !characterShowOriginal;
            refreshFlowPanel();
        });
        if (characterBgRemoved) {
            bgRow.addView(bgCompare, flowWeightLp(48, false));
        }
        Button bgUndo = secondaryButton("透過を戻す");
        bgUndo.setTextSize(13);
        bgUndo.setSingleLine(true);
        bgUndo.setEnabled(characterBgRemoved
                && flowCharacterOriginal != null);
        bgUndo.setOnClickListener(v -> {
            flowCharacterBitmap = flowCharacterOriginal;
            characterBgRemoved = false;
            characterShowOriginal = false;
            flowImagesDirty = true;
            lastThumbnailUri = null;
            markDirty();
            saveCurrentProjectAsync(true, null);
            refreshFlowPanel();
            toast("背景透過を戻しました");
        });
        if (characterBgRemoved) {
            bgRow.addView(bgUndo, flowWeightLp(48, false));
        }
        page.addView(bgRow);
        page.addView(flowGuide(
                "プレビューをドラッグで移動、ピンチで大きさ変更"));

        LinearLayout mouthRow = flowRow();
        Button mouth = secondaryButton("口差分＋"
                + flowMouthBitmaps.size() + "/4");
        mouth.setTextSize(12);
        mouth.setSingleLine(true);
        mouth.setEnabled(flowMouthBitmaps.size() < 4);
        mouth.setContentDescription("口の開き具合の差分画像を閉じた順に追加");
        mouth.setOnClickListener(v -> pickFlowImage(REQ_FLOW_MOUTH));
        mouthRow.addView(mouth, flowWeightLp(48, true));
        Button mouthClear = secondaryButton("口差分消去");
        mouthClear.setTextSize(12);
        mouthClear.setSingleLine(true);
        mouthClear.setEnabled(!flowMouthBitmaps.isEmpty());
        mouthClear.setOnClickListener(v -> {
            flowMouthBitmaps.clear();
            flow.mouthFiles.clear();
            flowImagesDirty = true;
            markDirty();
            refreshFlowPanel();
        });
        mouthRow.addView(mouthClear, flowWeightLp(48, false));
        Button bgPick = secondaryButton("背景画像");
        bgPick.setTextSize(12);
        bgPick.setSingleLine(true);
        bgPick.setOnClickListener(v -> pickFlowImage(REQ_FLOW_BG_IMAGE));
        mouthRow.addView(bgPick, flowWeightLp(48, false));
        Button bgTheme = secondaryButton("image".equals(flow.bgMode)
                ? "背景: 画像" : "背景: テーマ");
        bgTheme.setTextSize(12);
        bgTheme.setSingleLine(true);
        bgTheme.setOnClickListener(v -> {
            flow.bgMode = "image".equals(flow.bgMode) ? "theme" : "image";
            if ("image".equals(flow.bgMode) && flowBgBitmap == null) {
                pickFlowImage(REQ_FLOW_BG_IMAGE);
            }
            markDirty();
            refreshFlowPanel();
        });
        mouthRow.addView(bgTheme, flowWeightLp(48, false));
        page.addView(mouthRow);

        LinearLayout cycleRow = flowRow();
        String[] posIds = {"center", "left", "right", "bottom"};
        String[] posLabels = {"中央", "左", "右", "下寄せ"};
        int posIdx = Math.max(0, java.util.Arrays.asList(posIds)
                .indexOf(flow.characterPosition));
        Button posCycle = secondaryButton("位置: " + posLabels[posIdx]);
        posCycle.setTextSize(13);
        posCycle.setSingleLine(true);
        posCycle.setContentDescription("立ち絵の位置を切り替え");
        posCycle.setOnClickListener(v -> {
            flow.characterPosition = posIds[(posIdx + 1) % posIds.length];
            markDirty();
            refreshFlowPanel();
        });
        cycleRow.addView(posCycle, flowWeightLp(48, true));
        String[] maskIds = {"none", "circle", "rect"};
        String[] maskLabels = {"透過そのまま", "円形", "矩形"};
        int maskIdx = Math.max(0, java.util.Arrays.asList(maskIds)
                .indexOf(flow.characterMask));
        Button maskCycle = secondaryButton("マスク: " + maskLabels[maskIdx]);
        maskCycle.setTextSize(13);
        maskCycle.setSingleLine(true);
        maskCycle.setContentDescription("立ち絵のマスクを切り替え（透過でない画像向け）");
        maskCycle.setOnClickListener(v -> {
            flow.characterMask = maskIds[(maskIdx + 1) % maskIds.length];
            markDirty();
            refreshFlowPanel();
        });
        cycleRow.addView(maskCycle, flowWeightLp(48, false));
        page.addView(cycleRow);

        page.addView(sliderRow("立ち絵の大きさ", 40, 160,
                (int) Math.round(flow.characterScale * 100),
                v -> v + "%",
                v -> {
                    flow.characterScale = v / 100.0;
                    markDirty();
                    updateFlowPreview();
                }));

        LinearLayout toggleRow1 = flowRow();
        toggleRow1.addView(flowToggleChip("影", flow.characterShadow,
                () -> flow.characterShadow = !flow.characterShadow),
                flowWeightLp(48, true));
        toggleRow1.addView(flowToggleChip("縁取り", flow.characterOutline,
                () -> flow.characterOutline = !flow.characterOutline),
                flowWeightLp(48, false));
        toggleRow1.addView(flowToggleChip("口パク", flow.lipSyncOn,
                () -> flow.lipSyncOn = !flow.lipSyncOn),
                flowWeightLp(48, false));
        toggleRow1.addView(flowToggleChip("揺れ", flow.swayOn,
                () -> flow.swayOn = !flow.swayOn),
                flowWeightLp(48, false));
        page.addView(toggleRow1);
        page.addView(flowGuide(
                "動きは歌唱音量に連動します。無音では動きません"));
        return page;
    }


    /**
     * 立ち絵プレビューの直接操作: 1本指ドラッグで移動、
     * 2本指ピンチで大きさ変更。はみ出しは枠の外へ出ることで
     * 分かる（オフセットは±0.5までに制限）。
     */
    private void attachCharacterTouch() {
        if (flowPreviewView == null) return;
        final float[] last = new float[2];
        final float[] pinchDist = {0f};
        flowPreviewView.setOnTouchListener((v, event) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    last[0] = event.getX();
                    last[1] = event.getY();
                    pinchDist[0] = 0f;
                    return true;
                case android.view.MotionEvent.ACTION_POINTER_DOWN:
                    if (event.getPointerCount() >= 2) {
                        pinchDist[0] = touchDistance(event);
                    }
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() >= 2
                            && pinchDist[0] > 0) {
                        float dist = touchDistance(event);
                        if (dist > 0) {
                            double scale = flow.characterScale
                                    * dist / pinchDist[0];
                            flow.characterScale = Math.max(0.4,
                                    Math.min(1.6, scale));
                            pinchDist[0] = dist;
                        }
                    } else if (event.getPointerCount() == 1) {
                        float dx = event.getX() - last[0];
                        float dy = event.getY() - last[1];
                        last[0] = event.getX();
                        last[1] = event.getY();
                        if (v.getWidth() > 0 && v.getHeight() > 0) {
                            flow.characterOffsetX = Math.max(-0.5,
                                    Math.min(0.5,
                                            flow.characterOffsetX
                                                    + dx / v.getWidth()));
                            flow.characterOffsetY = Math.max(-0.5,
                                    Math.min(0.5,
                                            flow.characterOffsetY
                                                    + dy / v.getHeight()));
                        }
                    }
                    updateFlowPreview();
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    markDirty();
                    refreshFlowPanel();
                    return true;
                default:
                    return true;
            }
        });
    }

    private static float touchDistance(
            android.view.MotionEvent event) {
        float dx = event.getX(0) - event.getX(1);
        float dy = event.getY(0) - event.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    private Button flowToggleChip(String label, boolean on, Runnable toggle) {
        Button chip = flowChip(label + (on ? " ON" : " OFF"), on);
        chip.setContentDescription(label + (on ? "オン" : "オフ"));
        chip.setOnClickListener(v -> {
            toggle.run();
            markDirty();
            refreshFlowPanel();
        });
        return chip;
    }


    /**
     * 背景透過: 四隅の色を背景色として、端からつながる近い色を
     * flood fill で透明化する。単色背景（白背景のイラスト等）が
     * 前提で、複雑な背景の切り抜きはできない。境界は色距離で
     * フェザーし、元画像は比較・復元用に保持する。
     */
    private void removeCharacterBackground() {
        Bitmap src = flowCharacterBitmap;
        if (src == null) return;
        new Thread(() -> {
            Bitmap out = cutOutBackground(src);
            handler.post(() -> {
                if (out == null) {
                    toast("背景を透過できませんでした。"
                            + "単色背景の画像で試してください");
                    return;
                }
                flowCharacterOriginal = src;
                flowCharacterBitmap = out;
                characterBgRemoved = true;
                characterShowOriginal = false;
                flow.characterMask = "none";
                flowImagesDirty = true;
                lastThumbnailUri = null;
                markDirty();
                saveCurrentProjectAsync(true, null);
                refreshFlowPanel();
                toast("背景を透過しました。"
                        + "「元画像を見る」で見比べられます");
            });
        }, "bg-remove").start();
    }

    private static Bitmap cutOutBackground(Bitmap src) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w < 4 || h < 4) return null;
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        // 背景色は四隅の平均。既に透過が多い画像はそのまま返す。
        int[] corners = {px[0], px[w - 1], px[(h - 1) * w],
                px[h * w - 1]};
        int transparent = 0;
        for (int c : corners) {
            if (Color.alpha(c) < 16) transparent++;
        }
        if (transparent >= 3) return null;
        int br = 0, bg = 0, bb = 0, bn = 0;
        for (int c : corners) {
            if (Color.alpha(c) < 16) continue;
            br += Color.red(c); bg += Color.green(c);
            bb += Color.blue(c); bn++;
        }
        if (bn == 0) return null;
        br /= bn; bg /= bn; bb /= bn;
        final double hard = 42.0;   // これ以下は完全透明
        final double soft = 110.0;  // これ以上は不透明、間はフェザー
        boolean[] visited = new boolean[w * h];
        int[] queue = new int[w * h];
        int head = 0, tail = 0;
        int[][] seeds = {{0, 0}, {w - 1, 0}, {0, h - 1}, {w - 1, h - 1}};
        for (int[] seed : seeds) {
            int idx = seed[1] * w + seed[0];
            if (!visited[idx]) { visited[idx] = true; queue[tail++] = idx; }
        }
        int removed = 0;
        while (head < tail) {
            int idx = queue[head++];
            int c = px[idx];
            double dist = colorDistance(c, br, bg, bb);
            if (dist >= soft && Color.alpha(c) >= 16) continue;
            int alpha = Color.alpha(c);
            if (dist <= hard) {
                alpha = 0;
            } else {
                double f = (dist - hard) / (soft - hard);
                alpha = (int) Math.round(alpha * f);
            }
            px[idx] = Color.argb(alpha, Color.red(c),
                    Color.green(c), Color.blue(c));
            removed++;
            int x = idx % w;
            int y = idx / w;
            if (x > 0 && !visited[idx - 1]) {
                visited[idx - 1] = true; queue[tail++] = idx - 1;
            }
            if (x < w - 1 && !visited[idx + 1]) {
                visited[idx + 1] = true; queue[tail++] = idx + 1;
            }
            if (y > 0 && !visited[idx - w]) {
                visited[idx - w] = true; queue[tail++] = idx - w;
            }
            if (y < h - 1 && !visited[idx + w]) {
                visited[idx + w] = true; queue[tail++] = idx + w;
            }
        }
        // 背景がほぼ無い（被写体が全面）場合は失敗として戻す。
        if (removed < w * h / 100) return null;
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    private static double colorDistance(int c, int r, int g, int b) {
        double dr = Color.red(c) - r;
        double dg = Color.green(c) - g;
        double db = Color.blue(c) - b;
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private void pickFlowImage(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, requestCode);
    }

    /** 画像を取り込み、プロジェクト内ファイルとして保存対象にする。 */
    private void onFlowImagePicked(int requestCode, Uri uri) {
        new Thread(() -> {
            try {
                Bitmap bmp = decodeImageDownscaled(uri, 1600);
                if (bmp == null) throw new IOException("画像を読めませんでした");
                handler.post(() -> {
                    if (requestCode == REQ_FLOW_CHARACTER) {
                        flowCharacterBitmap = bmp;
                        flowCharacterOriginal = null;
                        characterBgRemoved = false;
                        characterShowOriginal = false;
                        flow.characterFile = "character.png";
                        flow.characterOn = true;
                    } else if (requestCode == REQ_FLOW_MOUTH) {
                        if (flowMouthBitmaps.size() < 4) {
                            flowMouthBitmaps.add(bmp);
                            flow.mouthFiles.add("mouth_"
                                    + flowMouthBitmaps.size() + ".png");
                        }
                    } else {
                        flowBgBitmap = bmp;
                        flow.bgImageFile = "background.png";
                        flow.bgMode = "image";
                    }
                    flowImagesDirty = true;
                    lastThumbnailUri = null;
                    markDirty();
                    saveCurrentProjectAsync(true, null);
                    refreshFlowPanel();
                });
            } catch (Exception e) {
                handler.post(() -> toast("画像取り込み失敗: "
                        + e.getMessage()));
            }
        }, "flow-image").start();
    }

    private Bitmap decodeImageDownscaled(Uri uri, int maxSide)
            throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (java.io.InputStream in =
                     getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample
                > maxSide) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (java.io.InputStream in =
                     getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            return BitmapFactory.decodeStream(in, null, opts);
        }
    }

    private Bitmap decodeImageFile(File file, int maxSide) {
        if (file == null || !file.isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample
                > maxSide) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    }

    /** デモ画像（音量差分3枚付き）を生成して設定する。 */
    private void setFlowDemoCharacter() {
        flowMouthBitmaps.clear();
        flow.mouthFiles.clear();
        for (int mouth = 0; mouth < 3; mouth++) {
            flowMouthBitmaps.add(drawDemoCharacter(mouth));
            flow.mouthFiles.add("mouth_" + (mouth + 1) + ".png");
        }
        flowCharacterBitmap = flowMouthBitmaps.get(0);
        flowCharacterOriginal = null;
        characterBgRemoved = false;
        characterShowOriginal = false;
        flow.characterFile = "character.png";
        flow.characterOn = true;
        flow.characterMask = "none";
        flowImagesDirty = true;
        lastThumbnailUri = null;
        markDirty();
        saveCurrentProjectAsync(true, null);
        refreshFlowPanel();
        toast("デモ画像を設定しました");
    }

    /**
     * デモ画像: 人物ではなくコンデンサーマイクの汎用モチーフ。
     * level（0..2）は音量差分で、波形リングと発光の大きさが変わる。
     */
    private Bitmap drawDemoCharacter(int level) {
        int w = 720;
        int h = 1080;
        float cx = w / 2f;
        float cy = 340f;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int accent = theme().accent;

        // 発光（音量で大きく濃くなる）
        float glowR = 150f + level * 55f;
        paint.setColor(Color.argb(16 + level * 20,
                Color.red(accent), Color.green(accent), Color.blue(accent)));
        canvas.drawCircle(cx, cy, glowR, paint);

        // 波形リング（音量で半径・バーの長さ・濃さが増す）
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(9f);
        paint.setColor(Color.argb(90 + level * 70,
                Color.red(accent), Color.green(accent), Color.blue(accent)));
        float ringBase = 190f + level * 32f;
        for (int i = 0; i < 48; i++) {
            double angle = Math.toRadians(i * 7.5);
            double pattern = 0.5 + 0.5 * Math.sin(i * 2.7)
                    + 0.3 * Math.sin(i * 0.9);
            float barLen = 10f + level * 10f
                    + (float) pattern * (8f + level * 10f);
            canvas.drawLine(
                    cx + (float) Math.cos(angle) * ringBase,
                    cy + (float) Math.sin(angle) * ringBase,
                    cx + (float) Math.cos(angle) * (ringBase + barLen),
                    cy + (float) Math.sin(angle) * (ringBase + barLen),
                    paint);
        }
        if (level == 2) {
            paint.setStrokeWidth(4f);
            paint.setColor(Color.argb(70,
                    Color.red(accent), Color.green(accent),
                    Color.blue(accent)));
            float outerR = ringBase + 52f;
            canvas.drawCircle(cx, cy, outerR, paint);
        }
        paint.setStyle(Paint.Style.FILL);

        // 音符（左右上、ニュートラルグレー）
        paint.setColor(Color.rgb(200, 200, 205));
        float[][] notes = {{95f, 150f, 1.0f}, {625f, 120f, 0.8f}};
        for (float[] note : notes) {
            float nx = note[0];
            float ny = note[1];
            float ns = note[2];
            canvas.drawOval(new android.graphics.RectF(
                    nx - 26f * ns, ny - 16f * ns,
                    nx + 26f * ns, ny + 16f * ns), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(9f * ns);
            canvas.drawLine(nx + 24f * ns, ny - 4f * ns,
                    nx + 24f * ns, ny - 92f * ns, paint);
            paint.setStyle(Paint.Style.FILL);
            android.graphics.Path flag = new android.graphics.Path();
            flag.moveTo(nx + 24f * ns, ny - 92f * ns);
            flag.lineTo(nx + 62f * ns, ny - 72f * ns);
            flag.lineTo(nx + 24f * ns, ny - 48f * ns);
            flag.close();
            canvas.drawPath(flag, paint);
        }

        // スタンド
        paint.setColor(Color.rgb(70, 70, 78));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(26f);
        canvas.drawLine(cx, 700f, cx, 960f, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(40, 40, 46));
        canvas.drawOval(new android.graphics.RectF(
                cx - 170f, 940f, cx + 170f, 1000f), paint);
        paint.setColor(Color.rgb(58, 58, 66));
        canvas.drawOval(new android.graphics.RectF(
                cx - 170f, 940f, cx + 170f, 985f), paint);

        // ショックマウント外輪
        paint.setColor(Color.rgb(90, 90, 100));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(16f);
        canvas.drawOval(new android.graphics.RectF(
                cx - 165f, 430f, cx + 165f, 720f), paint);
        paint.setStyle(Paint.Style.FILL);

        // マイク本体
        paint.setColor(Color.rgb(42, 42, 48));
        canvas.drawRoundRect(new android.graphics.RectF(
                        cx - 95f, 170f, cx + 95f, 660f),
                90f, 90f, paint);
        // グリル
        paint.setColor(Color.rgb(66, 66, 74));
        canvas.drawRoundRect(new android.graphics.RectF(
                        cx - 95f, 170f, cx + 95f, 430f),
                90f, 90f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(5f);
        paint.setColor(Color.rgb(120, 120, 130));
        for (int yy = 205; yy <= 425; yy += 26) {
            canvas.drawLine(cx - 82f, yy, cx + 82f, yy, paint);
        }
        paint.setStrokeWidth(4f);
        paint.setColor(Color.argb(160, 100, 100, 110));
        for (int xx = -60; xx <= 60; xx += 30) {
            canvas.drawLine(cx + xx, 185f, cx + xx, 420f, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        // アクセント帯とLED（テーマaccentはここだけ）
        paint.setColor(accent);
        canvas.drawRect(cx - 95f, 430f, cx + 95f, 452f, paint);
        canvas.drawCircle(cx, 516f, 11f, paint);
        paint.setColor(Color.rgb(140, 140, 150));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(5f);
        canvas.drawRoundRect(new android.graphics.RectF(
                        cx - 45f, 555f, cx + 45f, 600f),
                12f, 12f, paint);

        // ショックマウントの弾性バンド（本体の手前）
        paint.setColor(Color.rgb(150, 150, 160));
        paint.setStrokeWidth(7f);
        float[][] bands = {
                {-150f, 480f, -95f, 540f}, {150f, 480f, 95f, 540f},
                {-150f, 670f, -95f, 610f}, {150f, 670f, 95f, 610f}};
        for (float[] band : bands) {
            canvas.drawLine(cx + band[0], band[1],
                    cx + band[2], band[3], paint);
        }

        // ポップガード（左下、グースネック付き）
        float px = 190f;
        float py = 600f;
        float pr = 105f;
        paint.setColor(Color.rgb(80, 80, 90));
        paint.setStrokeWidth(12f);
        android.graphics.Path neck = new android.graphics.Path();
        neck.moveTo(255f, 680f);
        neck.lineTo(300f, 800f);
        neck.lineTo(cx, 860f);
        canvas.drawPath(neck, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(26, 255, 255, 255));
        canvas.drawCircle(px, py, pr, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);
        paint.setColor(Color.argb(70, 200, 200, 205));
        for (int off = -75; off <= 75; off += 25) {
            float chord = (float) Math.sqrt(
                    Math.max(0f, pr * pr - off * off)) - 8f;
            canvas.drawLine(px + off, py - chord,
                    px + off, py + chord, paint);
            canvas.drawLine(px - chord, py + off,
                    px + chord, py + off, paint);
        }
        paint.setStrokeWidth(14f);
        paint.setColor(Color.rgb(30, 30, 34));
        canvas.drawCircle(px, py, pr, paint);
        paint.setStyle(Paint.Style.FILL);
        return bmp;
    }

    /** デモ曲（伴奏＋ボーカル＋歌詞）でフローをすぐ試せるようにする。 */
    private void addFlowDemo() {
        if (!tracks.isEmpty()) {
            toast("既にトラックがあります。新規プロジェクトで試せます");
            return;
        }
        int[] notes = {60, 64, 67, 64, 69, 67, 64, 62,
                60, 62, 64, 65, 67, 69, 67, 64};
        int[] detune = {35, -42, 28, 12, -38, 45, -20, 30,
                -15, 40, -35, 22, -48, 18, 38, -28};
        double noteSec = 1.1;
        double gapSec = 0.18;
        int total = (int) ((noteSec + gapSec) * notes.length * SAMPLE_RATE);
        short[] vocal = new short[total];
        short[] backing = new short[total];
        int[][] chords = {{48, 52, 55}, {45, 48, 52},
                {41, 45, 48}, {43, 47, 50}};
        for (int n = 0; n < notes.length; n++) {
            double freq = MusicTheory.midiToFreq(
                    notes[n] + detune[n] / 100.0);
            int start = (int) (n * (noteSec + gapSec) * SAMPLE_RATE);
            int len = (int) (noteSec * SAMPLE_RATE);
            double phase = 0;
            for (int i = 0; i < len && start + i < total; i++) {
                double tt = i / (double) SAMPLE_RATE;
                double vib = 1.0 + 0.006 * Math.sin(2 * Math.PI * 5.2 * tt)
                        * Math.min(1, tt / 0.25);
                phase += 2 * Math.PI * freq * vib / SAMPLE_RATE;
                double env = Math.min(1, tt / 0.06)
                        * Math.min(1, (noteSec - tt) / 0.12);
                double v = Math.sin(phase) * 0.62
                        + Math.sin(phase * 2) * 0.24
                        + Math.sin(phase * 3) * 0.10;
                vocal[start + i] = (short) Math.round(
                        Math.max(-1, Math.min(1, v * env)) * 20000);
            }
            int[] chord = chords[(n / 4) % chords.length];
            int chordLen = (int) ((noteSec + gapSec) * SAMPLE_RATE);
            for (int i = 0; i < chordLen && start + i < total; i++) {
                double tt = i / (double) SAMPLE_RATE;
                double env = Math.min(1, tt / 0.08)
                        * Math.min(1, (chordLen / (double) SAMPLE_RATE - tt)
                                / 0.15);
                double v = 0;
                for (int midi : chord) {
                    v += Math.sin(2 * Math.PI
                            * MusicTheory.midiToFreq(midi) * tt) * 0.16;
                    v += Math.sin(2 * Math.PI
                            * MusicTheory.midiToFreq(midi + 12) * tt) * 0.05;
                }
                backing[start + i] = (short) Math.round(
                        Math.max(-1, Math.min(1, v * env)) * 16000);
            }
        }
        Mixer.Track acc = new Mixer.Track("デモ伴奏", backing);
        acc.role = TrackRole.INSTRUMENT;
        tracks.add(acc);
        Mixer.Track vox = new Mixer.Track("デモボーカル", vocal);
        vox.role = TrackRole.VOCAL;
        tracks.add(vox);
        selectedTrack = 1;
        if (titleText.trim().isEmpty()) titleText = "デモ曲";
        if (flow.lyrics.trim().isEmpty()) {
            flow.lyrics = "あさのひかりに うたをのせて\n"
                    + "かぜのなかへ あるきだそう\n"
                    + "きみのこえが きこえるから\n"
                    + "あしたもきっと わらえるよ";
        }
        flow.finished = false;
        rebuildTrackUi();
        scheduleRender();
        markDirty();
        refreshFlowPanel();
        toast("デモ曲を用意しました。仕上げへ進めます");
    }

    // ---- シーン構築・プレビュー・サムネイル・共有

    private int[] flowVideoSize() {
        if (aspectId == 101) return new int[]{1080, 1080};
        if (aspectId == 102) return new int[]{1920, 1080};
        return new int[]{1080, 1920};
    }

    /** 字幕推定用ブロブを裏で解析（プレビューを止めない）。 */
    private void ensureFlowBlobsAsync() {
        Mixer.Track vocal = flowVocalTrack();
        if (vocal == null || flowBlobsTrack == vocal
                && flowVocalBlobs != null) {
            return;
        }
        final Mixer.Track target = vocal;
        final short[] pcm = vocal.pcm.clone();
        new Thread(() -> {
            PitchEdit.Analysis analysis = PitchEdit.analyze(
                    pcm, SAMPLE_RATE, 0, MusicTheory.Scale.MAJOR);
            List<PitchEdit.Blob> blobs = new ArrayList<>();
            for (PitchEdit.Blob b : analysis.blobs) blobs.add(b.copy());
            handler.post(() -> {
                if (flowVocalTrack() == target) {
                    flowVocalBlobs = blobs;
                    flowBlobsTrack = target;
                    updateFlowPreview();
                }
            });
        }, "flow-blobs").start();
    }

    private VideoScene.Scene buildFlowScene() {
        VideoScene.Scene scene = new VideoScene.Scene();
        scene.styleId = UtaiteFlow.normalizeStyle(flow.styleId);
        scene.title = titleText.trim();
        scene.theme = theme();
        scene.bgEffect = bgEffect;
        scene.bgImage = "image".equals(flow.bgMode) ? flowBgBitmap : null;
        scene.character = flow.hasCharacter()
                ? (characterShowOriginal
                        && flowCharacterOriginal != null
                        ? flowCharacterOriginal : flowCharacterBitmap)
                : null;
        if (scene.character != null) {
            scene.mouthVariants.addAll(flowMouthBitmaps);
        }
        scene.characterMask = flow.characterMask;
        scene.characterPosition = flow.characterPosition;
        scene.characterScale = flow.characterScale;
        scene.characterOffsetX = flow.characterOffsetX;
        scene.characterOffsetY = flow.characterOffsetY;
        scene.characterShadow = flow.characterShadow;
        scene.characterOutline = flow.characterOutline;
        scene.lipSyncOn = flow.lipSyncOn;
        scene.swayOn = flow.swayOn;
        scene.lanes = buildExportLanes();
        int frames = timelineFrames();
        double duration = frames / (double) SAMPLE_RATE;
        Mixer.Track vocal = flowVocalTrack();
        if (vocal != null) {
            scene.envelope = UtaiteFlow.envelope(
                    vocal.pcm, SAMPLE_RATE, VideoExporter.FPS);
            scene.vocalOffsetSec = vocal.offsetMs / 1000.0;
            scene.lyrics = UtaiteFlow.subtitleLines(flow,
                    flowBlobsTrack == vocal ? flowVocalBlobs : null,
                    vocal.pcm, SAMPLE_RATE, scene.vocalOffsetSec,
                    Math.max(duration, 0.1));
        }
        if (mixPcm != null && mixFrames > 0) {
            scene.peaks = WaveMath.peaksStereo(mixPcm, 0, mixFrames, 72);
        } else if (vocal != null) {
            scene.peaks = WaveMath.rmsPeaks(vocal.pcm, 72);
        }
        return scene;
    }

    private double flowPreviewTime(double duration) {
        if (playing && duration > 0) {
            return Math.min(duration,
                    playPosFrames / (double) SAMPLE_RATE);
        }
        // 字幕と口が開いた状態が見える位置を選ぶ。
        VideoScene.Scene scene = null;
        Mixer.Track vocal = flowVocalTrack();
        if (vocal != null && !flow.lyrics.trim().isEmpty()) {
            List<UtaiteFlow.LyricLine> lines = UtaiteFlow.subtitleLines(
                    flow,
                    flowBlobsTrack == vocal ? flowVocalBlobs : null,
                    vocal.pcm, SAMPLE_RATE, vocal.offsetMs / 1000.0,
                    Math.max(duration, 0.1));
            if (!lines.isEmpty()) {
                UtaiteFlow.LyricLine line =
                        lines.get(Math.min(1, lines.size() - 1));
                return Math.min(duration,
                        line.startSec + (line.endSec - line.startSec) * 0.45);
            }
        }
        return duration * 0.35;
    }

    private void updateFlowPreview() {
        if (flowPreviewView == null) return;
        int[] size = flowVideoSize();
        int previewW = size[0] / 2;
        int previewH = size[1] / 2;
        double duration = Math.max(0.1,
                timelineFrames() / (double) SAMPLE_RATE);
        boolean thumbnail = flow.step == 4 && !flowCharacterMode;
        Bitmap bmp = VideoScene.render(buildFlowScene(), previewW, previewH,
                flowPreviewTime(duration), duration, thumbnail);
        flowPreviewView.setImageBitmap(bmp);
    }

    /** サムネイル（スタイル準拠・立ち絵＋曲名）を保存する。 */
    private void saveFlowThumbnail(boolean announce) {
        int[] size = flowVideoSize();
        double duration = Math.max(0.1,
                timelineFrames() / (double) SAMPLE_RATE);
        VideoScene.Scene scene = buildFlowScene();
        double time = flowPreviewTime(duration);
        new Thread(() -> {
            try {
                Bitmap bmp = VideoScene.render(scene, size[0], size[1],
                        time, duration, true);
                File tmp = new File(getCacheDir(), "utaite-thumbnail.png");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
                String base = titleText.trim().isEmpty()
                        ? "utaite_" + timestamp()
                        : sanitizeFileName(titleText.trim());
                Uri saved = saveImageToMediaStore(tmp,
                        base + "_thumbnail.png");
                handler.post(() -> {
                    lastThumbnailUri = saved;
                    if (announce) toast("サムネイルを保存しました");
                    if (flowOpen) refreshFlowPanel();
                    updateControls();
                });
            } catch (Exception e) {
                handler.post(() -> toast("サムネイル保存失敗: "
                        + e.getMessage()));
            }
        }, "flow-thumbnail").start();
    }

    private Uri saveImageToMediaStore(File source, String displayName)
            throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/utAIte");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = MediaStore.Images.Media
                    .getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri uri = getContentResolver().insert(collection, values);
            if (uri == null) {
                throw new IOException("MediaStoreへの登録に失敗しました");
            }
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
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES), "utAIte");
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
                new String[]{"image/png"}, null);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DATA, dest.getAbsolutePath());
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
        return getContentResolver().insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    }

    /** 動画＋サムネイル＋投稿文を共有シートへ渡す（直接投稿はしない）。 */
    private void shareFlowBundle(String postText) {
        if (lastVideoUri == null) {
            toast("先に動画を書き出してください");
            return;
        }
        if (lastThumbnailUri == null) {
            saveFlowThumbnail(false);
            toast("サムネイルを用意しています。もう一度押してください");
            return;
        }
        ArrayList<Uri> uris = new ArrayList<>();
        uris.add(lastVideoUri);
        uris.add(lastThumbnailUri);
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
        intent.setType("*/*");
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        intent.putExtra(Intent.EXTRA_TEXT, postText);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "投稿素材を共有"));
    }


    // ------------------------------------------------------------------ misc

    /** Mono WAV (kept for compatibility; delegates to ProjectStore). */
    static void writeWavMono(File file, short[] pcm) throws IOException {
        ProjectStore.writeWavMono(file, pcm, SAMPLE_RATE);
    }

    private String sanitizeFileName(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim();
        if (cleaned.isEmpty()) cleaned = "utaite_" + timestamp();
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
