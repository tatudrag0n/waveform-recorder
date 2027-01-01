/**
 * YouTubeカラオケ録音の検索・選択・公式埋め込みプレーヤー。
 *
 * 音源のダウンロード・抽出・保存は一切しない。再生は公式IFrame Player
 * （enablejsapi=1、origin指定）で、録音されるのはマイクの歌声だけ。
 * 画面を離れたら（アンマウント時）プレーヤーを停止・破棄する。
 */
import { useCallback, useEffect, useRef, useState } from "react";
import {
  buildSearchQuery, parseVideoId, playerErrorMessage, searchPageUrl,
  YT_OFFSET_STEP_MS, type YoutubeSelection,
} from "../app/youtube";
import { isTauri, openExternalUrl } from "../app/files";
import { Key, Toggle } from "./ui";

/** App側の録音開始・停止と同期するための最小コントローラ。 */
export interface YoutubePlayerController {
  play: () => void;
  pause: () => void;
  /** 頭出しして一時停止する（カウントイン前に呼ぶ）。 */
  seekToStart: () => void;
  isReady: () => boolean;
}

/* ---- IFrame Player API の最小型 ---- */
interface YtPlayer {
  playVideo: () => void;
  pauseVideo: () => void;
  seekTo: (sec: number, allowSeekAhead: boolean) => void;
  destroy: () => void;
  getVideoData?: () => { title?: string; author?: string };
}
interface YtNamespace {
  Player: new (el: HTMLElement, opts: Record<string, unknown>) => YtPlayer;
  PlayerState: { ENDED: number; PLAYING: number; PAUSED: number };
}
declare global {
  interface Window {
    YT?: YtNamespace;
    onYouTubeIframeAPIReady?: () => void;
  }
}

let apiPromise: Promise<YtNamespace> | null = null;
function loadIframeApi(): Promise<YtNamespace> {
  if (window.YT?.Player) return Promise.resolve(window.YT);
  if (apiPromise) return apiPromise;
  apiPromise = new Promise<YtNamespace>((resolve, reject) => {
    const prev = window.onYouTubeIframeAPIReady;
    window.onYouTubeIframeAPIReady = () => {
      prev?.();
      if (window.YT?.Player) resolve(window.YT);
      else reject(new Error("api missing"));
    };
    const script = document.createElement("script");
    script.src = "https://www.youtube.com/iframe_api";
    script.async = true;
    script.onerror = () => { apiPromise = null; reject(new Error("api load failed")); };
    document.head.appendChild(script);
    setTimeout(() => {
      if (!window.YT?.Player) { apiPromise = null; reject(new Error("api timeout")); }
    }, 15000);
  });
  return apiPromise;
}

export interface YouTubePanelProps {
  selection: YoutubeSelection | null;
  onSelect: (sel: YoutubeSelection | null) => void;
  /** ずれ補正ステッパー（±50ms）。状態と歌唱クリップへの反映は親が行う。 */
  onOffsetChange: (deltaMs: number) => void;
  recording: boolean;
  registerController: (ctl: YoutubePlayerController | null) => void;
  /** 動画が最後まで再生された（録音中なら親が録音を止める）。 */
  onPlaybackEnded: () => void;
  notify: (msg: string) => void;
}

