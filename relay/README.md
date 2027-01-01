# utAIte WR-25 リモートMCPリレー

utAIte WR-25（Androidアプリ）のMCPサーバーへ、インターネット越しに接続するための
中継サービス。Cloudflare Worker + Durable Objects で動く。

**公開・マルチテナント・ゼロ登録**が前提の設計になっている。アカウント、ログイン、
メールアドレスは不要で、見知らぬユーザーがそのまま使える。各ユーザーのスマホが
初回有効化時に接続ID（32桁hex = 128bit）とトークン（48桁hex = 192bit）を自動発行し、
リレーへ接続した時点で登録が完了する。

本番想定ベースURLは `https://utaite.mct-official.com`（サブドメインは
`wrangler.toml` の routes とアプリ側設定の両方を変えれば変更できる）。

## 仕組み

```
MCPクライアント ──HTTPS POST /mcp/<接続ID>──▶ Worker ──▶ Durable Object（接続IDごと）
                                                              │ WebSocket（スマホが外向きに常時接続）
スマホ（utAIte） ◀────────────────────────────────────────────┘
```

- スマホはリレーへ外向きにWebSocketを1本張る。ポート開放も固定IPも不要。
- MCPクライアントのPOST本文（JSON-RPC文字列）を、リレーがそのままWebSocket
  テキストでスマホへ転送し、スマホの応答をHTTPレスポンスとして返す。
- リレーはJSON-RPCの中身を保存しないし、ログにも出さない。保持するのは
  接続IDごとのトークンのSHA-256ハッシュだけ。詳細は [PRIVACY.md](PRIVACY.md)。

### 転送プロトコル（Android側と合意済み）

リレー → スマホ（WebSocketテキスト）:

```json
{"type":"request","requestId":"<uuid>","body":"<JSON-RPC文字列>","client":"<User-Agent>"}
```

スマホ → リレー（WebSocketテキスト）:

```json
{"type":"response","requestId":"...","status":200,"body":"<JSON-RPC応答文字列またはnull>","sessionId":"<任意>"}
```

- `status: 202` かつ `body: null` のとき、クライアントへ空ボディの202を返す
  （通知への応答）。
- `sessionId` があれば `Mcp-Session-Id` ヘッダーで返す。
- 応答の `Content-Type` は `application/json`。

## エンドポイント

| メソッド | パス | 認証 | 説明 |
|---|---|---|---|
| GET | `/` | なし | `{"ok":true,"service":"utaite-relay"}` |
| GET（WS upgrade） | `/phone/<接続ID>` | `Authorization: Bearer <トークン>` | スマホ接続。初回はトークンハッシュを登録 |
| POST | `/mcp/<接続ID>` | `Authorization: Bearer <トークン>` | MCPクライアント |
| POST | `/mcp/<接続ID>/<トークン>` | URL内トークン | ヘッダー認証できないクライアント向け |
| OPTIONS | `/mcp/...` | なし | CORSプリフライト |
| GET等 | `/mcp/...` | — | 405 |
| GET | `/yt/search?q=<検索語>&pageToken=<任意>` | なし | YouTube検索中継（下記） |
| OPTIONS | `/yt/search` | なし | CORSプリフライト（GET/OPTIONS許可） |

### エラー応答

| 状況 | ステータス | 形式 |
|---|---|---|
| 未登録ID・トークン不一致・形式不正・未知パス | 404 | すべて同一ボディ `{"error":"not_found"}`（存在の有無を漏らさない） |
| スマホ未接続 | 503 | JSON-RPCエラー `-32002`（理由文付き） |
| スマホ応答タイムアウト（180秒） | 504 | JSON-RPCエラー |
| レート制限・同時処理上限 | 429 | JSON-RPCエラー + `Retry-After` |
| 本文が上限超過 | 413 | JSON-RPCエラー |
| リレー側障害 | 502 | JSON-RPCエラー |

スマホオフライン時の本文は固定:

```json
{"jsonrpc":"2.0","id":null,"error":{"code":-32002,"message":"utAIte phone is offline. Open utAIte on the phone and enable remote MCP connection."}}
```

注意: 無料枠そのものが枯渇した場合はWorker自体が実行されず、Cloudflareの
エラー（例: Error 1027）が返る。この場合だけはリレー側でJSON-RPC形式に整形できない。

