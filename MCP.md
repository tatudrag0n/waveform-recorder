# utAIte WR-25 MCP接続

utAIte WR-25は、MCP（Model Context Protocol）経由でAIエージェントから
開いているプロジェクトの編集・ミックス・書き出しを操作できます。
接続方法は2つあります。どちらも既定はOFFです。

## リモート接続（v2.12.0以降・主）

アカウント登録・ポート開放・同一ネットワークは不要です。
スマホがリレー（`utaite.mct-official.com`）へ外向きにWebSocket接続を
張り、クライアントはHTTPSでリレーへ接続します。

1. 設定 → MCPタブで「リモート接続を有効にする」をONにする
   （接続IDとトークンは自動発行されます）
2. **「接続用プロンプトをコピー」**を押して、AIにそのまま貼る

接続URLは `https://utaite.mct-official.com/mcp/<接続ID>/<トークン>`
（トークン入りが主表示）。ヘッダー認証形式
`https://utaite.mct-official.com/mcp/<接続ID>` +
`Authorization: Bearer <トークン>` も使えます。
方式はStreamable HTTP（POST、JSON-RPC 2.0）です。

- ChatGPT: 開発者モードを有効化→設定→コネクタ→
  カスタムコネクタ追加→接続URLを貼り付け
  （2026年末時点の一般的手順）
- Claude Code / Cursor: 接続用プロンプトを貼るか、
  「接続情報をコピー」の設定JSONを貼ってください

「接続URL再生成」で接続IDとトークンの両方が新しくなり、
旧URLは即座に無効になります。同じURLで新しい接続が始まると
古い接続は切断され（後勝ち）、古い側は再接続を止めて理由を表示します。

プライバシー: リレーを通るのはJSON-RPCの内容と、受け渡し時の
音声データです。内容は保存・ログされません。保持されるのは
接続IDとトークンハッシュのみです。詳細は
[relay/PRIVACY.md](relay/PRIVACY.md) を参照してください。

制限: リレー経由は1リクエスト16MiBまでです（base64で音声データ
約12MB分）。大きい受け渡しはLAN接続を使うか、分割してください。
リレーは無料枠運用（約5万リクエスト/日が目安）のため、
無料枠を超えた日はその日リレーが止まることがあります。

## LAN接続（副・同じネットワーク内）

- 方式: Streamable HTTP（単一エンドポイント `POST /mcp`、JSON-RPC 2.0）
- 認証: `Authorization: Bearer <トークン>` 必須
  （ペアリングコードでトークンを取得できます。下記）
- ポート: 8765（LAN）と38765（Tailscale）の二重待ち受け。
  どちらか使用中なら空きポートへ自動でずれ、画面に表示されます

### 接続方法

1. 設定 → MCPタブで「LAN接続」をONにする
2. 次のどちらか:
   - 画面に出る**6桁のペアリングコード**をAIに伝える
   - **「接続用プロンプトをコピー」**を押して、AIにそのまま貼る
     （LANが有効な間はプロンプトにLAN URLも含まれます）

ポート変更もトークンのコピーも不要です。
プロンプトにはトークンが含まれるため、共有しないでください。

### ペアリングコードの仕様（エージェント向け）

認証なしで叩ける `POST /pair` にコードを送ると、トークンと
接続URL一覧が返ります。

```sh
curl -s -X POST http://<スマホのIP>:38765/pair \
  -H 'Content-Type: application/json' \
  -d '{"code":"123456"}'
# -> {"token":"...","urls":["http://192.168.1.23:8765/mcp",
#     "http://100.79.108.104:38765/mcp"],"ports":[8765,38765]}
```

- コードは5分間有効・1回限り。使うと即座に新しいコードが発行されます
- 5回間違えるとコードは無効化され、新しいコードに切り替わります
- コード不一致・期限切れは `401 Unauthorized`
- コードは同じネットワーク内の相手にだけ伝えてください。
  期限切れ後は無効です
- 取得したトークンは通常のBearerトークンと同一で、設定画面の
  「トークン再生成」で無効化できます

Tailscale経由（MuseのVM等）からは、スマホの100.xアドレスの
38765番へ接続してください。LAN（同じWi-Fi）からは8765番です。

### 接続用プロンプトの例（トークンは伏せ字）

「接続用プロンプトをコピー」でコピーされる文面は次の形です。

```text
utAIte WR-25のMCPサーバーに接続してください。utAIteはAndroidスマホ上の
歌唱アプリで、録音・ピッチ編集・ハモリ生成・ミックス・音声/動画
書き出しを担当します。

接続URL候補（届く方を使ってください）:
- LAN（同じWi-Fi）: http://192.168.1.23:8765/mcp
- Tailscale: http://100.79.108.104:38765/mcp

認証: Authorization: Bearer ********
方式: Streamable HTTP（POST /mcp、JSON-RPC 2.0）

MCP設定JSONの例（Claude Code / Cursor）:
{"mcpServers":{"utaite":{"type":"http","url":"http://192.168.1.23:8765/mcp","headers":{"Authorization":"Bearer ********"}}}}

curlでの疎通確認:
curl -s -X POST http://192.168.1.23:8765/mcp -H 'Authorization: Bearer ********' -H 'Content-Type: application/json' -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_status","arguments":{}}}'

使えるツール（14件）: get_status（状態）, list_projects（プロジェクト
一覧）, list_tracks（トラック一覧）, get_track_analysis（解析）,
auto_mix（おまかせミックス）, pitch_correct（ピッチ補正）,
create_harmony_voices（ハモリ生成）, set_track_mixer（音量/パン/FX）,
export_audio（音声書き出し）, export_stems（ステム）,
export_midi_notes（MIDI）, export_handoff / import_handoff（受け渡し）,
render_video（動画書き出し）。
録音開始と削除はMCPからできません（録音は本人がアプリで開始します）。

接続できたらget_statusを呼んで、現在のプロジェクトとトラック数を
確認し、結果を報告してください。
```