export function YouTubePanel(props: YouTubePanelProps) {
  const { selection } = props;
  const isMock = typeof location !== "undefined" &&
    new URLSearchParams(location.hash.replace(/^#/, "")).get("ytmock") === "1";
  const [open, setOpen] = useState(isMock);
  const [query, setQuery] = useState(isMock ? "サンプル曲" : "");
  const [karaokePriority, setKaraokePriority] = useState(true);
  const [searchError, setSearchError] = useState<string | null>(null);
  const [urlInput, setUrlInput] = useState("");
  const [urlError, setUrlError] = useState<string | null>(null);
  const [playerError, setPlayerError] = useState<string | null>(null);
  const [playerState, setPlayerState] = useState<"idle" | "playing" | "paused" | "ended">("idle");

  const hostRef = useRef<HTMLDivElement>(null);
  const playerRef = useRef<YtPlayer | null>(null);
  const readyRef = useRef(false);
  const selectionRef = useRef(selection);
  selectionRef.current = selection;
  const endedRef = useRef(props.onPlaybackEnded);
  endedRef.current = props.onPlaybackEnded;
  const selectRef = useRef(props.onSelect);
  selectRef.current = props.onSelect;

  const videoId = selection?.videoId ?? null;

  /* プレーヤー生成・破棄。動画が変わる/画面を離れたら必ず破棄する。 */
  useEffect(() => {
    if (!videoId || !hostRef.current) return;
    let alive = true;
    let player: YtPlayer | null = null;
    setPlayerError(null);
    setPlayerState("idle");
    readyRef.current = false;
    const host = hostRef.current;
    host.replaceChildren();
    const mount = document.createElement("div");
    host.appendChild(mount);
    void loadIframeApi()
      .then((YT) => {
        if (!alive) return;
        player = new YT.Player(mount, {
          width: "100%",
          height: "100%",
          videoId,
          playerVars: {
            enablejsapi: 1,
            origin: window.location.origin,
            rel: 0,
            playsinline: 1,
          },
          events: {
            onReady: () => {
              if (!alive) return;
              readyRef.current = true;
              // URL貼り付け時はタイトル・チャンネルが未取得なので補う。
              const data = player?.getVideoData?.();
              const cur = selectionRef.current;
              if (data && cur && cur.videoId === videoId && (!cur.title || !cur.channel)) {
                selectRef.current({
                  ...cur,
                  title: cur.title || data.title || "",
                  channel: cur.channel || data.author || "",
                });
              }
            },
            onStateChange: (e: { data: number }) => {
              if (!alive) return;
              if (e.data === YT.PlayerState.PLAYING) setPlayerState("playing");
              else if (e.data === YT.PlayerState.PAUSED) setPlayerState("paused");
              else if (e.data === YT.PlayerState.ENDED) {
                setPlayerState("ended");
                endedRef.current();
              }
            },
            onError: (e: { data: number }) => {
              if (alive) setPlayerError(playerErrorMessage(e.data));
            },
          },
        });
        playerRef.current = player;
      })
      .catch(() => {
        if (alive) {
          setPlayerError("YouTubeプレーヤーを読み込めませんでした。ネット接続を確認するか、伴奏ファイルを取り込んでください。");
        }
      });
    return () => {
      alive = false;
      readyRef.current = false;
      try { player?.pauseVideo(); } catch { /* 破棄直前は無視 */ }
      try { player?.destroy(); } catch { /* 同上 */ }
      if (playerRef.current === player) playerRef.current = null;
      host.replaceChildren();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [videoId]);

  /* 録音同期用コントローラを親へ登録する。 */
  const registerRef = useRef(props.registerController);
  registerRef.current = props.registerController;
  useEffect(() => {
    const ctl: YoutubePlayerController = {
      play: () => { try { playerRef.current?.playVideo(); } catch { /* 未準備 */ } },
      pause: () => { try { playerRef.current?.pauseVideo(); } catch { /* 未準備 */ } },
      seekToStart: () => {
        try {
          playerRef.current?.seekTo(0, true);
          playerRef.current?.pauseVideo();
        } catch { /* 未準備 */ }
      },
      isReady: () => readyRef.current && !!playerRef.current,
    };
    registerRef.current(ctl);
    return () => registerRef.current(null);
  }, []);

  /* 動画探しはアプリ内の子ウィンドウでYouTube検索ページを開く
     （Tauri側がwatch遷移を検出して動画IDを返す。APIキー不使用、
     音源の取得はしない）。ブラウザ版では既定ブラウザ＋URL貼り付け。 */
  const [searchWindow, setSearchWindow] = useState<"closed" | "loading" | "open">("closed");
  const searchTimeoutRef = useRef<number | null>(null);
  useEffect(() => {
    if (!isTauri()) return;
    let unlisten: (() => void) | null = null;
    let alive = true;
    void import("@tauri-apps/api/event").then(async ({ listen }) => {
      const un = await listen<{ state: string; videoId: string | null }>(
        "yt-search-state", (e) => {
          const { state, videoId } = e.payload;
          if (state === "loading") setSearchWindow("loading");
          else if (state === "loaded") {
            setSearchWindow("open");
            if (searchTimeoutRef.current) window.clearTimeout(searchTimeoutRef.current);
          } else if (state === "closed") {
            setSearchWindow("closed");
            if (searchTimeoutRef.current) window.clearTimeout(searchTimeoutRef.current);
          } else if (state === "selected" && videoId) {
            setSearchWindow("closed");
            chooseRef.current({ videoId, title: "", channel: "", offsetMs: 0 });
          }
        });
      if (alive) unlisten = un; else un();
    }).catch(() => { /* イベントが取れなければURL貼り付けで代替 */ });
    return () => { alive = false; unlisten?.(); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const openSearchPage = useCallback(async () => {
    const q = buildSearchQuery(query, karaokePriority);
    if (!q) { setSearchError("曲名を入れてください。"); return; }
    setSearchError(null);
    if (!isTauri()) {
      try {
        await openExternalUrl(searchPageUrl(query, karaokePriority));
        props.notify("YouTubeの検索ページを開きました。動画のURLをコピーして貼ってください");
      } catch {
        setSearchError("ブラウザを開けませんでした。YouTubeで探して、動画のURLを貼ってください。");
      }
      return;
    }
    try {
      setSearchWindow("loading");
      const { invoke } = await import("@tauri-apps/api/core");
      await invoke("open_youtube_search", { url: searchPageUrl(query, karaokePriority) });
      if (searchTimeoutRef.current) window.clearTimeout(searchTimeoutRef.current);
      searchTimeoutRef.current = window.setTimeout(() => {
        setSearchWindow((cur) => {
          if (cur === "loading") {
            setSearchError("検索ページの読み込みに時間がかかっています。ネット接続を確認するか、下の欄にURLを貼ってください。");
          }
          return cur;
        });
      }, 20000);
    } catch {
      setSearchWindow("closed");
      setSearchError("検索ウィンドウを開けませんでした。下の欄にYouTubeのURLを貼ってください。");
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [query, karaokePriority]);
  const searchWindowCtl = async (cmd: "close_youtube_search" | "youtube_search_back") => {
    try {
      const { invoke } = await import("@tauri-apps/api/core");
      await invoke(cmd);
    } catch { /* 閉じていれば何もしない */ }
  };

  const choose = (sel: YoutubeSelection) => {
    props.onSelect({ ...sel, offsetMs: selection?.offsetMs ?? 0 });
    setOpen(false);
    setPlayerError(null);
    props.notify("YouTube動画を選びました。録音ボタンを押すと、カウントのあと頭から流れます");
  };

  const chooseRef = useRef(choose);
  chooseRef.current = choose;

  const useUrl = () => {
    const id = parseVideoId(urlInput);
    if (!id) {
      setUrlError("YouTubeの動画URLとして読み取れませんでした。watch・youtu.be・shorts のURLを貼ってください。");
      return;
    }
    setUrlError(null);
    choose({ videoId: id, title: "", channel: "", offsetMs: 0 });
  };

  const searchBox = (
    <div className="yt-search">
      <div className="yt-search-row">
        <input className="full yt-url-input" value={query} placeholder="曲名（例：夜に駆ける）"
          aria-label="YouTube検索ワード"
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => { if (e.key === "Enter") void openSearchPage(); }} />
        <Key variant="primary" onClick={() => void openSearchPage()}>
          {searchWindow === "loading" ? "読み込み中…" : "アプリ内で探す"}
        </Key>
      </div>
      <Toggle label="カラオケ音源を優先する" on={karaokePriority}
        onChange={setKaraokePriority} />
      {searchWindow !== "closed" ? (
        <>
          <p className="hint" role="status">
            {searchWindow === "loading"
              ? "検索ウィンドウを読み込んでいます…"
              : "検索ウィンドウで動画を選ぶと、自動でここに戻ります。"}
          </p>
          <div className="btn-row">
            <Key small onClick={() => void searchWindowCtl("youtube_search_back")}>検索で戻る</Key>
            <Key small onClick={() => void searchWindowCtl("close_youtube_search")}>検索ウィンドウを閉じる</Key>
          </div>
        </>
      ) : (
        <p className="hint">
          {isTauri()
            ? "検索はアプリ内の別ウィンドウで開きます。動画を選ぶと自動で戻ります。ログインは不要です。"
            : "検索ページがブラウザで開きます。動画のURLをコピーして下の欄に貼ってください。"}
        </p>
      )}
      {searchError && <p className="yt-error" role="alert">{searchError}</p>}
      <div className="yt-search-row">
        <input className="full" value={urlInput}
          placeholder="URLを直接貼る場合はここ"
          aria-label="YouTube動画URL"
          onChange={(e) => setUrlInput(e.target.value)}
          onKeyDown={(e) => { if (e.key === "Enter") useUrl(); }} />
        <Key onClick={useUrl}>このURLで歌う</Key>
      </div>
      {urlError && <p className="yt-error" role="alert">{urlError}</p>}
    </div>
  );

  if (!selection) {
    return (
      <div className="yt-card">
        <button className="yt-entry" aria-expanded={open}
          onClick={() => setOpen((v) => !v)}>
          <span className="drop-main">▶ YouTubeカラオケで歌う</span>
          <span className="drop-sub">
            アプリ内で動画を探して選ぶと、流しながら歌えます。録音されるのは歌声だけで、伴奏は書き出しに含まれません
          </span>
        </button>
        {open && searchBox}
      </div>
    );
  }

  const offset = selection.offsetMs;
  return (
    <div className="yt-card">
      <div className="yt-player-wrap">
        <div ref={hostRef} className="yt-player-host" aria-label="YouTubeプレーヤー" />
      </div>
      <p className="yt-now">
        {selection.title || "YouTube動画"}
        {selection.channel && <span className="yt-result-meta">（{selection.channel}）</span>}
      </p>
      {playerError && <p className="yt-error" role="alert">{playerError}</p>}
      <div className="btn-row">
        <Key disabled={props.recording}
          onClick={() => {
            if (playerState === "playing") playerRef.current?.pauseVideo();
            else playerRef.current?.playVideo();
          }}>
          {playerState === "playing" ? "⏸ 一時停止" : "▶ 再生"}
        </Key>
        <Key disabled={props.recording}
          onClick={() => { playerRef.current?.seekTo(0, true); }}>
          ⏮ 頭出し
        </Key>
        <Key disabled={props.recording} onClick={() => setOpen((v) => !v)}>
          別の動画を選ぶ
        </Key>
        <Key disabled={props.recording}
          onClick={() => { props.onSelect(null); setOpen(false); }}>
          外す
        </Key>
      </div>
      {open && searchBox}
      <div className="yt-offset">
        <span className="field-label">ずれ補正（+で歌を前に）</span>
        <div className="yt-stepper">
          <button aria-label="50ミリ秒後ろへ"
            onClick={() => props.onOffsetChange(-YT_OFFSET_STEP_MS)}>−50ms</button>
          <span className="yt-offset-val">{offset >= 0 ? "+" : ""}{offset}ms</span>
          <button aria-label="50ミリ秒前へ"
            onClick={() => props.onOffsetChange(YT_OFFSET_STEP_MS)}>＋50ms</button>
          {offset !== 0 && (
            <Key small onClick={() => props.onOffsetChange(-offset)}>0に戻す</Key>
          )}
        </div>
        <p className="hint">
          録音されるのは歌声だけです。伴奏は書き出しに含まれません。
        </p>
      </div>
    </div>
  );
}