## YouTube検索中継（GET /yt/search）

アプリにYouTube Data APIキーを埋め込めないため、曲検索はリレーが中継する。
キーはWorkerシークレット `YOUTUBE_API_KEY` にだけ置き、コード・
`wrangler.toml`・ログには書かない。未設定の間は503を返し、MCPリレーには
影響しない。認証なしで使える代わりに、IP単位のレート制限と結果キャッシュで
共有クォータを守る。

```
GET /yt/search?q=<URLエンコードした検索語>&pageToken=<任意>
```

成功時（200）:

```json
{"ok":true,"cached":false,"nextPageToken":"<次ページ用トークンまたはnull>",
 "items":[{"videoId":"...","title":"...","channelTitle":"...",
            "thumbnailUrl":"...","durationSec":225}]}
```

- 1ページ最大12件。`durationSec` は秒数で、不明な場合は `null`。
  サムネイルはmedium優先（無ければhigh、defaultの順）。
- 埋め込み再生できない動画は結果から除外する（`search.list` の
  `videoEmbeddable=true` に加え、`videos.list` の `status.embeddable` でも確認）。
- 検索条件は固定: `type=video`、`relevanceLanguage=ja`、`regionCode=JP`、
  `safeSearch=moderate`。
- CORSはGET/OPTIONSを許可する（desktop版WebViewから呼ぶため）。
- 検索語は正規化（NFKC・前後と連続空白の除去・小文字化）してから
  Googleへ送り、キャッシュキーにも使う。検索語をログに残さず、
  永続保存もしない（[PRIVACY.md](PRIVACY.md)）。

エラー応答（すべて `{"ok":false,"error":...,"message":...}` 形式）:

| 状況 | ステータス | error | message |
|---|---|---|---|
| 検索語が空・200文字超 | 400 | `bad_query` | 曲名を入れてください |
| `YOUTUBE_API_KEY` 未設定 | 503 | `search_not_configured` | 検索はまだ使えません。動画URLを貼ってください |
| Googleの1日クォータ超過 | 429 | `quota_exceeded` | 今日の検索枠を使い切りました。動画URLを貼ってください |
| IP単位レート制限（20回/分） | 429 | `rate_limited` | 少し待ってから検索してください |
| その他の上流障害 | 502 | `upstream` | 検索に失敗しました。動画URLを貼る方法も使えます |

`/yt/search` 以外の未知パスは従来どおり一律404 `{"error":"not_found"}`。

### キャッシュとレート制限

- **結果キャッシュ**: Cache API（`caches.default`）に、正規化した検索語＋
  `pageToken` をキーとして成功結果だけを6時間保持する。ヒット時は
  `cached:true` で返し、Googleのクォータを消費しない。キャッシュは
  Cloudflareのコロ単位なので、地域が違えば別々に温まる。エラーは
  キャッシュしない。
- **レート制限**: 既存の `IpRateLimiter` Durable Objectを流用し、検索専用
  バケットで20回/分/IP（MCP側の1200回/分/IPとは別カウンタで、互いに
  影響しない）。キャッシュヒットも含めて数える。超過は429
  `rate_limited` ＋ `Retry-After`。上限は環境変数
  `RELAY_YT_SEARCH_RATE_LIMIT_PER_MINUTE` で変更できる（既定20、
  `wrangler.toml` には書いていない）。

### 無料枠の試算（YouTube Data API v3クォータ）

YouTube Data API v3は課金ではなく**ユニット制クォータ**で、既定は
1プロジェクトあたり10,000ユニット/日（太平洋時間0時にリセット）。

| 呼び出し | ユニット |
|---|---|
| `search.list` | 100 |
| `videos.list` | 1 |
| **検索1回（キャッシュミス）** | **101** |

- 10,000 ÷ 101 ≒ **約99回/日**が、全ユーザーを合わせたキャッシュミスの
  検索上限。結果0件の検索は `videos.list` を呼ばないので100ユニット。
- 同じ検索語（正規化後）の繰り返しは6時間キャッシュで吸収されるため、
  人気曲の検索が集中する使い方では実質の検索回数はこれより増える。
  逆に全員が別々の曲を検索する使い方では約99回/日がそのまま上限になる。
- クォータを使い切ると、その日は全ユーザーに429 `quota_exceeded` が返り、
  アプリは動画URL貼り付けへ誘導する。**超過しても課金はされず、
  エラーになるだけ**。課金アカウントの登録も不要。