### 手動設定（開発者向け）

「接続情報をコピー」で設定JSONだけをコピーできます。

```sh
claude mcp add --transport http utaite http://192.168.1.23:8765/mcp \
  --header "Authorization: Bearer <トークン>"
```

または `.mcp.json` / 設定ファイルに:

```json
{
  "mcpServers": {
    "utaite": {
      "type": "http",
      "url": "http://192.168.1.23:8765/mcp",
      "headers": {
        "Authorization": "Bearer <トークン>"
      }
    }
  }
}
```

Cursorなど他のMCPクライアントでも、Streamable HTTP対応で
カスタムヘッダーを付けられるものなら同じ設定で接続できます。

### 疎通確認（curl）

```sh
curl -s -X POST http://192.168.1.23:8765/mcp \
  -H 'Authorization: Bearer <トークン>' \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}'

curl -s -X POST http://192.168.1.23:8765/mcp \
  -H 'Authorization: Bearer <トークン>' \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

curl -s -X POST http://192.168.1.23:8765/mcp \
  -H 'Authorization: Bearer <トークン>' \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_status","arguments":{}}}'
```

トークンが無い・違う場合は `401 Unauthorized` が返ります。

## ツール一覧

| ツール | 内容 |
| --- | --- |
| `get_status` | アプリ名・版、現在プロジェクト、トラック数、再生/録音状態、マスター概要 |
| `list_projects` | 保存済みプロジェクト一覧（読み取り専用） |
| `list_tracks` | 現在プロジェクトのトラック一覧（役割・長さ・音量/パン・FX量） |
| `get_track_analysis` | トラック解析（RMS/ピーク、LUFS、音符数、平均ずれセント、キー判定） |
| `auto_mix` | おまかせミックス（役割別ゲイン/パン/EQ/コンプ/空間系＋マスター） |
| `pitch_correct` | スケール吸着ピッチ補正（強さ・Flex-Tune指定、原音保持） |
| `create_harmony_voices` | ハモリ生成（upper3/lower3/upper5/lower5/sandwich/full/octave/chorus2/chorus4、コード指定可） |
| `set_track_mixer` | 音量/パン/ミュート/ソロ/EQ/FX量/役割の設定 |
| `export_audio` | ミックス書き出し（wav/m4a/flac/mp3、正規化LUFS指定可）→ Music/utAIte |
| `export_stems` | ステム一括書き出し（zip）→ Downloads/utAIte |
| `export_midi_notes` | Audio-to-MIDI → Downloads/utAIte |
| `export_handoff` | HanautAI受け渡しzip書き出し（base64返却も可） |
| `import_handoff` | 受け渡しzip（base64）を現在のプロジェクトとして開く |
| `render_video` | 波形/トラック映像の動画書き出し → Movies/utAIte |

書き出し系は保存先（`Music/utAIte/...` 等）とURIを返します。
重い処理（解析・補正・動画）はサーバー側スレッドで実行され、
アプリの画面は固まりません。変更は画面にも反映されます。

## できないこと（意図的に外しています）

- **録音開始**: 外部から勝手にマイクを開くことはできません。
  録音は本人がアプリで開始し、その後の編集・ミックス・書き出しを
  エージェントに任せる形です
- **削除**: プロジェクトやトラックの削除はMCPからできません
- プロジェクトを開く操作（`list_projects` は一覧のみ）。
  ただし `import_handoff` で受け渡しzipを開くことはできます

## セキュリティ注意

- リモート接続のURLにはトークンが含まれます。**URLを知る人は
  誰でも接続できる**ので、共有しないでください。漏れたら
  「接続URL再生成」で旧URLを即座に無効化できます
- LAN接続を有効にすると**同じWi-Fi内の端末と、Tailscale経由で
  接続できます**。公共Wi-Fiなど信用できないネットワークでは
  有効にしないでください
- ペアリングコードは5分間有効・1回限りで、5回間違えると無効化
  されます。コードは同じネットワーク内の相手にだけ伝えてください
- 接続用プロンプトにはトークンが含まれます。共有しないでください
- トークンを知る人はプロジェクトの編集と書き出しができます。
  トークンを他人に渡さないでください。漏れたら設定画面で
  「LANトークン再生成」すると旧トークンは即座に無効になります
- 使い終わったら設定画面のトグル、または通知の「停止」で
  止めてください（通知の停止はリモートもLANも両方止まります）
- LAN通信は平文HTTPです（LAN内前提）。インターネットへポートを
  公開しないでください。リモート接続はHTTPS/WSSです

## 有効にできないとき（v2.11.1以降）

トグルをONにすると、まずアプリ内でサーバーを起動します。失敗した
場合は理由（例外の種類と内容）が設定画面の状態表示の下に出ます。

- 「ポートが使用中です」: 8765番と38765番のそれぞれから最大10
  ポート先まで自動で空きを探します。片方だけ開けた場合はその旨が
  表示され、開けた方で接続できます
- 「常駐サービスを開始できませんでした」: サーバー自体は起動して
  いますが、アプリを閉じると止まる「アプリ表示中のみ」モードです。
  端末のバックグラウンド制限が原因のことがあります
- 通知を許可しなくてもサーバーは動作します。常駐通知が出ない
  だけです
- dataSync型の常駐サービスはAndroidの制限で24時間に最大6時間まで
  です。制限に達すると自動で停止し、理由が表示されます