- 枠を増やすにはGoogleへのクォータ増枠申請（用途説明と審査）が必要で、
  自動では増えない。申請が通らない前提で、キャッシュとレート制限を
  設計している。
- Cloudflare側の消費は検索1回でWorkerリクエスト1＋IP制限DOリクエスト1。
  MCPリクエストより軽い（接続DOとスマホ応答待ちが無い）。

### APIキー取得と有効化の手順

1. [Google Cloud Console](https://console.cloud.google.com/) で
   プロジェクトを作成する（課金アカウントの登録は不要）。
2. 「APIとサービス」→「ライブラリ」で **YouTube Data API v3** を有効化する。
3. 「APIとサービス」→「認証情報」→「認証情報を作成」→「APIキー」で
   キーを作成する。
4. 作成したキーに制限をかける: API制限で **YouTube Data API v3のみ** を
   許可する。アプリケーション制限は、リレーの送信元IPが固定できないため
   「なし」のままでよい（キーはシークレットとして秘匿し、API制限で
   被害範囲を絞る）。
5. キーをWorkerシークレットへ登録する（値はコマンド実行時に入力し、
   リポジトリやチャットに残さない）:

   ```sh
   cd relay
   npx wrangler secret put YOUTUBE_API_KEY
   ```

6. デプロイする（`npx wrangler deploy`。実施は明示承認後）。
   シークレット登録だけなら再デプロイなしで反映されるが、検索エンド
   ポイント自体を含むコードのデプロイが先に必要。
7. 動作確認: `GET https://utaite.mct-official.com/yt/search?q=テスト`
   が200と `items` を返すこと。2回目は `cached:true` になること。

キーを漏らした場合はGoogle Cloud Consoleでキーを削除・再作成し、
`wrangler secret put` で差し替える。キーはリレーからGoogleへの
リクエストにだけ使い、クライアントへは返さない。

## 認証とセキュリティ設計

- **ゼロ登録・先着登録**: 接続IDごとのDurable Object（`idFromName(接続ID)`）が、
  初回スマホ接続時にトークンのSHA-256ハッシュ（hex）だけをstorageに保存する。
  以降のスマホ接続・MCPリクエストはハッシュをタイミング安全に照合し、不一致は
  一律404。平文トークンは保存もログ出力もしない。
- **列挙対策**: 接続ID 128bit・トークン 192bit のエントロピーに加え、未登録・
  不一致・形式不正をすべて同一の404にして、IDの存在確認（オラクル）を防ぐ。
  OPTIONSや405は形式が正しいIDなら登録の有無によらず同じ応答なので漏れない。
- **先着登録の前提**: 接続IDを知る者がスマホより先に接続すると、その者の
  トークンが登録されてしまう。IDは128bitランダムで推測不能であり、IDとトークンは
  どちらも秘密として扱うこと（接続用URL・プロンプトを共有しない）。
- **トークン再生成**: アプリ側で再生成する場合は接続IDも新しくなる前提。
  同じ接続IDでトークンだけ変えると、登録済みハッシュと一致せず404になる
  （その場合は旧IDのDurable Object storageを運営側で削除する必要がある）。
- **二重スマホ接続**: 後勝ち。古いWebSocketはコード4001で閉じる。1接続IDに
  スマホは常に1台。
- **URL内トークン**: ヘッダー認証できないクライアント（ChatGPT等）向けの妥協。
  URLは中継経路やクライアント側の履歴・ログに残りうるため、ヘッダー認証できる
  クライアントでは使わない。漏れたらアプリで再生成して無効化する。
- **ログ**: `wrangler.toml` で observability を無効化している。リレー自身も
  本文・トークンをログに出さない。

## 濫用対策と上限

| 制限 | 既定値 | 実装場所 |
|---|---|---|
| 接続ID単位レート | 120リクエスト/分 | 接続DOのメモリ（スライディングウィンドウ） |
| IP単位レート | 1200リクエスト/分 | Worker → IPシャードDO（16分割） |
| YouTube検索のIP単位レート | 20リクエスト/分 | 同じIPシャードDOの検索専用バケット |
| 同時処理 | 1接続IDにつき16件 | 接続DO（超過は429） |
| スマホ接続 | 1接続IDにつき1台 | 接続DO（後勝ち4001） |
| リクエスト本文 | 16 MiB | Worker/DO（超過は413） |
| スマホ応答待ち | 180秒 | 接続DO（超過は504） |

- **IP単位制限の方式**: `CF-Connecting-IP` のSHA-256ハッシュで16個の
  `IpRateLimiter` Durable Objectへ振り分ける。Cache APIのカウンタはコロ単位で
  read-modify-writeの競合により並列フラッドを通してしまうため、権威ある
  カウンタが持てるDOを選んだ。代償としてリレーへの1リクエストでDOリクエストを
  2回消費する（IP制限DO + 接続DO）。平文IPはWorkerの外へ出さず、ハッシュだけを
  渡す。リミッタ障害時はfail-open（可用性優先。接続ID単位制限とID/トークンの
  エントロピーは残る）。
  IP上限を1200/分と緩めにしたのは、ChatGPT等の共有 egress IP や学校・家庭の
  NAT配下で複数ユーザーが同じIPを共有するため。単一接続への攻撃は接続ID単位
  120/分が止める。
- **レート制限をメモリに置く理由**: リクエストごとにstorageへ書くと無料枠の
  rows written（10万/日）を浪費し遅延も増える。DOがevict/hibernateされると
  ウィンドウはリセットされるが、リクエストが頻繁に来ている間はDOは起きたまま
  なので、バーストは制限できる。
- **本文上限を64MBから16MiBへ下げた理由**: 本文はDOメモリ（128MB）上に文字列
  として保持され、1本のWebSocketメッセージとして再送される。16MiBなら本文＋
  エンベロープ＋応答が両方の上限に収まる。base64（`import_handoff`）では
  バイナリ約12MBまで。それ以上はLAN/Tailscale直結を使う想定。
  （CloudflareのWebSocket受信メッセージ上限32MiBという数値は二次情報で確認した
  もので、公式ドキュメントでの再確認は未実施。メモリ制約だけでも16MiBが妥当。）
- **帯域の考え方**: 帯域そのものに対する無料枠の課金・上限は公式ドキュメントで
  確認できていない（不明）。実質の上限はリクエスト数・duration・本文上限・
  同時処理数の組み合わせで決まる。理論上の最悪値は 120/分 × 16MiB だが、
  スマホ側の処理速度と無料枠のリクエスト/duration上限が先に効く。

## 無料枠と規模の試算

数値は2026-12-31にCloudflare公式ドキュメントで確認したもの。変わりうるので
デプロイ前に再確認すること。

- Workers: <https://developers.cloudflare.com/workers/platform/limits/>
- Durable Objects: <https://developers.cloudflare.com/durable-objects/platform/pricing/>

### Workers Free / Durable Objects無料枠

| 項目 | 無料枠 |
|---|---|
| Workerリクエスト | 100,000/日（アカウント全体、00:00 UTCリセット、超過はError 1027） |
| Worker CPU | 10ms/リクエスト |
| DOリクエスト | 100,000/日（WebSocket受信メッセージは20:1換算、送信は無料） |
| DO duration | 13,000 GB-s/日（128MB換算。hibernate可能なアイドルは課金対象外） |
| DO rows read / written | 500万/日 / 10万/日 |
| DOストレージ | 合計5GB（SQLite-backedのみ無料プランで利用可） |

**課金が発生しない構成であることの確認**: Workers Freeプランでは無料枠を
超えると課金されるのではなく、以降の操作がエラーになる（公式ドキュメント:
"If you exceed any one of the free tier limits, further operations on your
Durable Objects may fail with an error"）。`wrangler.toml` にも有料機能は
入れていない。ただしアカウント自体がWorkers Paidに加入していると話は別なので、
デプロイ時はアカウントのプランを確認すること。

### 1リクエストあたりの消費

MCPリクエスト1件で消費するのは:

- Workerリクエスト 1
- DOリクエスト 2（IP制限DO 1 + 接続DO 1）+ スマホ応答のWebSocket受信
  メッセージ 1/20
- DO duration: スマホ応答を待つ間、接続DOはpending I/Oとタイマーのため
  hibernateできず、待ち時間ぶん課金対象になる（128MB換算）。
  例: 平均2秒待ちなら 0.25 GB-s/件。
- rows read: トークンハッシュ照合で1程度。rows written: 初回登録時のみ1。

スマホの常時接続自体は、WebSocket Hibernation API（`state.acceptWebSocket`）
によりアイドル中はdurationを消費しない。接続確立時だけDOリクエストを消費する。

### 何ユーザーまで耐えるか（試算）

ボトルネックはDOリクエスト（10万/日 ÷ 2 = MCP約5万件/日）と
duration（13,000 GB-s/日）の早い方。

| 想定 | 上限の目安 |
|---|---|
| 平均応答待ち1秒（0.125 GB-s/件） | duration上限は約10万件/日 → DOリクエストが先に効き約5万件/日 |
| 平均応答待ち2秒（0.25 GB-s/件） | durationで約5.2万件/日 → 約5万件/日 |
| 平均応答待ち10秒（書き出し多め、1.25 GB-s/件） | durationで約1万件/日 |

ユーザー数換算（1ユーザーあたりのMCPリクエスト/日で割る）:

- 20件/日/人（軽い利用）: 約2,500人
- 100件/日/人（活発なセッション数回）: 約500人
- 500件/日/人（ヘビー）: 約100人

登録だけのユーザー（スマホ接続のみでMCPを使わない）はほぼ消費しない。
ストレージは1ユーザーあたりハッシュ64文字＋SQLiteの最小容量程度で、
5GBは事実上問題にならない。rows written 10万/日は新規登録10万件/日に相当する。

つまり**数百〜数千ユーザー規模までは無料枠で足りる**見込み。ただしこれは
アカウント全体の枠であり、同じアカウントの他Workerと共有される点に注意。

### 超えた場合の挙動と有料化の分岐点

- 超過すると、その日の残り（00:00 UTCまで）全ユーザーのリクエストが
  エラーになる（Workerは1027、DO操作はエラー）。課金はされないが、
  サービスとしては全停止に近い。個別ユーザーの429/503ではなく全体障害になる。
- 有料化の分岐点は「1日あたりMCP約3〜5万件に常時近づく」または
  「枠枯渇による全停止が許容できない」時点。Workers Paidは最低$5/月で、
  DOは100万リクエスト/月・400,000 GB-s/月が含まれ、超過分は
  $0.15/100万リクエスト、$12.50/100万GB-s（公式ドキュメント確認値）。
  有料化する場合は支出上限（spending limit）の設定を必ず併せて行うこと。

## pendingリクエストとhibernationの注意

- pendingリクエスト（スマホ応答待ち）は接続DOのメモリ上のMapで保持する。
  pending中はfetchのawaitとタイムアウトタイマーがDOを起こし続けるため、
  hibernateでMapが消えることはない。その代わり待ち時間ぶんdurationを消費する。
- DOがクラッシュ・強制evictされた場合だけpendingは失われ、クライアント接続が
  切れる。クライアントは再試行できる。
- スマホが切断したら、その接続のpendingは即座に503で失敗させる（180秒待たない）。
  再接続による置き換え（4001）ではpendingを失敗させないが、旧スマホへ送った
  リクエストは応答が来ない可能性があるためタイムアウトまで待つ。
- hibernateから復帰したDOは新しいインスタンスになる。レート制限ウィンドウと
  同時処理カウンタはリセットされる。WebSocket自体は維持され、
  `state.getWebSockets()` で取得できる。最新接続の判定には
  `serializeAttachment({connectedAt})` を使う。

## ChatGPTカスタムコネクタでの追加手順

ChatGPTはカスタムヘッダーを付けられないため、トークン入りURLを使う。

1. スマホでutAIteのリモートMCPを有効化し、接続用URLを表示する。
2. ChatGPTの設定 → コネクタ → カスタムコネクタを作成（開発者モードが必要な
   場合がある。ChatGPT側のUI・要件は変わりうるため未確認部分を含む）。
3. MCPサーバーURLに次を入れる:

   ```
   https://utaite.mct-official.com/mcp/<接続ID>/<トークン>
   ```

4. 認証は「なし」を選ぶ（トークンはURLに含まれている）。
5. 作成後、ツール一覧が取得できれば接続成功。スマホがオフラインだと
   503の理由文が返る。

ヘッダー認証できるクライアント（Claude Code、Cursor等）は
`https://utaite.mct-official.com/mcp/<接続ID>` に
`Authorization: Bearer <トークン>` を付ける形を推奨する。

## デプロイ手順（承認後に実施）

このリポジトリの状態ではデプロイされていない。実施は明示承認後。

1. CloudflareアカウントがWorkers Freeであることを確認する
   （Paid加入中だと超過分が課金されうる）。
2. `cd relay && npx wrangler login`（運営者のアカウント）。
3. まずworkers.devで動作確認する: `npx wrangler deploy`。
   `https://utaite-relay.<account>.workers.dev/` が
   `{"ok":true,"service":"utaite-relay"}` を返すこと、スマホ接続と
   MCP往復を確認する。
4. カスタムドメインを有効化する: `mct-official.com` が同じCloudflare
   アカウントのゾーンであることを確認し、`wrangler.toml` の routes の
   コメントを外して再度 `npx wrangler deploy`。
   custom_domain routeによりDNSレコードと証明書は自動作成される。
   サブドメインを変える場合はここを変更し、アプリ側のベースURL設定も合わせる。
5. 動作確認後、必要なら `workers_dev = false` にしてworkers.dev経路を閉じる。

## 公開サービスとしての運用注意

- **無料枠の監視**: CloudflareダッシュボードでWorkerリクエスト数とDOの
  requests/durationを定期確認する。枠枯渇は全ユーザー障害になるため、
  70%程度で有料化か制限強化を検討する。公式の利用量アラート設定も検討する。
- **濫用時の遮断手段**:
  - 特定接続IDの遮断: そのIDのDurable Object storageを削除する
    （ダッシュボードまたはwrangler経由）。次回スマホ接続で再登録されてしまう
    点に注意。恒久遮断にはWorker側にIDブロックリストを足す改修が必要。
  - 特定IPの遮断: CloudflareダッシュボードのWAF/ファイアウォールルールで
    IPをブロックするのが確実。IP単位レート制限は緩和策であって遮断ではない。
  - 全体停止: Workerのrouteを外す／`wrangler delete`。スマホは再接続を
    繰り返すだけになる。
- **上限値の調整**: `wrangler.toml` の `[vars]` で変更できる
  （`RELAY_TIMEOUT_MS`、`RELAY_RATE_LIMIT_PER_MINUTE`、
  `RELAY_IP_RATE_LIMIT_PER_MINUTE`、`RELAY_MAX_CONCURRENT_PER_CONNECTION`、
  `RELAY_MAX_BODY_BYTES`）。YouTube検索のIP単位上限は
  `RELAY_YT_SEARCH_RATE_LIMIT_PER_MINUTE`（既定20、`[vars]` へ追加すれば
  変更できる）。変更は再デプロイで反映される。
- **登録済みIDの掃除**: 使われなくなった接続IDのハッシュは残り続けるが、
  1件あたり極小なので無料枠上は問題にならない。個人情報は含まれない。

## ローカル開発とテスト

依存パッケージなし（Node標準のみ）。wranglerは `npx` で取得する。

```sh
cd relay
npm test    # node --test。コアロジックをモックDO環境で検証
npx wrangler dev --port 8787 --var RELAY_TIMEOUT_MS:800
node test/e2e-local.mjs   # スマホ役WebSocket + MCPクライアントで往復実測
```

- `src/index.js`: Worker + Durable Objectクラスのexportのみ
  （Workersランタイムは他の名前付きexportを拒否するため）。
- `src/core.js`: MCPリレーの全ロジック。認証ハッシュ照合、パス解析、
  レート制限、pending解決、オフライン応答などをNodeでテスト可能な形に
  分離している。`/yt/search` の配線と検索専用レート制限もここ。
- `src/youtube.js`: YouTube検索中継。クエリ正規化、結果キャッシュ、
  `search.list` → `videos.list` の呼び出し、契約どおりのエラー整形。
  fetchとキャッシュは差し替え可能で、テストでは上流をモックする
  （実APIキーでの確認は別途、キー登録後に行う）。
- `test/relay.test.js`: 単体テスト（モックDO環境）。
- `test/youtube.test.js`: 検索エンドポイントの単体テスト（モックfetch）。
- `test/e2e-local.mjs`: `wrangler dev` に対する実測スクリプト。
  Node標準WebSocketはAuthorizationヘッダーを付けられないため、
  最小限のRFC 6455クライアントを内蔵している。
